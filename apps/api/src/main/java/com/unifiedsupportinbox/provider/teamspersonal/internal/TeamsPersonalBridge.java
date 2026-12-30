package com.unifiedsupportinbox.provider.teamspersonal.internal;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * One separate bridge program for one account, driven by JSON lines. The session is passed only over stdin, and the
 * program's diagnostics never reach logs or callers.
 */
final class TeamsPersonalBridge implements AutoCloseable {

    private static final Duration TIMEOUT = Duration.ofSeconds(35);
    private static final Duration FILE_TIMEOUT = Duration.ofSeconds(110);
    private final ObjectMapper json;
    private final Process process;
    private final BufferedWriter requests;
    private final ConcurrentHashMap<String, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();

    TeamsPersonalBridge(ObjectMapper json, List<String> command) throws IOException {
        this.json = json;
        var builder = new ProcessBuilder(command);
        builder.environment().clear();
        if (System.getProperty("os.name").startsWith("Windows")) {
            for (String name : new String[]{"SystemRoot", "SystemDrive", "TEMP", "TMP"}) {
                String value = System.getenv(name);
                if (value != null) builder.environment().put(name, value);
            }
        }
        builder.redirectError(ProcessBuilder.Redirect.DISCARD);
        process = builder.start();
        requests = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
    }

    void start(Consumer<JsonNode> events) {
        Thread.ofVirtual().name("teams-personal-bridge").start(() -> receive(events));
    }

    boolean alive() {
        return process.isAlive();
    }

    ObjectNode command(String name) {
        return json.createObjectNode().put("cmd", name);
    }

    /** Sends one command; a lost answer or a stopped program completes exceptionally with {@link Unavailable}. */
    CompletableFuture<JsonNode> submit(ObjectNode command) {
        return submit(command, TIMEOUT);
    }

    private CompletableFuture<JsonNode> submit(ObjectNode command, Duration timeout) {
        String id = UUID.randomUUID().toString();
        command.put("id", id);
        var result = new CompletableFuture<JsonNode>();
        pending.put(id, result);
        result.orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS).whenComplete((response, failure) -> pending.remove(id));
        try {
            synchronized (requests) {
                requests.write(command.toString());
                requests.newLine();
                requests.flush();
            }
        } catch (IOException failure) {
            result.completeExceptionally(new Unavailable());
        }
        if (!process.isAlive()) result.completeExceptionally(new Unavailable());
        return result;
    }

    JsonNode call(ObjectNode command) {
        return call(command, TIMEOUT);
    }

    /** Transfers of files take longer than other commands. */
    JsonNode transfer(ObjectNode command) {
        return call(command, FILE_TIMEOUT);
    }

    private JsonNode call(ObjectNode command, Duration timeout) {
        try {
            return submit(command, timeout).join();
        } catch (java.util.concurrent.CompletionException failure) {
            throw new Unavailable();
        }
    }

    private void receive(Consumer<JsonNode> events) {
        try (var stream = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line; (line = stream.readLine()) != null;) {
                JsonNode message = json.readTree(line);
                if (message.has("event")) {
                    events.accept(message);
                } else {
                    var result = pending.get(message.path("id").asText(""));
                    if (result != null) result.complete(message);
                }
            }
        } catch (IOException | RuntimeException stopped) {
            // The coordinator notices the stopped program and starts it again.
        } finally {
            process.destroy();
            pending.values().forEach(result -> result.completeExceptionally(new Unavailable()));
        }
    }

    @Override
    public void close() {
        try {
            requests.close();
        } catch (IOException ignored) {
            // End of input asks the program to disconnect and exit.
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
            super("Personal Teams account is unavailable.", null, false, false);
        }
    }
}
