package com.unifiedsupportinbox.provider.teamspersonal.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.provider.internal.ConfiguredProviderSecretResolver;
import com.unifiedsupportinbox.provider.internal.InstalledProviderSecrets;
import com.unifiedsupportinbox.provider.teamspersonal.internal.TeamsPersonalBridge.Unavailable;
import com.unifiedsupportinbox.provider.teamspersonal.internal.TeamsPersonalRepository.Account;
import com.unifiedsupportinbox.provider.teamspersonal.internal.TeamsPersonalRepository.Approval;
import com.unifiedsupportinbox.messaging.MessageBodyFormat;
import com.unifiedsupportinbox.messaging.RichText;
import com.unifiedsupportinbox.provider.internal.HtmlRichText;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Runs one bridge program per enabled personal Teams account across the cluster (database lease), hands it the chats
 * an administrator turned on and keeps its rotating session encrypted (DEC-TEAMS-PERSONAL-001). Off until the
 * separately distributed bridge program is configured.
 */
@Component
class TeamsPersonalAccounts implements DisposableBean {

    static final String SESSION = "session";
    private static final Logger log = LoggerFactory.getLogger(TeamsPersonalAccounts.class);
    private static final Duration LEASE = Duration.ofSeconds(60);
    private static final Duration RESTART_DELAY = Duration.ofSeconds(60);
    private final UUID instance = UUID.randomUUID();
    private final TeamsPersonalRepository accounts;
    private final TeamsPersonalInbound inbound;
    private final InstalledProviderSecrets store;
    private final ConfiguredProviderSecretResolver secrets;
    private final ObjectMapper json;
    private final String program;
    private final List<String> arguments;
    private final Map<UUID, Connection> connections = new ConcurrentHashMap<>();
    private final Map<UUID, Instant> notBefore = new ConcurrentHashMap<>();

    TeamsPersonalAccounts(TeamsPersonalRepository accounts, TeamsPersonalInbound inbound, InstalledProviderSecrets store,
            ConfiguredProviderSecretResolver secrets, ObjectMapper json,
            @Value("${usi.providers.teams-personal.bridge:}") String program,
            @Value("${usi.providers.teams-personal.bridge-arguments:}") List<String> arguments) {
        this.accounts = accounts;
        this.inbound = inbound;
        this.store = store;
        this.secrets = secrets;
        this.json = json;
        this.program = program;
        this.arguments = arguments;
    }

    /** Current sign-in state of an account; the code and address are shown to an administrator only. */
    record State(String state, String loginCode, String loginUrl, Instant loginExpiresAt, String errorCode) {}

    boolean available() {
        return !program.isBlank() && !Files.isDirectory(Path.of(program)) && Files.isExecutable(Path.of(program));
    }

    State state(UUID integrationId) {
        Connection connection = connections.get(integrationId);
        if (connection != null && connection.bridge.alive()) return connection.state;
        return new State(available() ? "SIGNED_OUT" : "UNAVAILABLE", null, null, null, null);
    }

    boolean ready(UUID integrationId) {
        return "READY".equals(state(integrationId).state());
    }

    synchronized void tick() {
        if (!available()) return;
        List<Account> enabled = accounts.enabled();
        for (Account account : enabled) {
            UUID id = account.integrationId();
            Connection connection = connections.get(id);
            if (connection != null && !connection.bridge.alive()) {
                stop(id);
                accounts.disconnected(id, "TEAMS_PERSONAL_BRIDGE_STOPPED");
                notBefore.put(id, Instant.now().plus(RESTART_DELAY));
                connection = null;
            }
            if (connection == null && (Instant.now().isBefore(notBefore.getOrDefault(id, Instant.EPOCH)) || session(account) == null)) continue;
            if (!accounts.lease(id, instance, LEASE)) {
                if (connection != null) stop(id);
                continue;
            }
            if (connection == null) {
                connection = open(account);
                if (connection == null) continue;
                connection.approve();
                connection.connect(session(account));
            } else {
                connection.approve();
            }
        }
        connections.keySet().stream().filter(id -> enabled.stream().noneMatch(account -> account.integrationId().equals(id)))
                .toList().forEach(this::stop);
    }

    synchronized void login(Account account) {
        UUID id = account.integrationId();
        if (!available()) throw ApiProblemException.conflict("The personal Teams bridge program is not installed on this server.");
        if (!"ENABLED".equals(account.status())) throw ApiProblemException.conflict("Turn the integration on before signing in.");
        if (!accounts.lease(id, instance, LEASE)) throw ApiProblemException.conflict("Another application instance is using this account. Try again in a minute.");
        Connection connection = connections.get(id);
        if (connection != null && !connection.bridge.alive()) {
            stop(id);
            connection = null;
            accounts.lease(id, instance, LEASE);
        }
        if (connection != null && "READY".equals(connection.state.state())) {
            throw ApiProblemException.conflict("The account is already signed in.");
        }
        if (connection == null) connection = open(account);
        if (connection == null) throw ApiProblemException.conflict("The personal Teams bridge program could not be started.");
        connection.approve();
        connection.state = new State("STARTING_LOGIN", null, null, null, null);
        connection.bridge.submit(connection.bridge.command("login"));
    }

    /** Forgets the session here; Microsoft offers no revocation to this sign-in, so the user can also do it in the account. */
    synchronized void logout(Account account) {
        store.remove(account.secretRef(), SESSION);
        stop(account.integrationId());
        accounts.disconnected(account.integrationId(), null);
    }

    int refreshChats(UUID integrationId) {
        JsonNode answer = connection(integrationId).bridge.call(json.createObjectNode().put("cmd", "chats"));
        if (!answer.path("ok").asBoolean()) throw new Unavailable();
        return answer.path("count").asInt();
    }

    /** Sends, edits or deletes in a chat that is turned on now; answers {@code {ok, error, messageId}}. */
    JsonNode message(UUID integrationId, String action, String chat, String messageId, Content content, String clientId) {
        Connection connection = connection(integrationId);
        if (!accounts.approved(integrationId, chat)) return json.createObjectNode().put("ok", false).put("error", "CHAT_NOT_APPROVED");
        connection.approve();
        var command = json.createObjectNode().put("cmd", action).put("chat", chat).put("messageId", messageId).put("clientId", clientId);
        write(command, content);
        return connection.bridge.call(command);
    }

    /** The words of a message and, when it is formatted, its Teams HTML with the people it mentions in order. */
    record Content(String text, String html, List<Mention> mentions) {
        static Content of(String body, MessageBodyFormat format) {
            RichText message = RichText.of(body, format);
            if (format != MessageBodyFormat.MARKDOWN) return new Content(body, null, List.of());
            var mentions = new java.util.ArrayList<Mention>();
            String html = HtmlRichText.render(message, (id, name) -> {
                if (!id.matches("8:[!-~]{1,200}")) return null;
                mentions.add(new Mention(id, name));
                return "<span itemtype=\"http://schema.skype.com/Mention\" itemscope itemid=\"" + (mentions.size() - 1) + "\">"
                        + HtmlRichText.escape(name) + "</span>";
            }, "<pre class=\"language-plaintext\"><code>", "</code></pre>");
            return new Content(message.text(), html, mentions);
        }
    }

    record Mention(String id, String name) {}

    private static void write(ObjectNode command, Content content) {
        if (content == null) return;
        command.put("text", content.text());
        if (content.html() == null) return;
        command.put("html", content.html());
        var mentions = command.putArray("mentions");
        content.mentions().forEach(mention -> mentions.addObject().put("mri", mention.id()).put("displayName", mention.name()));
    }

    /** A file prepared for sending; the bridge only reads it. */
    record OutgoingFile(Path path, String name, String type) {}

    JsonNode sendFiles(UUID integrationId, String chat, Content content, List<OutgoingFile> outgoing, String clientId) {
        ObjectNode command = json.createObjectNode().put("cmd", "send").put("chat", chat).put("clientId", clientId);
        write(command, content);
        var files = command.putArray("files");
        outgoing.forEach(file -> files.addObject().put("path", file.path().toString()).put("name", file.name()).put("type", file.type()));
        return transfer(integrationId, chat, command);
    }

    /** Saves one image of a message in the given file. */
    JsonNode fetch(UUID integrationId, String chat, String image, Path target) {
        return transfer(integrationId, chat, json.createObjectNode().put("cmd", "fetch").put("chat", chat).put("image", image)
                .put("path", target.toString()));
    }

    JsonNode react(UUID integrationId, String chat, String messageId, String emoji, boolean active) {
        return transfer(integrationId, chat, json.createObjectNode().put("cmd", "react").put("chat", chat).put("messageId", messageId)
                .put("emoji", emoji).put("remove", !active));
    }

    private JsonNode transfer(UUID integrationId, String chat, ObjectNode command) {
        Connection connection = connection(integrationId);
        if (!accounts.approved(integrationId, chat)) return json.createObjectNode().put("ok", false).put("error", "CHAT_NOT_APPROVED");
        connection.approve();
        return connection.bridge.transfer(command);
    }

    private Connection connection(UUID integrationId) {
        Connection connection = connections.get(integrationId);
        if (connection == null || !connection.bridge.alive() || !"READY".equals(connection.state.state())) throw new NotConnected();
        return connection;
    }

    private Connection open(Account account) {
        try {
            var command = new ArrayList<String>();
            command.add(program);
            command.addAll(arguments);
            Connection connection = new Connection(account, new TeamsPersonalBridge(json, command));
            connections.put(account.integrationId(), connection);
            connection.bridge.start(connection::handle);
            return connection;
        } catch (IOException failure) {
            accounts.disconnected(account.integrationId(), "TEAMS_PERSONAL_BRIDGE_STOPPED");
            notBefore.put(account.integrationId(), Instant.now().plus(RESTART_DELAY));
            return null;
        }
    }

    private void stop(UUID id) {
        Connection connection = connections.remove(id);
        if (connection != null) connection.bridge.close();
        accounts.release(id, instance);
    }

    private JsonNode session(Account account) {
        byte[] stored = secrets.resolve(account.secretRef(), SESSION).orElse(null);
        if (stored == null) return null;
        try {
            return json.readTree(stored);
        } catch (RuntimeException unreadable) {
            return null;
        } finally {
            Arrays.fill(stored, (byte) 0);
        }
    }

    @Override
    public synchronized void destroy() {
        connections.keySet().stream().toList().forEach(this::stop);
    }

    /** The account is signed out or not connected yet: nothing was sent. */
    static final class NotConnected extends RuntimeException {
        NotConnected() {
            super("Personal Teams account is not connected.", null, false, false);
        }
    }

    private final class Connection {
        private final Account account;
        private final TeamsPersonalBridge bridge;
        private volatile State state = new State("CONNECTING", null, null, null, null);
        private List<Approval> approvals;

        Connection(Account account, TeamsPersonalBridge bridge) {
            this.account = account;
            this.bridge = bridge;
        }

        /** Tells the bridge which chats it may read, whenever the set changes. */
        synchronized void approve() {
            List<Approval> current = accounts.approvals(account.integrationId());
            if (approvals != null && current.stream().map(a -> a.chatId() + a.approvedAt()).toList()
                    .equals(approvals.stream().map(a -> a.chatId() + a.approvedAt()).toList())) return;
            var command = bridge.command("approve");
            var chats = command.putArray("chats");
            current.forEach(a -> chats.addObject().put("id", a.chatId()).put("approvedAt", a.approvedAt().toString()).put("since", a.since().toString()));
            bridge.submit(command);
            approvals = current;
        }

        void connect(JsonNode session) {
            var command = bridge.command("connect");
            command.set("session", session);
            bridge.submit(command);
        }

        void handle(JsonNode event) {
            if (connections.get(account.integrationId()) != this) return;
            try {
                switch (event.path("event").asText()) {
                    case "state" -> changed(event);
                    case "session" -> keep(event.path("session"));
                    case "chats" -> inbound.discover(account, event.path("chats"));
                    case "message" -> inbound.accept(account, event);
                    default -> { }
                }
            } catch (RuntimeException failure) {
                // Never the message: it could carry chat content.
                log.warn("Personal Teams {} event could not be stored: {}", event.path("event").asText(), failure.getClass().getSimpleName());
            }
        }

        private void changed(JsonNode event) {
            String name = event.path("state").asText();
            String error = event.path("error").asText(null);
            if ("ACCOUNT_REFUSED".equals(state.state())) return;
            String expires = event.path("expiresAt").asText(null);
            String url = event.path("url").asText(null);
            state = new State(name, event.path("code").asText(null), url != null && url.startsWith("https://") ? url : null,
                    expires == null ? null : Instant.parse(expires), error == null ? null : "TEAMS_PERSONAL_" + error);
            if ("READY".equals(name)) accounts.connected(account.integrationId());
            else if (error != null) accounts.disconnected(account.integrationId(), "TEAMS_PERSONAL_" + error);
        }

        /** Microsoft rotates the session; the newest one is stored encrypted before the account is used. */
        private void keep(JsonNode session) {
            String name = session.path("displayName").asText("");
            if (!accounts.bind(account.integrationId(), session.path("mri").asText(), name.length() > 255 ? name.substring(0, 255) : name)) {
                state = new State("ACCOUNT_REFUSED", null, null, null, "TEAMS_PERSONAL_ACCOUNT_MISMATCH");
                accounts.disconnected(account.integrationId(), "TEAMS_PERSONAL_ACCOUNT_MISMATCH");
                bridge.submit(bridge.command("logout"));
                return;
            }
            byte[] plaintext = session.toString().getBytes(StandardCharsets.UTF_8);
            try {
                store.store(account.secretRef(), SESSION, plaintext);
            } finally {
                Arrays.fill(plaintext, (byte) 0);
            }
        }
    }
}
