package com.unifiedsupportinbox.provider.discord.internal;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * One Discord Gateway session for one connected server: hello → identify (or resume), heartbeats with zombie
 * detection, reconnect with backoff and in-memory resume (DEC-DISCORD-CHANNEL-001). Messages missed while no instance
 * is connected are not back-filled.
 */
final class DiscordGatewayConnection implements WebSocket.Listener {

    interface Callbacks {
        void ready();

        void dispatch(String type, JsonNode data);

        void fatal(String errorCode);
    }

    private static final Logger log = LoggerFactory.getLogger(DiscordGatewayConnection.class);
    private static final int MAX_FRAME_CHARS = 4 * 1024 * 1024;
    private final String token;
    private final URI gatewayUrl;
    private final ObjectMapper json;
    private final Callbacks callbacks;
    private final ScheduledExecutorService scheduler;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final StringBuilder buffer = new StringBuilder();
    private volatile WebSocket socket;
    private volatile ScheduledFuture<?> heartbeat;
    private volatile boolean acknowledged = true;
    private volatile boolean closed;
    private volatile Long sequence;
    private volatile String sessionId;
    private volatile URI resumeUrl;
    private volatile int failures;
    private java.util.concurrent.CompletableFuture<?> sending = java.util.concurrent.CompletableFuture.completedFuture(null);

    DiscordGatewayConnection(String token, URI gatewayUrl, ObjectMapper json, Callbacks callbacks, ScheduledExecutorService scheduler) {
        this.token = token;
        this.gatewayUrl = gatewayUrl;
        this.json = json;
        this.callbacks = callbacks;
        this.scheduler = scheduler;
    }

    boolean closed() {
        return closed;
    }

    void start() {
        connect(sessionId != null && resumeUrl != null ? resumeUrl : gatewayUrl);
    }

    void close() {
        closed = true;
        stopHeartbeat();
        WebSocket current = socket;
        if (current != null) current.sendClose(WebSocket.NORMAL_CLOSURE, "shutdown").exceptionally(ignored -> null);
    }

    private void connect(URI url) {
        if (closed) return;
        http.newWebSocketBuilder().buildAsync(withQuery(url), this).whenComplete((ws, failure) -> {
            if (failure != null) reconnectLater();
        });
    }

    @Override
    public void onOpen(WebSocket webSocket) {
        socket = webSocket;
        webSocket.request(1);
    }

    @Override
    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
        if (buffer.length() + data.length() > MAX_FRAME_CHARS) {
            buffer.setLength(0);
            webSocket.abort();
            reconnectLater();
            return null;
        }
        buffer.append(data);
        if (last) {
            String text = buffer.toString();
            buffer.setLength(0);
            try {
                handle(webSocket, DiscordGatewayProtocol.parse(json, text));
            } catch (RuntimeException failure) {
                log.warn("Discord gateway frame could not be handled: {}", failure.getClass().getSimpleName());
            }
        }
        webSocket.request(1);
        return null;
    }

    private void handle(WebSocket webSocket, DiscordGatewayProtocol.Frame frame) {
        if (frame.sequence() != null) sequence = frame.sequence();
        switch (frame.op()) {
            case 10 -> hello(webSocket, frame.data().path("heartbeat_interval").asLong(41_250));
            case 11 -> acknowledged = true;
            case 1 -> send(webSocket, DiscordGatewayProtocol.heartbeat(json, sequence));
            case 7 -> restart(true);
            case 9 -> {
                if (!frame.data().asBoolean(false)) {
                    sessionId = null;
                    sequence = null;
                }
                scheduler.schedule(() -> restart(sessionId != null), 1 + ThreadLocalRandom.current().nextInt(5), TimeUnit.SECONDS);
            }
            case 0 -> dispatch(frame);
            default -> { }
        }
    }

    private void hello(WebSocket webSocket, long interval) {
        stopHeartbeat();
        acknowledged = true;
        long first = (long) (interval * ThreadLocalRandom.current().nextDouble());
        heartbeat = scheduler.scheduleAtFixedRate(() -> beat(webSocket), first, Math.max(1000, interval), TimeUnit.MILLISECONDS);
        if (sessionId != null) {
            send(webSocket, DiscordGatewayProtocol.resume(json, token, sessionId, sequence));
        } else {
            send(webSocket, DiscordGatewayProtocol.identify(json, token));
        }
    }

    private void beat(WebSocket webSocket) {
        if (!acknowledged) {
            // No ACK since the last heartbeat: the connection is a zombie; reconnect and resume.
            restart(true);
            return;
        }
        acknowledged = false;
        send(webSocket, DiscordGatewayProtocol.heartbeat(json, sequence));
    }

    private void dispatch(DiscordGatewayProtocol.Frame frame) {
        if ("READY".equals(frame.type())) {
            sessionId = frame.data().path("session_id").asText(null);
            String resume = frame.data().path("resume_gateway_url").asText(null);
            resumeUrl = resume != null && resume.startsWith("wss://") ? URI.create(resume) : null;
            failures = 0;
            callbacks.ready();
            return;
        }
        if ("RESUMED".equals(frame.type())) {
            failures = 0;
            callbacks.ready();
            return;
        }
        callbacks.dispatch(frame.type(), frame.data());
    }

    @Override
    public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
        stopHeartbeat();
        if (closed) return null;
        if (DiscordGatewayProtocol.fatal(statusCode)) {
            closed = true;
            callbacks.fatal(DiscordGatewayProtocol.closeError(statusCode));
            return null;
        }
        if (!DiscordGatewayProtocol.resumable(statusCode)) {
            sessionId = null;
            sequence = null;
        }
        reconnectLater();
        return null;
    }

    @Override
    public void onError(WebSocket webSocket, Throwable error) {
        stopHeartbeat();
        if (!closed) reconnectLater();
    }

    private void restart(boolean resume) {
        stopHeartbeat();
        if (!resume) {
            sessionId = null;
            sequence = null;
        }
        WebSocket current = socket;
        socket = null;
        if (current != null) current.abort();
        if (!closed) start();
    }

    private void reconnectLater() {
        if (closed) return;
        int attempt = Math.min(failures++, 6);
        long delay = Math.min(60, 1L << attempt) + ThreadLocalRandom.current().nextInt(2);
        scheduler.schedule(this::start, delay, TimeUnit.SECONDS);
    }

    private void stopHeartbeat() {
        ScheduledFuture<?> current = heartbeat;
        heartbeat = null;
        if (current != null) current.cancel(false);
    }

    /** WebSocket sends must not overlap (heartbeats run on the scheduler): each waits for the previous one. */
    private synchronized void send(WebSocket webSocket, String text) {
        sending = sending.handle((result, failure) -> null)
                .thenCompose(ignored -> webSocket.sendText(text, true))
                .exceptionally(ignored -> null);
    }

    private static URI withQuery(URI url) {
        String value = url.toString();
        return value.contains("?") ? url : URI.create(value + (value.endsWith("/") ? "" : "/") + "?v=10&encoding=json");
    }
}
