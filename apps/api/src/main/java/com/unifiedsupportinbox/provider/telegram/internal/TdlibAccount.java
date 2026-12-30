package com.unifiedsupportinbox.provider.telegram.internal;

import static com.unifiedsupportinbox.provider.telegram.internal.TdlibPayloads.type;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.channel.ChannelDiscovery;
import com.unifiedsupportinbox.channel.DiscoveredChannel;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.integration.ProviderIntegrationCredentialLookup;
import com.unifiedsupportinbox.integration.ProviderIntegrationCredentialLookup.CredentialReference;
import com.unifiedsupportinbox.provider.internal.ConfiguredProviderSecretResolver;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@Service
@ConditionalOnProperty(name = "usi.providers.telegram.account.enabled", havingValue = "true")
class TdlibAccount implements com.unifiedsupportinbox.integration.TelegramAccountRuntime {
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);
    private static final Duration AUTHORIZATION_TIMEOUT = Duration.ofSeconds(90);
    private static final java.util.Set<String> RESTARTABLE_AUTHORIZATION = java.util.Set.of(
            "WAIT_QR", "WAIT_CODE", "WAIT_EMAIL", "WAIT_EMAIL_CODE", "WAIT_PASSWORD",
            "ACCOUNT_NOT_REGISTERED", "AUTHORIZATION_UNAVAILABLE");

    private final ProviderIntegrationCredentialLookup integrations;
    private final ConfiguredProviderSecretResolver secrets;
    private final ChannelDiscovery channels;
    private final com.unifiedsupportinbox.channel.ChannelIngestionPolicy policy;
    private final TelegramInboundDeliveryService inbound;
    private final com.unifiedsupportinbox.messaging.OutboundMutationCallbacks ownMessages;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final TdlibPayloads payloads;
    private final Path python;
    private final Path bridge;
    private final Path library;
    private final Path storage;
    private final boolean testDc;
    private final TdlibCredentialVault vault;
    /** One TDLib process per connected account. */
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
    private boolean stopped;

    TdlibAccount(ProviderIntegrationCredentialLookup integrations, ConfiguredProviderSecretResolver secrets,
            ChannelDiscovery channels, com.unifiedsupportinbox.channel.ChannelIngestionPolicy policy,
            TelegramInboundDeliveryService inbound, com.unifiedsupportinbox.messaging.OutboundMutationCallbacks ownMessages,
            JdbcTemplate jdbc, ObjectMapper json,
            @Value("${usi.providers.telegram.account.python:/usr/bin/python3}") Path python,
            @Value("${usi.providers.telegram.account.bridge:/opt/usi/tdlib_bridge.py}") Path bridge,
            @Value("${usi.providers.telegram.account.library:/opt/usi/libtdjson.so}") Path library,
            @Value("${usi.providers.telegram.account.storage:/run/usi-telegram}") Path storage,
            @Value("${usi.providers.telegram.account.test-dc:false}") boolean testDc,
            @Value("${usi.pagination.cursor-signing-key}") String instanceKey) {
        this.integrations = integrations;
        this.secrets = secrets;
        this.channels = channels;
        this.policy = policy;
        this.inbound = inbound;
        this.ownMessages = ownMessages;
        this.jdbc = jdbc;
        this.json = json;
        this.payloads = new TdlibPayloads(json);
        this.python = python;
        this.bridge = bridge;
        this.library = library;
        this.storage = storage;
        this.testDc = testDc;
        this.vault = new TdlibCredentialVault(storage, instanceKey, json);
    }

    @Override public boolean available() {
        return java.nio.file.Files.isExecutable(python) && java.nio.file.Files.isRegularFile(bridge)
                && java.nio.file.Files.isRegularFile(library);
    }

    @Override public synchronized void provision(int apiId, String apiHash) {
        if (!available() || hostCredentialsConfigured()) {
            throw ApiProblemException.conflict("Telegram application credentials cannot be provisioned.");
        }
        if (vault.exists()) {
            // The application is shared by all accounts of this server.
            if (accountIntegrations().stream().map(candidate -> sessions.get(candidate.integrationId()))
                    .anyMatch(session -> session == null || !session.transport.alive() || !session.canReplaceCredentials())) {
                throw ApiProblemException.conflict("Disconnect Telegram and wait for the login screen before changing application credentials.");
            }
            vault.replace(apiId, apiHash);
            closeAll();
            return;
        }
        vault.create(apiId, apiHash);
    }

    private boolean hostCredentialsConfigured() {
        boolean configured = false;
        for (String name : new String[]{"telegram-api-id", "telegram-api-hash", "telegram-session-key"}) {
            var value = secrets.resolve(SECRET_REF, name).orElse(null);
            if (value != null) {
                Arrays.fill(value, (byte) 0);
                configured = true;
            }
        }
        return configured;
    }

    @Override public boolean configured() {
        return available() && parameters(new CredentialReference(new UUID(0, 0), WORKSPACE, SECRET_REF)) != null;
    }

    static boolean accountIntegration(CredentialReference reference) {
        return com.unifiedsupportinbox.integration.TelegramAccountRuntime.accountWorkspace(reference.workspaceExternalId());
    }

    private java.util.List<CredentialReference> accountIntegrations() {
        return integrations.findForProvider(IntegrationProvider.TELEGRAM).stream()
                .filter(TdlibAccount::accountIntegration).toList();
    }

    @Scheduled(fixedDelay = 5000)
    synchronized void reconnect() {
        if (stopped) return;
        var candidates = accountIntegrations();
        for (var session : java.util.List.copyOf(sessions.values())) {
            if (session.transport.alive() && candidates.contains(session.reference)) continue;
            sessions.remove(session.reference.integrationId(), session);
            session.transport.close();
        }
        candidates.forEach(this::reconnect);
    }

    private void reconnect(CredentialReference candidate) {
        var current = sessions.get(candidate.integrationId());
        if (current != null && "VERIFYING_ACCOUNT".equals(current.state)) current.verifyIdentity();
        if (current != null && current.connected && "READY".equals(current.state) && current.automaticDiscovery
                && (current.discoveredAt == null || current.discoveredAt.isBefore(Instant.now().minus(Duration.ofMinutes(5))))
                && (current.discoveryAttemptAt == null || current.discoveryAttemptAt.isBefore(Instant.now().minusSeconds(30)))) {
            current.discover(true);
        }
        if (current == null) {
            var settings = parameters(candidate);
            if (settings == null) return;
            try {
                var session = new Session(candidate, settings);
                sessions.put(candidate.integrationId(), session);
                session.transport.start();
            } catch (TdlibProcess.Unavailable unavailable) {
                // Deployment health is reflected by the account status, without native diagnostics.
            }
        }
    }

    View view(UUID integration) {
        Session session = sessions.get(integration);
        if (session != null && (session.transport.alive() || "DISCONNECTING".equals(session.state) || "RESTARTING_LOGIN".equals(session.state))) {
            return new View(session.state, "READY".equals(session.state) && session.connected, session.qr, session.discovering.get(),
                    session.discoveredAt, session.automaticDiscovery, session.authorizing, session.authorizationIssue,
                    session.codeDelivery, session.resendInSeconds(), session.accountName);
        }
        return new View("UNAVAILABLE", false, null, false, null, false, false, null, null, null, null);
    }

    synchronized void authorize(UUID integration, String action, String input) {
        Session session = session(integration);
        String phase = session.state;
        if (session.authorizing) throw ApiProblemException.conflict("A Telegram authorization request is still in progress.");
        String required;
        ObjectNode command;
        switch (action) {
            case "qr" -> {
                required = "WAIT_LOGIN";
                command = payloads.command("requestQrCodeAuthentication");
                command.putArray("other_user_ids");
            }
            case "phone" -> {
                required = "WAIT_LOGIN";
                if (input == null || !input.matches("\\+[1-9][0-9]{5,14}")) throw invalidAuthorization();
                command = payloads.command("setAuthenticationPhoneNumber").put("phone_number", input);
            }
            case "code" -> {
                required = "WAIT_CODE";
                if (input == null || input.isBlank() || input.length() > 100) throw invalidAuthorization();
                command = payloads.command("checkAuthenticationCode").put("code", input);
            }
            case "password" -> {
                required = "WAIT_PASSWORD";
                if (input == null || input.isEmpty() || input.length() > 512) throw invalidAuthorization();
                command = payloads.command("checkAuthenticationPassword").put("password", input);
            }
            case "email" -> {
                required = "WAIT_EMAIL";
                if (input == null || !input.matches("[^\\s@]{1,128}@[^\\s@]{1,192}")) throw invalidAuthorization();
                command = payloads.command("setAuthenticationEmailAddress").put("email_address", input);
            }
            case "email-code" -> {
                required = "WAIT_EMAIL_CODE";
                if (input == null || !input.matches("[0-9]{3,12}")) throw invalidAuthorization();
                command = payloads.command("checkAuthenticationEmailCode");
                command.set("code", payloads.command("emailAddressAuthenticationCode").put("code", input));
            }
            case "resend" -> {
                Integer retryIn = session.resendInSeconds();
                if (retryIn == null) throw ApiProblemException.conflict("Telegram does not offer another delivery method.");
                if (retryIn > 0) throw ApiProblemException.rateLimited("Wait before requesting another Telegram code.");
                required = phase;
                command = payloads.command("resendAuthenticationCode");
            }
            case "restart" -> {
                if (!RESTARTABLE_AUTHORIZATION.contains(phase)) {
                    throw ApiProblemException.conflict("Telegram sign-in cannot be restarted in this state.");
                }
                required = phase;
                command = payloads.command("logOut");
            }
            default -> throw invalidAuthorization();
        }
        if (!required.equals(session.state)) throw ApiProblemException.conflict("Telegram authorization step is no longer active.");
        if ("WAIT_LOGIN".equals(required)) session.authorizationStarted = true;
        if ("resend".equals(action)) session.resendAt = Instant.now().plusSeconds(30);
        boolean restarting = "restart".equals(action);
        if (restarting) session.state = "RESTARTING_LOGIN";
        session.submitAuthorization(command, restarting ? phase : null);
    }

    synchronized boolean disconnect(UUID integration) {
        Session session = sessions.get(integration);
        if (session != null && "DISCONNECTING".equals(session.state)) return false;
        session = session(integration);
        if ("WAIT_LOGIN".equals(session.state) && !session.authorizationStarted) return false;
        if (!"READY".equals(session.state)) throw ApiProblemException.conflict("Telegram account is not authorized.");
        // Disable account activity even before Telegram acknowledges revocation.
        session.state = "DISCONNECTING";
        session.qr = null;
        try {
            if ("error".equals(type(session.call(payloads.command("logOut"))))) {
                session.state = "READY";
                throw ApiProblemException.conflict("Telegram could not revoke the session.");
            }
            return true;
        } catch (TdlibProcess.Unavailable unavailable) {
            session.transport.close();
            throw unavailable;
        }
    }

    void discover(UUID integration) {
        requireReady(integration).discover(true);
    }

    void automaticDiscovery(UUID integration, boolean enabled) {
        Session session = session(integration);
        if (!"READY".equals(session.state)) throw ApiProblemException.conflict("Telegram account is not authorized.");
        jdbc.update("UPDATE telegram_account_bindings SET automatic_discovery = ? WHERE integration_id = ?", enabled, integration);
        session.automaticDiscovery = enabled;
        if (enabled && session.connected) session.discover(true);
    }

    Session requireReady(UUID integration) {
        var session = session(integration);
        if (!"READY".equals(session.state) || !session.connected) throw new TdlibProcess.Unavailable();
        return session;
    }

    private Session session(UUID integration) {
        var session = sessions.get(integration);
        if (session == null || !session.transport.alive()) {
            throw new TdlibProcess.Unavailable();
        }
        return session;
    }

    private static ApiProblemException invalidAuthorization() {
        return ApiProblemException.validationFailed("Telegram did not accept the authorization input.");
    }

    private static String authorizationIssue(JsonNode response) {
        String providerCode = response.path("message").asText();
        if (response.path("code").asInt() == 429 || providerCode.startsWith("FLOOD_WAIT")) return "RATE_LIMITED";
        return switch (providerCode) {
            case "PHONE_CODE_INVALID", "EMAIL_CODE_INVALID", "CODE_INVALID" -> "INVALID_CODE";
            case "PHONE_CODE_EXPIRED", "EMAIL_CODE_EXPIRED", "CODE_EXPIRED" -> "EXPIRED_CODE";
            case "PHONE_NUMBER_INVALID" -> "INVALID_PHONE";
            case "PASSWORD_HASH_INVALID" -> "INVALID_PASSWORD";
            case "API_ID_INVALID", "API_ID_PUBLISHED_FLOOD" -> "INVALID_API_CREDENTIALS";
            default -> "REJECTED";
        };
    }

    private ObjectNode parameters(CredentialReference reference) {
        byte[] apiId = secrets.resolve(reference.secretRef(), "telegram-api-id").orElse(null);
        byte[] apiHash = secrets.resolve(reference.secretRef(), "telegram-api-hash").orElse(null);
        byte[] encrypt = secrets.resolve(reference.secretRef(), "telegram-session-key").orElse(null);
        try {
            if (apiId == null && apiHash == null && encrypt == null) {
                var configured = vault.read();
                if (configured == null) return null;
                apiId = Integer.toString(configured.apiId()).getBytes(StandardCharsets.US_ASCII);
                apiHash = configured.apiHash().getBytes(StandardCharsets.US_ASCII);
                encrypt = configured.sessionKey().getBytes(StandardCharsets.US_ASCII);
            }
            if (apiId == null || apiHash == null || encrypt == null) return null;
            int id = Integer.parseInt(new String(apiId, StandardCharsets.US_ASCII));
            String hash = new String(apiHash, StandardCharsets.US_ASCII);
            String key = new String(encrypt, StandardCharsets.US_ASCII);
            var decoded = Base64.getDecoder().decode(key);
            int length = decoded.length;
            Arrays.fill(decoded, (byte) 0);
            if (id <= 0 || !TdlibCredentialVault.validHash(hash) || length != 32) return null;
            Path directory = storage.resolve(reference.integrationId().toString()).toAbsolutePath().normalize();
            return payloads.command("setTdlibParameters").put("use_test_dc", testDc)
                    .put("database_directory", directory.toString()).put("files_directory", fileDirectory(reference.integrationId()).toString())
                    .put("database_encryption_key", key).put("use_message_database", false)
                    .put("use_chat_info_database", false).put("use_file_database", false).put("use_secret_chats", false)
                    .put("api_id", id).put("api_hash", hash).put("system_language_code", "en")
                    .put("device_model", "HDInbox").put("application_version", "HDInbox v1");
        } catch (IllegalArgumentException invalid) {
            return null;
        } finally {
            if (apiId != null) Arrays.fill(apiId, (byte) 0);
            if (apiHash != null) Arrays.fill(apiHash, (byte) 0);
            if (encrypt != null) Arrays.fill(encrypt, (byte) 0);
        }
    }

    @PreDestroy
    synchronized void shutdown() {
        stopped = true;
        closeAll();
    }

    private void closeAll() {
        for (var session : java.util.List.copyOf(sessions.values())) {
            sessions.remove(session.reference.integrationId(), session);
            session.transport.close();
        }
    }

    @Override public boolean signedIn(UUID integration) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM telegram_account_bindings WHERE integration_id = ?)", Boolean.class, integration));
    }

    private Path fileDirectory(UUID integrationId) {
        return Path.of(System.getProperty("java.io.tmpdir"), "usi-tdlib-" + integrationId).toAbsolutePath().normalize();
    }

    record View(String state, boolean connected, String qrUrl, boolean discovering, Instant discoveredAt,
            boolean automaticDiscovery, boolean authorizing, String authorizationIssue, String codeDelivery,
            Integer resendInSeconds, String accountName) {}

    final class Session {
        final CredentialReference reference;
        final TdlibProcess transport;
        private final AtomicBoolean discovering = new AtomicBoolean();
        private final AtomicBoolean verifyingIdentity = new AtomicBoolean();
        private final Map<Long, JsonNode> senders = new ConcurrentHashMap<>();
        private final Map<Long, JsonNode> chats = new ConcurrentHashMap<>();
        private final Map<Long, JsonNode> supergroups = new ConcurrentHashMap<>();
        private final Map<Long, JsonNode> basicGroups = new ConcurrentHashMap<>();
        private final Map<String, CompletableFuture<JsonNode>> sending = new ConcurrentHashMap<>();
        private ObjectNode parameters;
        private volatile String state = "STARTING";
        private volatile boolean authorizationStarted;
        private volatile boolean authorizing;
        private volatile String authorizationIssue;
        private volatile String codeDelivery;
        private volatile Instant resendAt;
        private volatile String qr;
        private volatile boolean connected;
        private volatile Instant discoveredAt;
        private volatile Instant discoveryAttemptAt;
        private volatile boolean automaticDiscovery = true;
        private volatile boolean discoverNewChats;
        private final Map<Long, java.util.Set<String>> membership = new ConcurrentHashMap<>();
        private volatile long self;
        private volatile String accountName;

        Session(CredentialReference reference, ObjectNode parameters) {
            this.reference = reference;
            this.parameters = parameters;
            this.transport = new TdlibProcess(json, python, bridge, library,
                    storage.resolve(reference.integrationId().toString()).toAbsolutePath().normalize(), this::update);
        }

        private boolean active() {
            return sessions.get(reference.integrationId()) == this;
        }

        JsonNode call(ObjectNode request) {
            return transport.execute(request, REQUEST_TIMEOUT);
        }

        private Integer resendInSeconds() {
            String phase = state;
            Instant retryAt = resendAt;
            if (retryAt == null || (!"WAIT_CODE".equals(phase) && !"WAIT_EMAIL_CODE".equals(phase))) return null;
            long millis = Duration.between(Instant.now(), retryAt).toMillis();
            return Math.toIntExact(Math.max(0, (millis + 999) / 1000));
        }

        private void submitAuthorization(ObjectNode command, String restartFrom) {
            authorizationIssue = null;
            authorizing = true;
            transport.submit(command, AUTHORIZATION_TIMEOUT).whenComplete((response, failure) -> {
                if (failure != null || "error".equals(type(response))) {
                    authorizationIssue = failure == null ? TdlibAccount.authorizationIssue(response) : "TIMEOUT";
                    if ("WAIT_LOGIN".equals(state)) authorizationStarted = false;
                    if (restartFrom != null && "RESTARTING_LOGIN".equals(state) && transport.alive()) state = restartFrom;
                }
                authorizing = false;
            });
        }

        JsonNode send(ObjectNode request) {
            var response = call(request);
            if ("error".equals(type(response)) || !response.path("sending_state").isObject()) return response;
            String key = response.path("chat_id").asLong() + ":" + response.path("id").asLong();
            var confirmation = sending.computeIfAbsent(key, id -> new CompletableFuture<>());
            try {
                return confirmation.get(60, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new TdlibProcess.Unavailable();
            } catch (ExecutionException | TimeoutException unavailable) {
                throw new TdlibProcess.Unavailable();
            } finally {
                sending.remove(key, confirmation);
            }
        }

        private void confirmSend(JsonNode update) {
            var message = update.path("message");
            String key = message.path("chat_id").asLong() + ":" + update.path("old_message_id").asLong();
            var confirmation = sending.computeIfAbsent(key, id -> new CompletableFuture<>());
            confirmation.complete("updateMessageSendFailed".equals(type(update)) ? update.path("error") : message);
            CompletableFuture.delayedExecutor(90, TimeUnit.SECONDS).execute(() -> sending.remove(key, confirmation));
        }

        Path fileDirectory() {
            return TdlibAccount.this.fileDirectory(reference.integrationId());
        }

        private boolean canReplaceCredentials() {
            return ("WAIT_LOGIN".equals(state) && !authorizationStarted) || "CONFIGURATION_ERROR".equals(state);
        }

        private void update(JsonNode update) {
            if (!active() || !transport.alive()) return;
            long chatId = update.path("chat_id").asLong();
            switch (type(update)) {
                case "updateAuthorizationState" -> authorization(update.path("authorization_state"));
                case "updateConnectionState" -> {
                    connected = "connectionStateReady".equals(type(update.path("state")));
                    if (connected && "READY".equals(state) && discoveredAt == null) discover(automaticDiscovery);
                }
                case "updateUser" -> {
                    var sender = update.path("user");
                    senders.put(sender.path("id").asLong(), sender);
                }
                case "updateSupergroup" -> recordGroup(supergroups, update.path("supergroup"));
                case "updateBasicGroup" -> recordGroup(basicGroups, update.path("basic_group"));
                case "updateNewChat" -> {
                    var chat = update.path("chat");
                    long id = chat.path("id").asLong();
                    chats.put(id, chat);
                    var lists = ConcurrentHashMap.<String>newKeySet();
                    chat.path("chat_lists").forEach(list -> lists.add(type(list)));
                    chat.path("positions").forEach(position -> lists.add(type(position.path("list"))));
                    membership.put(id, lists);
                    project(id);
                }
                case "updateChatTitle" -> changeChat(chatId, "title", update);
                case "updateChatMessageAutoDeleteTime" -> changeChat(chatId, "message_auto_delete_time", update);
                case "updateChatHasProtectedContent" -> changeChat(chatId, "has_protected_content", update);
                case "updateChatPosition" -> {
                    var position = update.path("position");
                    var lists = membership.computeIfAbsent(chatId, id -> ConcurrentHashMap.newKeySet());
                    String list = type(position.path("list"));
                    if ("0".equals(position.path("order").asText())) lists.remove(list);
                    else lists.add(list);
                    project(chatId);
                }
                case "updateChatLastMessage" -> {
                    var lists = ConcurrentHashMap.<String>newKeySet();
                    update.path("positions").forEach(position -> lists.add(type(position.path("list"))));
                    if (!lists.equals(membership.put(chatId, lists))) project(chatId);
                }
                case "updateChatAddedToList", "updateChatRemovedFromList" -> {
                    var lists = membership.computeIfAbsent(chatId, id -> ConcurrentHashMap.newKeySet());
                    String list = type(update.path("chat_list"));
                    if ("updateChatAddedToList".equals(type(update))) lists.add(list);
                    else lists.remove(list);
                    project(chatId);
                }
                case "updateMessageSendSucceeded", "updateMessageSendFailed" -> confirmSend(update);
                case "updateNewMessage" -> accept(update.path("message"), false);
                case "updateDeleteMessages" -> removeMessages(chatId, update);
                case "updateMessageEdited" -> {
                    if ("READY".equals(state) && channel(chatId) != null && monitored(chatId)) {
                        Thread.ofVirtual().start(() -> {
                            try {
                                var edited = call(payloads.command("getMessage").put("chat_id", chatId)
                                        .put("message_id", update.path("message_id").asLong()));
                                if (edited.path("is_outgoing").asBoolean()) observeOwnEdit(chatId, edited);
                                else accept(edited, true);
                            } catch (TdlibProcess.Unavailable unavailable) {
                                // Reconnect restores transient provider unavailability.
                            }
                        });
                    }
                }
                default -> { }
            }
        }

        private void authorization(JsonNode authorization) {
            String type = type(authorization);
            if ("RESTARTING_LOGIN".equals(state)) return;
            qr = null;
            Instant now = Instant.now();
            codeDelivery = null;
            resendAt = null;
            if ("authorizationStateWaitTdlibParameters".equals(type)) {
                var request = parameters;
                parameters = null;
                if (request == null || "error".equals(type(call(request)))) {
                    state = "CONFIGURATION_ERROR";
                }
                return;
            }
            state = switch (type) {
                case "authorizationStateWaitPhoneNumber" -> {
                    authorizationStarted = false;
                    yield "WAIT_LOGIN";
                }
                case "authorizationStateWaitCode" -> {
                    var info = authorization.path("code_info");
                    codeDelivery = switch (type(info.path("type"))) {
                        case "authenticationCodeTypeTelegramMessage" -> "TELEGRAM";
                        case "authenticationCodeTypeSms", "authenticationCodeTypeSmsWord", "authenticationCodeTypeSmsPhrase" -> "SMS";
                        case "authenticationCodeTypeCall", "authenticationCodeTypeFlashCall", "authenticationCodeTypeMissedCall" -> "CALL";
                        default -> null;
                    };
                    if (info.path("next_type").isObject()) resendAt = now.plusSeconds(Math.max(0, info.path("timeout").asInt()));
                    yield "WAIT_CODE";
                }
                case "authorizationStateWaitPassword" -> "WAIT_PASSWORD";
                case "authorizationStateWaitRegistration" -> "ACCOUNT_NOT_REGISTERED";
                case "authorizationStateWaitEmailAddress" -> "WAIT_EMAIL";
                case "authorizationStateWaitEmailCode" -> {
                    codeDelivery = "EMAIL";
                    resendAt = now.plusSeconds(30);
                    yield "WAIT_EMAIL_CODE";
                }
                case "authorizationStateWaitOtherDeviceConfirmation" -> {
                    String link = authorization.path("link").asText();
                    qr = link.matches("tg://login\\?token=[A-Za-z0-9_-]+={0,2}") ? link : null;
                    yield "WAIT_QR";
                }
                case "authorizationStateReady" -> "VERIFYING_ACCOUNT";
                case "authorizationStateLoggingOut", "authorizationStateClosing", "authorizationStateClosed" -> "DISCONNECTING";
                default -> "AUTHORIZATION_UNAVAILABLE";
            };
            if ("VERIFYING_ACCOUNT".equals(state)) verifyIdentity();
        }

        private void verifyIdentity() {
            if (!verifyingIdentity.compareAndSet(false, true)) return;
            Thread.ofVirtual().name("telegram-account-verification").start(() -> {
                try {
                    var me = call(payloads.command("getMe"));
                    long id = me.path("id").asLong();
                    if (id <= 0 || !active() || !"VERIFYING_ACCOUNT".equals(state)) return;
                    if (connectedElsewhere(id)) {
                        call(payloads.command("logOut"));
                        state = "ACCOUNT_IN_USE";
                        return;
                    }
                    boolean matches = bindIdentity(id);
                    accountName = (me.path("first_name").asText("") + " " + me.path("last_name").asText("")).strip();
                    if (!active() || !"VERIFYING_ACCOUNT".equals(state)) return;
                    state = matches ? "READY" : "ACCOUNT_MISMATCH";
                    if (matches && connected) discover(automaticDiscovery);
                } catch (TdlibProcess.Unavailable unavailable) {
                    // Retry identity lookup without discarding the active authorization.
                } finally {
                    verifyingIdentity.set(false);
                }
            });
        }

        /** The same account in two connections would put every message in the inbox twice. */
        private boolean connectedElsewhere(long id) {
            return Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS (SELECT 1 FROM telegram_account_bindings b JOIN integrations i ON i.id = b.integration_id
                        WHERE b.account_user_id = ? AND b.integration_id <> ? AND i.status <> 'DISABLED')
                    """, Boolean.class, id, reference.integrationId()));
        }

        private boolean bindIdentity(long id) {
            jdbc.update("""
                    INSERT INTO telegram_account_bindings (integration_id, account_user_id)
                    VALUES (?, ?) ON CONFLICT (integration_id) DO NOTHING
                    """, reference.integrationId(), id);
            var bound = jdbc.queryForObject("SELECT account_user_id FROM telegram_account_bindings WHERE integration_id = ?",
                    Long.class, reference.integrationId());
            if (!Long.valueOf(id).equals(bound)) {
                call(payloads.command("logOut"));
                return false;
            }
            automaticDiscovery = Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT automatic_discovery FROM telegram_account_bindings WHERE integration_id = ?
                    """, Boolean.class, reference.integrationId()));
            self = id;
            return true;
        }

        private void changeChat(long chatId, String key, JsonNode update) {
            chats.computeIfPresent(chatId, (id, chat) -> {
                var changed = (ObjectNode) chat.deepCopy();
                changed.set(key, update.path(key));
                return changed;
            });
            project(chatId);
        }

        private void recordGroup(Map<Long, JsonNode> groups, JsonNode group) {
            long id = group.path("id").asLong();
            var previous = groups.put(id, group);
            if (!group.equals(previous)) {
                String groupId = groups == basicGroups ? "basic_group_id" : "supergroup_id";
                chats.forEach((chatId, chat) -> {
                    if (chat.path("type").path(groupId).asLong() == id) project(chatId);
                });
            }
        }

        DiscoveredChannel channel(long chatId) {
            var chat = chats.get(chatId);
            if (chat == null || self <= 0) return null;
            var lists = membership.getOrDefault(chatId, java.util.Set.of());
            if (!lists.contains("chatListMain") && !lists.contains("chatListArchive")) return null;
            var chatType = chat.path("type");
            var group = switch (type(chatType)) {
                case "chatTypeBasicGroup" -> basicGroups.get(chatType.path("basic_group_id").asLong());
                case "chatTypeSupergroup" -> supergroups.get(chatType.path("supergroup_id").asLong());
                default -> null;
            };
            return payloads.discovered(reference.integrationId(), chat, group, self);
        }

        private void project(long id) {
            var route = channel(id);
            if (!active() || !"READY".equals(state)) return;
            if (route != null && (automaticDiscovery || discoverNewChats
                    || policy.resolve(reference.integrationId(), route.externalChannelId()).isPresent())) channels.upsert(route);
            else if (discoveredAt != null) {
                // Initial updates can lack list membership or group metadata. The first complete snapshot
                // reconciles missing chats without resetting valid monitoring windows.
                channels.markInactive(reference.integrationId(), Long.toString(id));
            }
        }

        private boolean monitored(long chatId) {
            return policy.resolve(reference.integrationId(), Long.toString(chatId))
                    .filter(route -> route.active() && route.customerMapped() && !route.ignored()).isPresent();
        }

        private void removeMessages(long chatId, JsonNode update) {
            if (!"READY".equals(state) || channel(chatId) == null || !monitored(chatId)
                    || !update.path("is_permanent").asBoolean() || update.path("from_cache").asBoolean()) return;
            String conversation = Long.toString(chatId);
            Instant occurred = Instant.now();
            for (var message : update.path("message_ids")) {
                String id = message.asText();
                var target = jdbc.query("""
                        SELECT m.author_external_id, m.external_thread_key
                        FROM messages m JOIN cases c ON c.id = m.case_id
                        WHERE c.integration_id = ? AND c.external_conversation_id = ?
                          AND m.external_message_id = ? AND m.kind = 'CUSTOMER' AND m.inbound
                        """, (row, index) -> new String[]{row.getString(1), row.getString(2)},
                        reference.integrationId(), conversation, id).stream().findFirst().orElse(null);
                if (target == null) {
                    // A message sent from this account through USI was revoked in a Telegram client.
                    ownMessages.observe(IntegrationProvider.TELEGRAM, reference.integrationId(), conversation,
                            conversation, id, null, (com.unifiedsupportinbox.messaging.RichText.Body) null, true, occurred);
                    continue;
                }
                String event = "account:" + chatId + ":" + id + ":delete";
                var payload = json.createObjectNode().put("telegramAccountEvent", event).put("chatId", conversation)
                        .put("messageId", id).put("authorId", target[0]).put("topicId", target[1])
                        .put("text", "").put("occurredAt", occurred.getEpochSecond()).put("mutation", "DELETE");
                inbound.acceptMessage(reference.integrationId(), conversation, occurred, event, payload.toString(),
                        UUID.randomUUID().toString());
            }
        }

        /** Only messages USI delivered with a confirmed target are reconciled; other outgoing messages are ignored. */
        private void observeOwnEdit(long chatId, JsonNode message) {
            long id = message.path("id").asLong();
            if (!active() || !"READY".equals(state) || id <= 0 || message.path("edit_date").asLong() <= 0) return;
            var content = message.path("content");
            boolean text = "messageText".equals(type(content));
            if (!text && TdlibPayloads.file(content) == null) return;
            String conversation = Long.toString(chatId);
            var formatted = content.path(text ? "text" : "caption");
            var entities = json.createArrayNode();
            TelegramText.copyTdlib(formatted.path("entities"), entities);
            // getMessage returns the current content, so it is ordered by the time it was observed.
            ownMessages.observe(IntegrationProvider.TELEGRAM, reference.integrationId(), conversation, conversation,
                    Long.toString(id), null, TelegramText.read(formatted.path("text").asText(), entities).body(), false,
                    Instant.now());
        }

        private void accept(JsonNode message, boolean edit) {
            if (!active() || !"READY".equals(state)) return;
            var route = channel(message.path("chat_id").asLong());
            var update = payloads.incoming(message, route, self, edit);
            if (update == null) return;
            long userId = message.path("sender_id").path("user_id").asLong();
            var sender = senders.get(userId);
            if (sender != null) {
                if ("userTypeBot".equals(type(sender.path("type")))) return;
                String name = (sender.path("first_name").asText() + " " + sender.path("last_name").asText()).strip();
                if (!name.isEmpty()) update.payload().put("authorName", name.substring(0,
                        name.offsetByCodePoints(0, Math.min(200, name.codePointCount(0, name.length())))));
            }
            quote(message, update);
            inbound.acceptMessage(reference.integrationId(), update.chatId(), update.sentAt(), update.eventId(),
                    update.payload().toString(), UUID.randomUUID().toString());
        }

        /** The answered message as this application stored it; anything else stays out. */
        private void quote(JsonNode message, TdlibPayloads.Incoming update) {
            var answered = message.path("reply_to");
            if (!"messageReplyToMessage".equals(type(answered))
                    || answered.path("chat_id").asLong() != message.path("chat_id").asLong()) return;
            jdbc.query("""
                    SELECT COALESCE(m.author_name, u.display_name) AS author, m.body, m.body_format
                    FROM messages m JOIN cases c ON c.id = m.case_id LEFT JOIN users u ON u.id = m.author_user_id
                    WHERE c.integration_id = ? AND c.external_conversation_id = ? AND m.external_message_id = ?
                      AND m.deleted_at IS NULL LIMIT 1
                    """, row -> {
                        String words = com.unifiedsupportinbox.messaging.RichText.words(row.getString("body"),
                                com.unifiedsupportinbox.messaging.MessageBodyFormat.valueOf(row.getString("body_format")));
                        String chosen = answered.path("quote").path("text").path("text").asText("");
                        update.payload().putObject("quote").put("author", row.getString("author"))
                                .put("text", chosen.isBlank() ? words : chosen);
                    }, reference.integrationId(), update.chatId(), answered.path("message_id").asText());
        }

        private void discover(boolean exposeNew) {
            if (!discovering.compareAndSet(false, true)) return;
            discoverNewChats = exposeNew;
            discoveryAttemptAt = Instant.now();
            Thread.ofVirtual().name("telegram-discovery").start(() -> {
                try {
                    var snapshot = new java.util.HashMap<Long, java.util.Set<String>>();
                    for (String listType : new String[]{"chatListMain", "chatListArchive"}) {
                        while (active() && "READY".equals(state)) {
                            var request = payloads.command("loadChats").put("limit", 100);
                            request.set("chat_list", payloads.command(listType));
                            var response = call(request);
                            if ("error".equals(type(response))) {
                                if (response.path("code").asInt() != 404) return;
                                break;
                            }
                        }
                        if (!active() || !"READY".equals(state)) return;
                        var listing = payloads.command("getChats").put("limit", 20_000);
                        listing.set("chat_list", payloads.command(listType));
                        var result = call(listing);
                        if (!"chats".equals(type(result))) return;
                        result.path("chat_ids").forEach(id -> snapshot
                                .computeIfAbsent(id.asLong(), key -> ConcurrentHashMap.newKeySet()).add(listType));
                        // Never make existing chats unavailable based on a truncated catalog.
                        if (result.path("chat_ids").size() >= 20_000) return;
                    }
                    if (active() && "READY".equals(state)) {
                        transport.awaitUpdates();
                        membership.keySet().retainAll(snapshot.keySet());
                        snapshot.forEach(membership::put);
                        var known = new java.util.HashSet<String>();
                        for (long id : snapshot.keySet()) {
                            var route = channel(id);
                            if (route != null) {
                                known.add(route.externalChannelId());
                                project(id);
                            }
                        }
                        channels.markMissingInactive(reference.integrationId(), known);
                        discoveredAt = Instant.now();
                    }
                } catch (TdlibProcess.Unavailable unavailable) {
                    // A subsequent discovery or reconnect can resume loading dialogs.
                } finally {
                    discoverNewChats = false;
                    discovering.set(false);
                }
            });
        }
    }
}
