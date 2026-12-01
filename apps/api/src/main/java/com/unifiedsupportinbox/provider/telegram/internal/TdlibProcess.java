package com.unifiedsupportinbox.provider.telegram.internal;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** One stdio transport for one isolated TDLib client. Provider diagnostics never reach logs or callers. */
final class TdlibProcess implements AutoCloseable {
    private final ObjectMapper json;
    private final Process process;
    private final BufferedWriter requests;
    private final ConcurrentHashMap<String, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();
    private final ThreadPoolExecutor updates = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(4096), Thread.ofVirtual().name("telegram-updates").factory());
    private final Consumer<JsonNode> listener;

    TdlibProcess(ObjectMapper json, Path python, Path bridge, Path library, Path session, Consumer<JsonNode> listener) {
        this.json = json;
        this.listener = listener;
        var builder = new ProcessBuilder(python.toString(), "-I", bridge.toString(), library.toString(), session.toString());
        builder.environment().clear();
        if (System.getProperty("os.name").startsWith("Windows")) {
            for (String name : new String[]{"SystemRoot", "SystemDrive", "LOCALAPPDATA", "APPDATA", "TEMP", "TMP"}) {
                String value = System.getenv(name);
                if (value != null) builder.environment().put(name, value);
            }
        }
        builder.redirectError(ProcessBuilder.Redirect.DISCARD);
        try {
            process = builder.start();
            requests = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
        } catch (IOException failure) {
            throw new Unavailable();
        }
    }

    void start() {
        Thread.ofVirtual().name("telegram-tdlib-receive").start(this::receive);
    }

    boolean alive() {
        return process.isAlive() && !updates.isShutdown();
    }

    JsonNode execute(ObjectNode request, Duration timeout) {
        try {
            return submit(request, timeout).get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new Unavailable();
        } catch (ExecutionException failure) {
            throw new Unavailable();
        }
    }

    CompletableFuture<JsonNode> submit(ObjectNode request, Duration timeout) {
        String id = UUID.randomUUID().toString();
        request.put("@extra", id);
        var result = new CompletableFuture<JsonNode>();
        pending.put(id, result);
        result.orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS)
                .whenComplete((response, failure) -> pending.remove(id, result));
        try {
            synchronized (requests) {
                requests.write(request.toString());
                requests.newLine();
                requests.flush();
            }
        } catch (IOException failure) {
            result.completeExceptionally(new Unavailable());
        }
        return result;
    }

    void awaitUpdates() {
        var barrier = new CompletableFuture<Void>();
        updates.execute(() -> barrier.complete(null));
        try {
            barrier.get(30, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new Unavailable();
        } catch (ExecutionException | TimeoutException failure) {
            throw new Unavailable();
        }
    }

    private void receive() {
        try (var stream = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line; (line = stream.readLine()) != null;) {
                JsonNode message = json.readTree(line);
                var result = pending.get(message.path("@extra").asText());
                if (result != null) {
                    result.complete(message);
                } else if (!message.has("@extra")) {
                    updates.execute(() -> {
                        try {
                            listener.accept(message);
                        } catch (RuntimeException failed) {
                            close();
                        }
                    });
                }
            }
        } catch (IOException | RuntimeException failed) {
            // The account coordinator observes the failed transport and restores the session.
        } finally {
            close();
        }
    }

    @Override public void close() {
        updates.shutdown();
        pending.values().forEach(result -> result.completeExceptionally(new Unavailable()));
        try {
            requests.close();
        } catch (IOException ignored) {
            // EOF asks the bridge to close TDLib cleanly.
        }
        try {
            if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
    }

    static final class Unavailable extends RuntimeException {
        Unavailable() {
            super("Telegram account transport unavailable.");
        }
    }
}
