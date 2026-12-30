# Unified Support Inbox - Provider Integrations

**Status:** FROZEN for v1

USI uses a provider-neutral core. Provider-specific details belong in adapters; Case workflow, Message semantics, SLA, unread and permissions remain backend-owned product rules.

## 1. Common integration model

### 1.1 Integration identity

- One active integration per `(provider, workspace_external_id)` in one deployment.
- Configuration status: `CONFIGURING`, `ENABLED`, `DISABLED`.
- Runtime health: `UNKNOWN`, `HEALTHY`, `DEGRADED`, `UNAVAILABLE`.
- Configuration status and health are independent.

### 1.2 Disabled integration

Disabling an integration:

- does not delete historic Cases or Messages;
- blocks normal outbound delivery;
- may still authenticate/deduplicate new callbacks for safe technical accounting;
- does not create new Case/Message/SLA business content from those events.

### 1.3 Channel discovery

A previously known channel that disappears from discovery is marked inactive, not hard deleted. Rediscovering the same external identity reactivates the same record.

### 1.4 Ignored channels

`channel.ignored=true` is a per-Channel prospective ingestion rule. Provider requests are still authenticated and deduplicated and the inbound event is recorded with `IGNORED_BY_CHANNEL`, but no Case, Message, SLA or read-state is created. Existing Cases/messages are not rewritten and ignored inbound content is not shown as ordinary inbox content.

### 1.5 Test connection

Manual Test connection:

- timeout: 10 seconds;
- may update health and a sanitized error code;
- must not silently enable/disable the integration;
- must not modify Case workflow.

### 1.6 Inbound pipeline

Conceptual flow:

```text
Provider callback
  -> authenticate / verify signature
  -> durable inbound-event insert + dedup identity
  -> fast acknowledgement to provider
  -> asynchronous normalization
  -> resolve integration/channel/customer/conversation identity
  -> provider-neutral Message/Case command
  -> transactional DB changes + outbox
  -> realtime projection
```

Heavy provider processing must not hold open the callback request unnecessarily.

### 1.7 Outbound pipeline

```text
USI workflow command
  -> durable logical Message
  -> transactional outbox
  -> provider delivery worker
  -> provider adapter
  -> Message SENT / DELIVERED / FAILED
  -> workflow continuation if the command depends on provider success
```

Provider HTTP calls never occur inside an open business database transaction.

### 1.8 Retry

Transient provider delivery failures:

- honor `Retry-After`;
- exponential backoff + jitter;
- max 8 attempts in 24 hours.

Permanent errors become `FAILED`. Retry always reuses the same logical Message.

## 2. Slack

### 2.1 V1 scope

Supported:

- public channels the app can access;
- private channels the app can access;
- Slack Connect channels the app can access.

Out of v1:

- direct messages;
- group DMs.

### 2.2 Grouping

A Slack root message/thread identity maps to one active Case generation. Replies in the thread belong to that Case. After a terminal Case, the next customer activity creates a new linked Case generation rather than reopening the terminal Case.

### 2.3 Who is the customer

In a monitored customer channel, a human message not originating from the USI app/bot is CUSTOMER content. Supported support replies are sent through USI. A support employee typing directly in Slack is not a separate supported agent workflow in v1.

### 2.4 Unmapped channels

User-approved local Slack intake override (2026-11-09): enabled integrations reconcile
bot membership every 30 seconds. Discovery accepts only supported public/private/Slack
Connect channels where `is_member=true`, preserves existing mappings and ignored flags,
and marks missing channels inactive only after a complete successful paginated snapshot.
Discovery failures preserve the previous snapshot. No history is imported.

Authenticated human messages in discovered, active, non-ignored Slack channels create
Cases and Messages even when the channel has no Customer mapping. The Case customer
is NULL and inbox/detail/analytics display **Nie przypisano**. No synthetic or real
Customer is guessed. Existing Case read DTOs retain a non-null UUID field: reserved
zero UUID `00000000-0000-0000-0000-000000000000` represents this unassigned
projection, never a Customer record. Other providers retain their existing customer-mapping requirement.
Messages arriving before discovery retry durably rather than being silently discarded.

### 2.4a Readable message text (2026-12-03)

- Created and edited bodies normalise Slack markup to readable text: `<@U…>` becomes `@display name`, `<#C…|name>` becomes `#name`, `<!here>`/`<!channel>`/`<!subteam^…|label>` become `@here`/`@channel`/`@label`, `<url|label>` becomes `label (url)`, and `&lt; &gt; &amp;` are unescaped.
- Display names come from `users.info` (bot scope `users:read`). The lookup runs before the inbound database transaction, never inside it, and is cached for 6 hours (10 minutes for misses), with at most 20 lookups per event. If a lookup fails or the scope is missing, the raw identifier is kept and ingestion is never blocked. Tests disable the lookup with `usi.providers.slack.user-directory.enabled=false`.

### 2.5 Edits and deletes

- Customer edit updates the existing Message and `edited_at`; it produces activity and unread.
- Owner override 2026-11-19: customer delete marks the existing Message deleted (`deleted_at`) and preserves its last accepted body, author, timestamps and attachments under normal retention. The UI shows a muted deletion marker and retained information. It does not create/reopen a Case; later edits cannot resurrect it. Historic erased body is not automatically reconstructed.
- Edits/deletes target the original provider Message across Case generations, with row locks and stale/duplicate suppression. Missing originals retry as `MESSAGE_MUTATION_TARGET_PENDING`; they never create a Case. Edits of read Messages reset eligible read projections; deleted Messages cannot be resurrected by a late edit.
- A transactional `message.updated` outbox event triggers an authenticated per-Case realtime hint; clients refetch the persisted conversation, activity and list.

### 2.6 Request verification and ACK

- Verify Slack request signature/HMAC over the raw request body.
- Reject replay outside a 5-minute timestamp window.
- Use constant-time signature comparison.
- Never log signing secrets.
- Provider ACK must satisfy Slack's required deadline; USI internal target is p95 <500ms and p99 <1s, with heavy work asynchronous after durable ingest.

### 2.7 History and recovery

- No automatic full historical import on first connection.
- `monitoring_started_at` is the boundary for normal live Case creation.
- Owner override 2026-11-20: optional manual from-date/all-available-history and durable automatic interval/window recovery for Slack and Teams supersede the seven-day limit. Normal live intake retains its monitoring boundary; explicitly requested recovery can precede it.
- Recovery is disabled by default and does not start at first connection. See [History recovery](HISTORY_RECOVERY.md).
- All backfill is deduplicated against live intake.

### 2.8 Health

Silence does not mean failure. Enabled Slack integrations perform a lightweight auth/health check about every 15 minutes.

- revoked/invalid auth -> `UNAVAILABLE`;
- repeated transient faults -> `DEGRADED`;
- successful health restores `HEALTHY`.

### 2.9 Outgoing identity

Optional agent signature exists but is OFF by default. USI does not silently append an agent name to customer-facing text without configuration.

### 2.10 Vendor evolution

Exact Slack scopes, API paths and compatible SDK versions are chosen from current official vendor documentation at implementation time. Updating those technical details does not require a product decision when the frozen behavior remains unchanged.

## 3. Microsoft Teams

### 3.1 V1 scope

Supported:

- standard Teams channels;
- group chats.

Out of v1:

- private channels;
- shared channels.

Future vendor support does not automatically expand v1.

### 3.2 Permissions

Use resource-specific consent (RSC) and the least permissions needed for the configured context. Avoid organization-wide message read when it is not necessary.

### 3.3 Standard channel grouping

- One root post/thread = one active Case generation.
- Replies belong to that Case.
- Customer activity after terminal -> new linked Case.

### 3.4 Group chat grouping

A group chat is linear for v1: exactly one active Case per group chat. After terminal state, the next customer message starts a linked Case.

### 3.5 Customer identity

Human content in a monitored context that does not originate from the USI app/bot is CUSTOMER content. Support agents reply through USI.

### 3.5a Mentions (2026-12-03)

- `<at>name</at>` mention markup becomes `@name` for every `textFormat` before the remaining markup is stripped, so mentions stay readable in Case text and previews.

### 3.6 Edits/deletes

- Edit updates the existing Message, creates activity and unread.
- Delete is represented only if Microsoft supplies a trustworthy event; do not fabricate missing delete history.

### 3.7 History/recovery

- No full historic import at onboarding.
- `monitoring_started_at` is the normal boundary.
- Recovery default 24 hours, max 7 days where the specific Teams API/context supports it.

### 3.8 Outbound

Use supported normal app/bot posting mechanisms. Migration-only posting APIs are not normal support delivery. Agent signature is OFF by default.

## 4. Telegram

### 4.1 V1 scope

Supported:

- private chats;
- groups/supergroups;
- forum topics in groups/supergroups.

Out of v1:

- broadcast channels.

Telegram account mode is part of the [owner-approved contract](PRODUCT_CONTRACT.md#owner-approved-telegram-account-integration-2026-11-30). It is distinct from the Bot API webhook below. The official user API supplies account updates, and USI applies its channel allowlist at ingress. TDLib exposes an account-level authorization, and its chat discovery objects can contain a last-message preview. The owner permits receipt in memory. Persist only the identifiers, titles and chat types needed to configure monitoring. Message, chat-information, file-index and secret-chat caches are disabled in the TDLib session. Newly discovered chats are Ignored by default. See [account setup and operational limits](TELEGRAM_ACCOUNT.md). [TDLib schema](https://github.com/tdlib/td/blob/master/td/generate/scheme/td_api.tl) · [Telegram API terms](https://core.telegram.org/api/terms).

### 4.2 Grouping

- Forum topic/thread -> one active Case generation per topic.
- Chat without topics -> one active Case per chat.
- After terminal, the next customer message starts a linked Case.

### 4.3 Webhook authentication

Staging and production require a random Telegram `secret_token`. The callback verifies `X-Telegram-Bot-Api-Secret-Token` before business processing.

Subscribe only to update types actually needed by USI.

### 4.4 History

There is no historical import at connection time. USI handles new updates after integration activation and monitoring start. The Bot API callback acknowledges unsupported or unmonitored updates without persisting payloads or creating outbox events. Processing rechecks the current monitored interval under a row lock. Reactivation starts a fresh interval and leaves prior Case history intact. Telegram timestamps have second precision, so the callback excludes updates whose timestamp cannot establish that they were sent after monitoring started.

### 4.5 Edits and loop prevention

- `edited_message` updates the existing logical Message and creates unread/activity.
- USI bot's own outbound messages are never interpreted as CUSTOMER inbound.

### 4.5a Bot connected in Settings

- `POST /api/v1/admin/integrations/telegram-bot` and `GET`/`PUT /api/v1/admin/integrations/{integrationId}/telegram-bot`, ADMIN + `manage_integrations`. The token is verified with `getMe`, then `setWebhook` registers `USI_TELEGRAM_CALLBACK_URL` with a random secret; both values are stored encrypted under `installed/telegram/<bot id>` and never returned. Saving again repairs the webhook after an address change; a token of another bot is refused.
- A chat becomes a monitored channel of the default customer with its first message, a group already when the bot is added. Its name follows Telegram. `/start` and service messages open no Case. A chat already monitored by another Telegram connection starts switched off, and messages written by the installation's own shared account are not treated as a customer.
- Text and captions, one file per message (Bot API limit 20 MB, scanned like every attachment), replies, edits and deletions are supported. Stickers, locations, contacts and polls arrive as a labelled text. The Bot API does not report messages deleted by customers.
- Bots read ordinary group messages only with BotFather privacy mode off; the bot form warns when it is on.
- A bot and the shared account may be connected together: a reply always leaves through the connection that received the chat.
- Every part is recorded before sending; a send without confirmation becomes `TELEGRAM_DELIVERY_UNCERTAIN` and is not repeated.

### 4.6 Provider message limits

If Telegram requires one logical USI Message to be split into multiple provider delivery parts, the database still exposes one logical Message with ordered provider-part delivery metadata.

## 4A. E-mail (DEC-EMAIL-CHANNEL-001)

The full contract is in [EMAIL_CHANNEL.md](EMAIL_CHANNEL.md). Summary:

- **Integration:** one `EMAIL` integration per IMAP/SMTP mailbox, created by the mailbox endpoint, not by bot onboarding. Sign-in uses a password; OAuth for Microsoft 365/Google is a later phase.
- **Channels:** each sender address is a channel with grouping strategy `EMAIL_THREAD`. A new sender is assigned to the mailbox's default customer, and the administrator can remap or ignore it on the Channels tab.
- **Grouping:** `In-Reply-To`/`References` resolve the thread through the mailbox thread index. A new e-mail opens a conversation of its own. Active Case and resolved-reply rules are the common ones.
- **Ingress:** polling (no webhook), read-only with peek, cursor by UID and `UIDVALIDITY`. Only mail received after connecting is read; there is no history import or recovery.
- **Loop prevention:** automatic replies, delivery reports, bounces and the mailbox's own copies are dropped before intake.
- **Outbound:** plain-text SMTP reply to the conversation's sender with threading headers. The `Message-ID` is derived from the idempotency key; only `CLEAN` attachments are sent.
- **Edits/deletes:** e-mail has none; a deleted message only stops a pending attachment transfer (`EMAIL_FILE_MESSAGE_DELETED`).

## 4B. WhatsApp (DEC-WHATSAPP-CHANNEL-001)

- **API:** Meta WhatsApp Business Cloud API through the Graph API (`usi.providers.whatsapp.graph-base-url`, default `v23.0`). Calls run outside database transactions with timeouts and no redirects.
- **Connection:** `POST /api/v1/admin/integrations/whatsapp` reads the phone number (`display_phone_number`) with the given token before anything is stored. Secrets live under `installed/whatsapp/<phone_number_id>`: `access-token`, `app-secret` and the generated `verify-token`.
- **Automatic webhook set-up:** with `businessAccountId` (WhatsApp Business Account ID) the server, after storing the number, reads the app of the token (`GET /app`), subscribes it to `messages` (`POST /{app}/subscriptions`), subscribes the account (`POST /{waba}/subscribed_apps`) and sets the number's own address (`webhook_configuration`). Any refusal leaves the number connected and `webhookRegistered=false`, and the form shows the address and verify token for manual entry. The address comes from `USI_WHATSAPP_CALLBACK_URL` or the public base URL and must be HTTPS. Saving again repeats the set-up.
- **Own number:** the optional six-digit `registrationPin` registers a verified number for the Cloud API (`POST /{phone_number_id}/register`); it is never stored or audited. A test number needs no PIN.
- **Webhook:** `GET /api/v1/provider-callbacks/whatsapp/{integrationId}` answers Meta's verification with `hub.challenge` when `hub.verify_token` matches. `POST` checks `X-Hub-Signature-256` (HMAC-SHA256 of the raw body with the app secret) before parsing, accepts only changes for the number's `phone_number_id` and stores them in the durable inbound queue; a worker turns them into messages.
- **Grouping:** `WHATSAPP_CONTACT` — one channel per customer `wa_id`, one active Case per contact. Reactions and delivery statuses are ignored; media become a text placeholder.
- **Replies:** `POST /{phone_number_id}/messages` with `type=text` (at most 4096 characters, link previews off) and `context.message_id` when the agent quotes a message. The server rejects attachments and enforces the 24-hour window from the newest inbound customer message in the contact's channel. Error 131047 is reported as `WHATSAPP_WINDOW_CLOSED`; a timeout without an answer is not retried (`WHATSAPP_DELIVERY_UNCERTAIN`), because the API has no idempotency key.
- **Test connection:** reads the phone number with the stored token.

## 4C. Discord (DEC-DISCORD-CHANNEL-001)

- **API:** Discord REST v10 (`usi.providers.discord.api-base-url`) and the Gateway (`usi.providers.discord.gateway-url`) with intents GUILDS, GUILD_MESSAGES and MESSAGE_CONTENT. The bot token is sent as `Authorization: Bot …` only.
- **Connection:** `POST /api/v1/admin/integrations/discord` reads the server with the token (`DISCORD_BOT_NOT_IN_SERVER` when the bot is missing), stores the token under `installed/discord/<guild_id>` and discovers text channels (types 0 and 5), which start ignored. `POST /{id}/discord-server/refresh-channels` repeats discovery.
- **Gateway:** one connection per server, held through a database lease (60 s) so only one application instance reads it; heartbeat with zombie detection, resume and backoff. Fatal close codes stop reconnecting for ten minutes and are shown in the server dialog (`DISCORD_TOKEN_INVALID`, `DISCORD_MESSAGE_CONTENT_INTENT_DISABLED`).
- **Grouping:** `DISCORD_ROOT_THREAD` — the conversation is the parent channel; the thread key is the thread id for messages in a thread, the key of the answered message for replies, otherwise the message's own id. Only default and reply messages from people are read; attachments are noted, not imported.
- **Replies:** into the thread when the Case has one, otherwise to the channel as a reply to the first message (`fail_if_not_exists=false`), at most 2000 characters, `allowed_mentions.parse=[]`, with `nonce` + `enforce_nonce` derived from the idempotency key. HTTP 429 is retried after `retry_after`.
- **Test connection:** reads the server with the stored token.

## 4C-2. Personal Teams accounts (DEC-TEAMS-PERSONAL-001)

- **Program:** a separately distributed bridge program (AGPL-3.0, built on the `msteams` package of mautrix-teams, not part of this repository) runs as one child process per account and speaks JSON lines over stdin/stdout. `USI_TEAMS_PERSONAL_BRIDGE` holds its path; without it the provider is unavailable. It writes no files or logs, and its diagnostics are discarded.
- **Sign-in:** `POST /api/v1/admin/integrations/teams-personal` adds the account (`unofficialAcknowledged` required). `POST /{id}/teams-personal-account/login` starts Microsoft's device-code sign-in, `GET /{id}/teams-personal-account` returns state, code and page address, `/logout` forgets the session. The rotating session is stored encrypted under `installed/teams-personal/<uuid>` (key `session`) and passed only over stdin.
- **Reading:** the provider pushes events of every chat to the signed-in account, so filtering happens twice: the bridge drops content of chats that are not approved, and the application stores an event only if the channel is on at that moment. `teams_personal_approvals.approved_at` is the read-from moment. History is requested for approved chats only, after a reconnection and every 10 minutes; repeated messages are deduplicated.
- **Grouping:** `TEAMS_PERSONAL_CHAT`, one active Case per chat.
- **Replies:** clientmessageid is derived from the idempotency key, but Teams documents no deduplication, so `TEAMS_PERSONAL_DELIVERY_UNCERTAIN` is final. Rate limits and a missing connection are retried.
- **New chats and names:** roster, topic and unknown-chat events refresh the chat list after two seconds (at most every 30 seconds for messages); a new topic is reported at once.
- **Images:** the bridge passes only addresses of image objects on Teams' own media hosts, because the address comes from the sender. `teams_personal_attachment_jobs` downloads each through the bridge into a temporary file, the type is taken from the content, and the image enters quarantine and scanning. An outgoing reply uploads all its files first; a failed upload sent nothing and is retried. Text and images are one message. Each document follows as a `RichText/Media_GenericFile` message with its own client id; when one of them fails after an earlier part was sent, the result is uncertain and never resent. Deleting the reply deletes its documents too. OneDrive files of a customer are passed on as a name and an https link.
- **Reactions:** Teams reports the whole state of a message; `message_reactions` is replaced with it. `PUT /api/v1/messages/{messageId}/reactions` (`emoji`, `active`) is limited to the Case owner.
- **Live-verified 2026-12-25 with test accounts:** sign-in, one-to-one and group chats, replies, edits in both directions.

## 4D. Slack and Teams sender mode (DEC-SENDER-MODE-001)

- **Per connection (DEC-MANY-CONNECTIONS-001, V89):** the state lives in `integration_senders`, one row per Slack or Teams integration, and the account secret under `installed/support-account/<integrationId>`. Paths are `GET/PUT /api/v1/admin/integrations/{integrationId}/sender-mode`, `POST …/{integrationId}/support-account/oauth/start` and `DELETE …/{integrationId}/support-account`; the callback address did not change. `GET/PUT …/sender-mode/{provider}` is the choice for the next connection. `teams_applications` holds a Microsoft application of its own for a connection; without it the server's application is used. Where the points below say "per provider", read "per connection".
- **Files and posts of the Teams account (DEC-ACCOUNT-FILES-001):** a channel-based Case is answered with `POST /teams/{team}/channels/{channel}/messages`. Images up to 2.9 MB are hosted contents; other files go to the channel's `filesFolder` and are attached as `reference`. This needs delegated `Files.ReadWrite.All`, granted when the account is connected again. A document a customer attaches in a channel is read with the same permission when no storage was configured for the channel; the link comes from the sender, so only the channel's own `filesFolder` is allowed (`TEAMS_FILE_SOURCE_OUTSIDE_CONFIGURED_STORAGE` otherwise).

- **Read:** `GET /api/v1/admin/integrations/sender-mode/{provider}` for `SLACK` and `TEAMS` returns `provider`, `mode` (`BOT` by default), `version` and `supportAccountReady` (true once the shared account credential is stored). Other providers return 400. Connecting changes `mode` only when the administrator had planned it (`plannedMode`).
- **Change (N08):** `PUT` on the same path with `{"mode":"BOT|SUPPORT_ACCOUNT","version":n}`, ADMIN + `manage_integrations`. A stale version returns 409; the current mode with the current version is a no-op. A change bumps the version (queued replies with the old version stop) and audits `SENDER_MODE_CHANGED`. `SUPPORT_ACCOUNT` returns 400 without a connected account of the active Integration's workspace/tenant, for both providers; Slack and Teams are enabled since 2026-12-25. Discovery and history-window settings are not touched.
- **Choice before connecting:** `PUT …/sender-mode/{provider}/plan` with `{"mode":"BOT|SUPPORT_ACCOUNT"}` stores `plannedMode` without changing who sends (audit `SENDER_MODE_PLANNED`). When the shared account is then authorised, `SUPPORT_ACCOUNT` becomes the mode (audit `SENDER_MODE_CHANGED`). An explicit `PUT` change clears the plan.
- **Support-account OAuth (N03):** ADMIN + `manage_integrations`, base `/api/v1/admin/integrations/sender-mode/{provider}/support-account`. `POST /oauth/start` returns `authorizeUrl` (Slack: `user_scope=chat:write,files:write`, no PKCE; Teams: Microsoft Graph delegated `ChannelMessage.Send` and `ChannelMessage.ReadWrite`, which needs tenant admin consent, with `offline_access openid profile` and PKCE S256; Microsoft puts `oid` in the id_token only with `profile`). `GET /oauth/callback` redirects to settings with `supportAccount=connected` or `supportAccount=error&reason=…` (`STATE_MISMATCH`, `ACCESS_DENIED`, `PROVIDER_ERROR`, `MISSING_CODE`, `NO_INTEGRATION`, `OAUTH_NOT_CONFIGURED`, `EXCHANGE_FAILED`, `WORKSPACE_MISMATCH`, `TENANT_MISMATCH`). `DELETE` disconnects idempotently (204). The state is single-use, bound to the session and the platform, valid 10 minutes; a mismatching state does not consume the pending one. The Slack team id / Teams tenant id (`tid`) must equal the installed integration's workspace, and the provider must return an identity (Slack user id, Teams `oid`); otherwise nothing is stored. The token exchange runs outside any DB transaction. One credential per provider is stored AES-GCM encrypted in `provider_installed_secrets` under `installed/support-account/{slack|teams}` (key `support-account`); renewal replaces it. The bot `secret_ref`, status and history are untouched, there is no fallback between bot and support account, and the OAuth client secret is read from the provider's default secret reference (same Slack/Teams app as the bot). The Teams integration's `workspaceExternalId` is the Entra tenant id (live-verified 2026-12-25). A refused Teams exchange logs only the stage and the numeric Microsoft error code.
- **Storage:** `integration_sender_modes`, one row per provider, no channel or customer columns and no secret material. Existing bot sending, monitoring and discovery are unchanged.
- **Reply snapshot (N02):** when a reply is queued, `messages.sender_mode`, `sender_version` and `sender_identity_ref` (an opaque internal reference, never a token) are stored with it and in the operator's `CASE_REPLY_SENDER` audit event. Older and system Messages are `BOT` without a version. The snapshot is never replaced: a manual retry reuses it.
- **Stop rules:** the delivery worker, on first send and on every automatic or manual retry, fails the Message permanently with `SENDER_VERSION_CHANGED` when the provider's current version differs from the snapshot, and with `SENDER_ACCOUNT_NOT_CONNECTED` for a `SUPPORT_ACCOUNT` snapshot without a stored connection. Both stop before any provider call and never fall back to the bot. The check happens at claim, before the HTTP call and outside the transaction that performs it; a change in the instant between the check and the call is not covered. Neither code is manually repairable; the operator sends a new reply.
- **Teams Graph reply (N04):** a `SUPPORT_ACCOUNT` snapshot for Teams is sent as `POST {graph}/teams/{team}/channels/{channel}/messages/{root}/replies` with the shared account's token; the bot is not called. It needs the connected account to belong to the configured tenant (`SENDER_ACCOUNT_TENANT_MISMATCH`), a standard channel with a Graph team id, channel id and numeric root id (`TEAMS_GRAPH_TARGET_UNAVAILABLE`; group chats are not supported). The text is sent as HTML when it is formatted. An expired access token is renewed with the refresh token before sending; a refused renewal fails with `TEAMS_AUTH_FAILED`. While such a reply is in flight, new messages of that channel wait and are retried, so an early webhook of the reply does not become a customer message. Only 429 is retried automatically; a network error, 408, 5xx, a success without a message id or an expired worker lease ends as `TEAMS_DELIVERY_UNCONFIRMED` and is never replayed. The author can delete such a reply with `POST …/replies/{id}/softDelete` when `ChannelMessage.ReadWrite` was granted (`SENDER_ACCOUNT_DELETE_NOT_AUTHORIZED` otherwise: connect the account again); an unknown outcome waits for the Teams deletion event. Editing is not offered (`SENDER_ACCOUNT_EDIT_UNSUPPORTED`). A token renewal asks only for the permissions granted at connection. `usi.providers.teams.graph-base-url` defaults to Graph v1.0 and is overridden only by tests. Live check 2026-12-25 (local, uncommitted): a thread reply was authored by the shared account and stayed one Message without a new Case. `softDelete` is sent with a `{}` body: without one Graph answers 411. Live-verified 2026-12-25 (delete).
- **Slack user-token reply (N05):** a Slack `SUPPORT_ACCOUNT` snapshot is sent with `chat.postMessage` using the shared `xoxp-` token, the persisted channel, root `thread_ts` and the Message's `client_msg_id`; the bot token is not read. The account needs an identity and the Integration's workspace (`SENDER_ACCOUNT_WORKSPACE_MISMATCH`). Files are uploaded with the same token after the text; without the `files:write` permission neither is sent (`SENDER_ACCOUNT_ATTACHMENTS_UNSUPPORTED`: connect the account again). A retry never repeats the text, and the bot token only checks (`files:read`) whether a file already reached the thread. The file id is stored before Slack shares the file, so its webhook is not a customer message. A reply with files cannot be deleted from USI. Edit and delete use the same user token, never the bot, with the same account and workspace checks; their webhooks update the reply and are not customer commands. Errors are classified like bot sends (429 honours `Retry-After`) but never change the bot Integration's health. `auth_revoked` is a permanent authentication error for both senders (for the bot it also marks the Integration disconnected). Live check 2026-12-25 (local, uncommitted): a thread reply was authored by the shared account and stayed one Message without a new Case. Live-verified 2026-12-25 (text file in a private channel).

## 5. Attachments across providers

Slack inbound replies, including `thread_broadcast`, use the event's
`thread_ts` to select the Case and the integration, channel and message `ts`
to identify the reply. The broadcast's embedded `root` is presentation metadata.
Equivalent callbacks may contribute new file IDs to the existing reply.
The message and its file references commit before Slack file I/O. A separate
worker uses `files.info`, the authenticated Slack download and the attachment
scanner. History displays download and scan failures independently of the
message. Only a clean file has a download link.

All providers inherit the same attachment security pipeline:

1. authenticated access to the provider attachment or upload;
2. SSRF-safe fetch rules where a server-side fetch is needed;
3. streaming to object storage;
4. MIME/type checks;
5. malware/archive safety scan;
6. only `CLEAN` can be normally sent/downloaded.

The provider's lower size/type limit always wins over the global USI limit.

### Teams attachment transfer (owner-approved, 2026-11-19)

The Teams Connector callback commits text and a durable per-message file job before
provider I/O. Images are read from trusted provider endpoints or Graph
`hostedContents`; reference documents are resolved within the explicitly configured
SharePoint drive. Customer HTML image URLs are never a source of server-side fetches.
The existing object storage, file policy and scanner gate download and outbound use.
Limits are 10 files, 25 MiB per file and 50 MiB per logical message.

RSC `ChannelMessage.Read.Group` / `ChatMessage.Read.Chat` authorizes message reads;
it does not grant access to referenced SharePoint/OneDrive files. The owner approved
Graph application `Sites.Selected` and `write` on the USISandbox site for the sandbox.
Another site requires a separate explicit administrator grant. No tenant-wide file
permission is granted to the bot. Per-context `metadata_json.teamsFiles` holds the
approved drive ID, destination folder ID and exact SharePoint host allowlist.
Group-chat OneDrive files outside the selected storage remain a visible authorization
error until their storage is explicitly approved; the adapter never broadens access.

Outbound uses the normal Bot Connector reply in the original conversation/root.
Small supported images use native image attachments; other clean images/documents
are uploaded to the configured channel folder and linked in an Adaptive Card in
the same reply. These links retain Microsoft 365 membership-based authorization;
they are neither anonymous shares nor USI download URLs. Stable per-attachment
paths and stored drive/item checkpoints prevent duplicate uploads on ordinary retry.
Recorded Connector acceptance skips both upload and a second customer-visible send.
Connector HTTP 202 may carry no `ResourceResponse`. Its actual HTTP acceptance is
checkpointed separately, without inventing a provider message ID; it finalizes SENT
and the shared human-response SLA at delivery finalization, rather than enqueue time.
An ambiguous Connector send remains non-retryable pending inspection of the thread.

Failed inbound transfers remain visible. An administrator with `manage_integrations`
can use Settings → Integrations → Retry Teams attachments after repairing consent
or configuration. The endpoint only schedules existing failed jobs for that enabled
Teams integration; it creates no message or Case and does not alter SLA. Policy and
quarantine failures cannot be bypassed by retry. Automatic transient retries are
bounded to eight attempts and 24 hours, respecting provider Retry-After.

## 6. Provider-neutral guarantees

Teams history recovery can use an authenticated selected-team installation service
reference before a human posts in a discovered channel. Identity is still scoped
by integration, selected team and exact Graph channel/thread IDs; removal and
selected-team changes fail closed. No permission grant or automatic import is
introduced. See [history routing validation](TEAMS_HISTORY_ROUTING_VALIDATION.md)
and [recovery configuration/diagnostics](HISTORY_RECOVERY.md).

Provider adapters must not decide:

- who may Claim/Reply/Resolve;
- Case state transitions;
- SLA pause/resume semantics;
- read/unread rules;
- audit retention;
- permission catalog.

They normalize provider capabilities into the frozen domain contract. Unsupported vendor behavior is surfaced explicitly rather than changing the product model silently.

## Owner-approved admin onboarding (2026-11-20)

[Provider onboarding](PROVIDER_ONBOARDING.md) defines create/edit/test/enable, callback copy, initial/lifecycle/periodic discovery and the new selected-team Teams security boundary. New connections default automatic discovery on; a nullable migrated setting retains the legacy Slack global flag. Staging enables the legacy flag. API requests run outside database transactions; durable token leases fence snapshots, renew during long scans and resume expired manual work. Transient failures, including Retry-After cooldowns, remain queued even when periodic discovery is off. A manual refresh cannot bypass an active provider cooldown. Partial snapshots never deactivate previously known channels.

New Teams packages are separate from the historical team/group-chat POC template: they install only in a team and request exactly `ChannelMessage.Read.Group` and `ChannelSettings.Read.Group`. Signed activities must prove the selected team's canonical Graph GUID before the inbox stores payloads. Group chats do not meet that condition. Standard channels alone are discovered; customer/ignored settings on known identities are retained.

## Author support-message mutations

Slack chat.update/chat.delete use the same bot and actual channel/ts. Teams Connector PUT/DELETE use an immutable real activity target, stored bot/conversation/service URL and existing approved context. HTTP 202 send acceptance without an ID remains safe and unavailable for mutation. Text edits preserve attachments; complete deletion of messages with separate file resources is unavailable. Teams inline-only image activities with an actual activity ID can be deleted as one resource. No new scopes or provider channel types. [Capability matrix and official references](OUTBOUND_MESSAGE_MUTATIONS.md#provider-capabilities).


## Teams conversation modes — owner request 2026-11-29

Thread-based remains the existing Teams behavior. Channel-based uses normal Bot Connector POST /v3/conversations with the stable channel ID and initial activity, without replyToId. Preserve the returned conversation ID separately from activityId for mutation targets. Existing RSC, selected-team identity, token and file boundaries stay unchanged. Graph migration posting is not a normal-send fallback. See [the mode and rollout contract](TEAMS_CONVERSATION_MODES.md).

## Shared support account: delivery safeguards (DEC-SENDER-MODE-001)

- Teams access tokens are renewed with the stored refresh token just before a reply. A refused or unreachable renewal fails the delivery with `TEAMS_AUTH_FAILED`; it never falls back to the bot.
- Graph accepts no client message id, so while a Teams shared-account reply is being sent, intake of that channel is retried until the provider id is stored. A reply whose outcome stays unconfirmed can still come back as a customer message.
- Connecting an account while `SUPPORT_ACCOUNT` is the active mode raises the sender mode version, so queued replies are not sent from a different account.
