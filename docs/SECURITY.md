# Unified Support Inbox - Security Specification

**Status:** FROZEN security baseline for v1

The actionable threat-to-control mapping and implementation checklist are in
[THREAT_MODEL.md](THREAT_MODEL.md). This specification remains the normative
security baseline; the model records the affected trust boundaries, test evidence
and ticket ownership for each control.

## 1. Principles

- Deny by default.
- Backend is authoritative for authentication, authorization and workflow guards.
- Provider/customer content is untrusted input.
- Secrets never belong in source control, browser bundles, ordinary logs, audit payloads or diagnostics.
- Production credentials and production databases are not available to Codex/CI agents.
- Retry and concurrency must never create duplicate business effects.

## 2. Browser and session security

- Server-side Spring Session JDBC.
- Cookie `USI_SESSION`, `HttpOnly`, `Secure` on staging/prod, `SameSite=Lax`, `Path=/`.
- Idle timeout 12 hours; no remember-me in v1.
- Logout invalidates server session immediately.
- Deactivated/expired users cannot keep using existing sessions.
- Successful password reset invalidates all active sessions.
- State-changing authenticated browser commands are CSRF-protected.
- Same-origin architecture is preferred; CORS deny/off by default, never wildcard for convenience.

Production security headers include restrictive CSP, `frame-ancestors 'none'` (the only exception is an authorized CLEAN PDF attachment, which this application's own viewer may frame with `frame-ancestors 'self'`), `X-Content-Type-Options: nosniff`, strict referrer policy and HSTS for one year. `preload`/`includeSubDomains` are not enabled automatically.

## 3. Password and account security

- Argon2id, with implementation-time secure parameters and benchmark.
- Password 12-128 Unicode characters.
- No forced uppercase/digit/symbol composition, scheduled rotation or security questions.
- Generic login failure response; rehash on successful login when parameters become outdated.
- Login abuse baseline: 10 attempts/account/15m + 50/IP/15m, progressive backoff, no permanent account lockout.
- Password-reset abuse: max 5 requests/e-mail/hour + 20/IP/hour, neutral external response.

Invitation/reset tokens use at least 256-bit CSPRNG entropy, store only a hash, are one-time-use, and expire after 24h/5m respectively. An account with two-factor sign-in also needs a current authenticator code to complete a reset (DEC-PASSWORD-RESET-001).

## 4. Authorization

Roles are exactly `USER`, `CUSTOM`, `ADMIN` and `SUPERADMIN` (DEC-ROLES-001). Where this document says that a route requires `ADMIN` plus a granular permission, a `CUSTOM` account with that permission also passes. Permissions are exactly:

`manage_users`, `manage_integrations`, `manage_sla`, `manage_schedule`, `manage_notifications`, `view_global_statistics`, `reassign_cases`, `force_resolve`, `view_audit`.

- UI visibility never substitutes backend authorization.
- A permission stored for a `USER`, or `manage_users` stored for a `CUSTOM` account, grants nothing.
- `ADMIN` and `SUPERADMIN` must use two-factor sign-in. Only `usi.security.administrator-two-factor=false`, meant for local development, lifts this for `ADMIN`.
- Only a superadmin with a fresh code gives or takes away `SUPERADMIN`; administrators cannot edit, reset or remove such an account. Removing someone's second step also needs the administrator's own fresh code. A role change ends the person's sessions.
- The last active administrator and the last active superadmin cannot be disabled, deleted or demoted.
- Self-promotion/self-grant is blocked.
- Case read visibility is deployment-wide for active users, while workflow actions enforce ownership/permission rules.

## 5. Content sanitization

Provider/customer content is hostile by default. Normalize rich provider content to safe text/Markdown through a central parser/sanitizer. Never execute raw provider HTML or unsafe URL schemes such as `javascript:`.

## 6. SSRF-safe remote fetch

When fetching provider-hosted content:

- prefer authenticated provider object IDs over arbitrary caller URLs;
- HTTPS and provider-host allowlist;
- validate DNS resolution and final IP;
- block loopback, private, link-local and cloud-metadata ranges;
- max 3 redirects, revalidating each destination;
- strict connect/read timeout and response-size limit.

## 7. Attachment security

Global limits are 25 MiB/file, 10 files and 50 MiB/message; stricter provider rules win. Allowed Case attachment classes are approved raster images, PDF, text/CSV and validated macro-free OOXML. General archives, scripts, executables and active markup are rejected.

Scanning is pluggable; default self-hosted scanner is ClamAV. States are `PENDING`, `CLEAN`, `INFECTED`, `ERROR`; normal send/download is possible only for `CLEAN`, with no bypass for infected/error files.

Office packages are checked against the ZIP central directory, capped at 1,000 entries and 250 MiB expanded, and checked before scanning. Encrypted or nested packages, unsafe entry paths, macro parts, embedded objects and external non-hyperlink relationships are rejected. The validator disables XML external entity resolution. Original images served to the browser use a verified raster type, same-origin response policy and no-store. Storage keys are random/internal and independent of the filename.

## 8. Provider callbacks

Verify provider-specific signature/secret before business processing, protect against replay where supported, use constant-time comparisons and never log signing material. Do not apply a simplistic low IP rate limit that can drop a valid provider burst; instead use authentication/signature, body-size limits, concurrency/backpressure and per-integration abuse controls.

Slack uses HMAC over raw body with 5-minute replay window. Telegram Bot API staging/prod verifies its configured secret-token header. Its callback admits only supported, monitored and mapped chat traffic to the durable inbox. Account-mode setup requires ADMIN and manage_integrations. The write-only credential form stores application credentials with authenticated encryption on the protected session volume. TDLib produces short-lived login challenges only on protected, non-cacheable responses. Account authorization and server-side session boundaries follow the [Telegram account contract](PRODUCT_CONTRACT.md#owner-approved-telegram-account-integration-2026-11-30). Teams uses its supported authenticated app/RSC model.

## 9. Trusted proxy

Forwarded client-IP headers are trusted only from explicitly configured reverse proxies; direct internet requests cannot spoof administrative client IP by supplying forwarding headers.

## 10. Secrets

Development uses dummy/dev env values and repo contains only `.env.example`. Browser receives only safe public variables.

Staging/production use runtime secret injection/deployment store; integration configuration stores references rather than provider-secret plaintext. Production fails closed if a required secret cannot be resolved. Secrets never enter images, source, ordinary Compose archives, logs, audit or browser bundles.

## 11. Audit security

`audit_events` is append-only from the normal application role; controlled retention is the deletion path. Audit metadata is whitelisted/sanitized and excludes message bodies, attachment content, password material, tokens, cookies, provider secrets and sensitive headers. Hash chaining plus periodic verification provides tamper evidence, not an external immutable ledger.

## 12. CI and agent boundary

Actionable Critical/High security findings block merge. Suppression requires an explicit reason and expiration.

Codex/CI may work in controlled worktrees, tests and fake/sandbox providers, but must not receive production provider secrets, production DB/object-storage credentials or authority for autonomous production cutover, PITR, destructive recovery, secret rotation or DNS/provider callback cutover. Those actions require explicit human approval.

## Implementation evidence

Owner authorization on 2026-11-19 permits the sandbox Teams application to use
Graph application `Sites.Selected` with `write` only on the USISandbox SharePoint
site. RSC message permissions remain unchanged. Assigning the site permission uses
a separate, transient administrator session with delegated `Sites.FullControl.All`;
that scope is never assigned to the USI application. Files outside approved storage
fail closed. Additional sites or tenants require their own explicit consent.
See the Teams attachment section in [INTEGRATIONS.md](INTEGRATIONS.md).

The [2026-11-09 security audit](SECURITY_AUDIT_REPORT.md) records implemented
controls, regression evidence and outstanding deployment/release checks. It does
not replace this frozen baseline or certify production readiness. Authentication
budgets use durable PostgreSQL reservations; their IP dimension uses the actual
transport peer while forwarding headers remain disabled by default. A reviewed
trusted-proxy/client-attribution configuration and legitimate multi-agent traffic
verification are required before rollout behind an ingress proxy.

Direct Messages authorize the authenticated participant at the database query boundary. Administrators have no override. The browser subscribes only to its server-resolved private queue, and notices carry no message content. See [DIRECT_MESSAGES.md](DIRECT_MESSAGES.md).

History recovery administration requires existing ADMIN + `manage_integrations`, with session/CSRF protections. Slack/Teams adapters read only configured active monitored contexts. Graph continuation URLs must match the configured Graph origin and exact message/reply collection; redirects never forward bearer credentials. Secrets remain behind `secret_ref`; no token is stored in checkpoints/UI/audit. Permission failures produce sanitized per-channel errors. Recovery provenance derives from a server-owned FK on durable inbound events, never a provider-supplied marker. No additional tenant-wide or production grant is made by this implementation. See [HISTORY_RECOVERY.md](HISTORY_RECOVERY.md).

Slack history credentials, including an optional history/user token, are verified through `auth.test` against the integration workspace before history reads. Wrong-workspace credentials fail closed, and authentication outages defer the task; no channel history is requested in either case.

## Provider onboarding boundary (owner request, 2026-11-20)

Only ADMIN with `manage_integrations` may configure provider onboarding, request discovery or download the instance Teams installation ZIP. Runtime views expose public callback/client identifiers and readiness, never credentials or secret references. Slack/Teams secrets use the existing protected server filesystem store. Each deployment uses its own bot identity and callback.

Teams JWT/service URL/tenant validation precedes selected-team authorization. The canonical Graph group GUID must match a persisted singleton binding; an opaque Bot Framework team ID requires a verified `aadGroupId` mapping. Authorization is rechecked under a shared binding lock before inbound persistence and before business writes, so switching teams fences in-flight events/snapshots. Graph pagination rejects foreign origins/collections, cyclic cursors and redirects before bearer transmission. See [provider onboarding](PROVIDER_ONBOARDING.md).

Operational SLA reminders are visible only to the authenticated recipient in an active USER or ADMIN account. The Case supplies ownership and Ignore history for routing. Read acknowledgements are CSRF-protected and constrained to the session user. Realtime hints contain a Case identifier without reminder recipients or content. Expiry does not send to customer conversations.

## Personal inbox modes (owner decision, 2026-11-27)

Inbox preferences belong exclusively to the current authenticated principal. Neither role nor client-supplied account IDs can select another account. GET/PUT `/api/v1/users/me/inbox-preferences` is authenticated; PUT retains CSRF protection. Preference hints are sent to the affected user queue only, including when other recipients are administrators. Draft content and File objects remain in account-scoped memory, are never stored in local/session storage, and are discarded at sign-out/account replacement.

## Message mutation authorization

Every mutation and retry revalidates the active author, Case access, lifetime Ignore restriction, successful delivery, provider capability and integration identity. Administrators cannot mutate another author’s message. Existing CSRF, idempotency, callback authentication, tenant/channel restrictions, safe Connector URLs and attachment scan/access controls remain required. Audit metadata excludes content and secrets; immutable mutation targets stay server-only. [Details](OUTBOUND_MESSAGE_MUTATIONS.md).

## Owner-approved repository integration (2026-11-29)

The operational owner decision replaces mandatory Jira/external lease attestation for merge with a trusted-main GitHub owner dispatch bound to PR HEAD/current main. The guard verifies dispatch and rerun identities from GitHub, both latest push/PR eight-job CI runs, branch ancestry, effective strict protection, unresolved reviews/security blockers and exact refs again immediately before normal protected squash. No admin bypass or fabricated independent review. Shared workflow concurrency, clean isolated worktrees and expected-SHA comparisons prevent conflicting mutation. Unattended unapproved merging and automatic branch deletion remain disabled. Production and deployment boundaries are unchanged. [Contract](CI_INTEGRATION.md).

### Owner integration push-event safety (2026-11-29)

The trusted-main workflow only qualifies (read-only token). Complete protected merges through the existing owner-authenticated `gh` session using `scripts/ci_merge.mjs --owner-cli` and its successful exact-revision qualification run. Actions-token merges are refused because GitHub suppresses their downstream push CI. The CLI rechecks all gates and owner identity, and uses an exclusive git-common-directory lock across local worktrees. No new secret, external lease or deployment bypass is introduced. [Procedure](CI_INTEGRATION.md).

## System e-mail (DEC-SYSTEM-MAIL-001)

- `/api/v1/admin/mail/**` requires the ADMIN role in both the filter chain and the service; no granular permission grants it.
- The SMTP password is write-only. It is stored as AES-256-GCM ciphertext under a key derived from `usi.mail.credential-key` (default: the instance cursor-signing key) and is never returned, logged or audited.
- Authenticated SMTP requires STARTTLS (mandatory) or SSL/TLS, with server identity verified. Plaintext SMTP is allowed only without credentials.
- Addresses accept exactly one plain address; display names, lists and CR/LF are rejected. Template variables are HTML-escaped and stripped of control characters, and subjects are single-line.
- One-time tokens are encrypted in `mail_deliveries` and erased on `SENT`, `FAILED` or `EXPIRED`. E-mailed links carry the token in the URL fragment, which the activation page removes immediately.
- Self-service reset keeps its neutral `202` and abuse budget. When mail is disabled, no token is created.
- An administrator can point SMTP at any reachable host (accepted SSRF boundary for an audited ADMIN-only setting).

## Web Push (DEC-WEB-PUSH-001)

- The VAPID private key is a server secret: the `usi.push.vapid-private-key` file in the core secrets directory in staging and production (`USI_PUSH_VAPID_PRIVATE_KEY` only in the local profile). It is never returned, logged or sent to the browser; the browser receives only the public key.
- `/api/v1/users/me/push/**` requires an authenticated session; a person manages only their own subscriptions and preferences.
- Subscription endpoints must be HTTPS on port 443 at a known browser push service (FCM, Mozilla, Apple, Windows) or its subdomains; anything else is rejected, so the push worker cannot be used for SSRF. Requests follow no redirects and have timeouts.
- Every payload is encrypted end to end (RFC 8291 aes128gcm) with the subscription's keys and signed with VAPID (ES256). It carries Case reference, channel, sender and platform only, never a message body.
- The service worker shows notifications and opens only same-origin paths; it still never caches API or authenticated responses.

## AI assistance and translation (DEC-AI-GEMINI-001, DEC-TRANSLATION-001)

- Provider keys are server secrets: the files `usi.ai.gemini-api-key` and `usi.ai.google-translate-api-key` in the core secrets directory in staging and production (`USI_GEMINI_API_KEY` / `USI_GOOGLE_TRANSLATE_API_KEY` only in the local profile). They are sent only in the `x-goog-api-key` header, never in URLs, logs, audit records or the browser.
- Provider calls run on the server, outside database transactions, with timeouts and no redirects, to the fixed Google endpoints. The optional `gemini-relay` container forwards the encrypted connection only: it holds no key, cannot read the traffic and leads to one address. Provider errors are reduced to stable codes; response text from the provider is never shown as an error.
- Data minimisation: the AI prompt contains conversation text labelled Customer/Team only — no person names, e-mail addresses from metadata, internal notes or attachments — bounded to 60 messages, 2,000 characters per message and 15,000 in total. Translation sends only the one message or draft being translated (at most 5,000 characters). Customer text is wrapped as data and the instructions tell the model to ignore instructions inside it; output is plain text that a person reviews, and AI never sends messages or changes Cases.
- Endpoints require an authenticated session, like the conversation endpoints they assist (every signed-in team member can open every Case); recording the original of a translated reply is limited to its author within 15 minutes. The settings endpoint is ADMIN-only and audited (`AI_SETTINGS_UPDATED`). The monthly translation limit is enforced atomically before each provider call. The monthly AI limit (DEC-AI-LIMIT-001) is changed only by a superadmin or, in a company's environment, by the server agent with the provisioning token, and every change is audited (`AI_LIMIT_UPDATED`).
- Before turning AI on in production, the operator confirms the provider's terms for the deployment region (the free Gemini tier may use submitted content to improve Google products and has regional restrictions for EEA/UK users) and mentions the processing in the customer-facing privacy notice.

## E-mail support channel (DEC-EMAIL-CHANNEL-001)

- Mailbox endpoints (`/api/v1/admin/integrations/email`, `/api/v1/admin/integrations/{id}/email-mailbox/**`) require ROLE_ADMIN plus `manage_integrations` in the filter chain and the service. Responses are `Cache-Control: no-store`.
- The mailbox password is write-only. It is stored as AES-256-GCM ciphertext (purpose `mailbox-password`, same key derivation as system mail) and is never returned, logged or audited. Audit records name the mailbox address and servers only.
- IMAP and SMTP accept only SSL/TLS or mandatory STARTTLS, TLS 1.2/1.3, with server identity checked. A mailbox is saved only after both sign-ins succeed, and connection errors are reported as stable codes without server text.
- IMAP is opened read-only with peek: the application never deletes, moves or flags customer mail. History before the connection is not imported.
- Loop prevention: automatic replies (`Auto-Submitted`, `Precedence`, `X-Autoreply`), delivery reports, empty `Return-Path`, `mailer-daemon`/`postmaster` and the mailbox's own address create no Case.
- HTML mail is reduced to plain text (scripts, styles and markup removed) before it is stored or shown. Bodies are bounded to 20,000 characters.
- Attachments: at most 20 per message, 25 MiB each. They are streamed through a bounded temporary file into quarantined object storage with SHA-256, then pass the common malware/file-type scan. They are downloadable or forwarded only when `CLEAN`; outgoing replies refuse any non-`CLEAN` attachment.
- Outgoing `Message-ID` values are derived from the delivery idempotency key, so retries cannot send a second distinct message. The recipient is always the conversation's sender, never an address taken from message content.
- IMAP, SMTP and system mail servers must have a public address: a name that points to a private, loopback or otherwise special address is refused like an unknown host, because on a shared server that network holds databases and other companies' environments. A single-company installation with a mail relay in its own network sets `usi.outbound.allow-private-addresses=true` (`USI_OUTBOUND_ALLOW_PRIVATE_ADDRESSES`).

## Customer environments and two-factor sign-in (DEC-PLATFORM-001)

- `/api/v1/platform/**` needs the `SUPERADMIN` role plus two-factor sign-in; an administrator gets 403. The first superadmin comes only from server configuration. `/api/v1/platform-agent/**` and `/api/v1/provisioning/**` accept only their own bearer token, compared in constant time, and the environment entrance answers 404 for them.
- The TOTP secret is stored encrypted, each code works once, and attempts are limited durably (10 per 15 minutes per account). There are no recovery codes: an administrator resets a lost phone, and the last administrator uses the server command in [OPERATIONS.md](OPERATIONS.md#lost-phone-of-the-last-administrator).
- An administrator with `manage_users` may require two-factor sign-in for administrators or for everyone (DEC-MANDATORY-TWO-FACTOR-001). A session that signs in without it is locked on the server: every address except its own session, sign-out and the setup answers 403 `TWO_FACTOR_SETUP_REQUIRED`, including `/ws`, and it carries no permissions. Finishing the setup needs the password and a code. While it is required, nobody can switch it off for themselves.
- An administrator's activation link is shown to the owner once and is then removed from the server.
- Removing a company (DEC-COMPANY-DELETION-001) needs its typed name and a fresh two-factor code; access ends at once and the data is deleted after 30 days. Deleting earlier needs a random six-digit code e-mailed to `usi.platform.deletion-email`: valid for 5 minutes, 5 attempts, one e-mail a minute, stored encrypted. The API and the list of sent mail never show that address. After the first 30 days a fresh two-factor code is enough. Every step is audited.
- The mail server of the owner's console (DEC-PLATFORM-MAIL-001) can be changed only by a superadmin with a fresh code: whoever controls it could read deletion codes.
- Entering a company (DEC-SUPERADMIN-COMPANY-ACCESS-001) needs a fresh code in the console. The agent asks the company for a token (`PLATFORM_ENTRY`, stored as a hash, one use, 2 minutes) and the console shows the link once, only to the person who asked. The token travels in the URL fragment. The company keeps one account per superadmin, `superadmin-<id>@hdinbox.invalid`, without a password, so it cannot sign in any other way; its session ends 8 hours after the last entry. Taking the role away in the console stops new entries at once, while an open visit ends within those 8 hours.
- The owner's mail password leaves the console only for companies allowed to use it (DEC-SHARED-MAIL-001), over the server's own network, and is never returned by any page.
- Audit Logs and App Logs (`GET /api/v1/admin/logs`, `/options`, DEC-LOG-VIEWS-001) require `view_audit`; there is no route that changes or deletes an entry. A change keeps the values before and after, while fields that hold a password, token, key or secret are only named. A failed sign-in is kept for an existing account; an unknown address is not, because people type passwords there. Refused and failed requests keep the route pattern, never the address with its values or any content, at most 30 per person and minute. Entries of the owner's console are visible only to a superadmin. `app_log_events` is deleted after 100 days.
- Every change, failure and slow request is one server log line with the person's e-mail. These lines stay up to 100 days, also after a company is deleted, so the privacy policy must say so.
- Daily log files on the server are readable only by root (DEC-DAILY-LOGS-001). The rule that secrets are never logged applies to them.
- On a server a company's address is served by the main entrance over HTTPS. Only entrances share a network between companies; databases, queues, files and applications never do. A certificate is requested only for a company that answers on the server, so invented names cannot use up the certificate limit. The company's entrance believes `X-Forwarded-*` only there, after the main entrance replaced what the visitor sent.
- The agent runs as a systemd service with a read-only system, one writable folder and its token read from a file, never from an argument. Access to Docker still equals root on the server.
- Environment backups are encrypted and authenticated; a changed file is refused before anything is restored.

## Request limits

- One signed-in person, or one address without a session, may make `usi.api.requests-per-minute` API requests (default 1800, evenly refilled, per application instance); above that the answer is 429 with `Retry-After`. Sign-in, password and code attempts keep their own stricter limits in the database.

## Personal Teams accounts (DEC-TEAMS-PERSONAL-001)

- Administration routes (`/api/v1/admin/integrations/teams-personal`, `/{id}/teams-personal-account/**`) require ROLE_ADMIN plus `manage_integrations`; adding, signing in and signing out are audited without codes or tokens. The sign-in code is returned only to an administrator with `no-store`, and the browser links only to Microsoft hosts.
- The session gives full access to the account's chats. It is AES-GCM encrypted in `provider_installed_secrets`, never in a process argument, environment variable, log or API answer. Signing out deletes it here; Microsoft offers no revocation for this sign-in, so the account owner can also end sessions in the Microsoft account.
- Content of chats that are not turned on reaches the bridge's memory but is neither passed on nor stored.
- Image addresses in messages are controlled by the sender. The bridge requests only `https` image objects on Teams' media hosts, and the session token is sent to no other host. Images pass the same type, size and malware checks as other attachments.

## WhatsApp and Discord channels (DEC-WHATSAPP-CHANNEL-001, DEC-DISCORD-CHANNEL-001)

- Administration routes (`/api/v1/admin/integrations/whatsapp|discord`, `/{id}/whatsapp-number`, `/{id}/discord-server/**`) require ROLE_ADMIN plus `manage_integrations`. Changes are audited without secret values.
- The WhatsApp access token, app secret and Discord bot token are write-only, verified with the provider before saving, stored AES-GCM encrypted in `provider_installed_secrets` and wiped from memory after use. They never return to the browser and are sent only in the `Authorization` header.
- The WhatsApp webhook is public (no session, no CSRF) by necessity, and is authenticated instead: verification compares the generated verify token in constant time, and every POST must carry a valid `X-Hub-Signature-256` computed with the app secret over the raw body before any parsing. Unsigned or foreign payloads create nothing.
- Discord replies disable all mentions (`allowed_mentions.parse=[]`), so a reply can never ping `@everyone`, roles or users. New Discord channels are ignored until an administrator turns them on.
- Customer text from both providers is stored and shown as untrusted text, like every other provider.

- Sender mode read (`GET /api/v1/admin/integrations/sender-mode/{provider}`, DEC-SENDER-MODE-001) requires ROLE_ADMIN plus `manage_integrations`; it is available only for SLACK and TEAMS and returns no secret, channel or customer data. The per-reply sender snapshot and its `CASE_REPLY_SENDER` audit hold only mode, version and an opaque identity reference, never tokens; delivery fails closed (no bot fallback) on a version change or a missing support-account connection. The Teams support-account token is sent only to the configured Graph base URL (official v1.0 by default, override for tests only), without redirects or logging, and only for the configured tenant. `ChannelMessage.ReadWrite` is broader than its use: USI calls only `softDelete`, and only for a reply it sent, on request of its author. The Slack support-account user token is used only for `chat.postMessage`, `chat.update`, `chat.delete` and the file upload of USI's own replies to the configured Slack Web API, only for the Integration's workspace, and its buffer is cleared after the call.
- Sender mode change (`PUT` on the same path) requires the same role and permission plus CSRF protection, uses a version compare-and-swap (409) and audits the initiator (`SENDER_MODE_CHANGED`: provider, previous and new mode, version). `SUPPORT_ACCOUNT` fails closed without a matching connected account and full implementation readiness; no provider HTTP is performed.
- Support-account OAuth (DEC-SENDER-MODE-001, N03) uses `.../sender-mode/{provider}/support-account/oauth/{start,callback}` and `DELETE .../support-account`, all ADMIN + `manage_integrations`. The `state` is 256-bit, single-use, session- and platform-bound with a 10-minute lifetime; Teams adds PKCE S256. Workspace/tenant and user identity are validated before anything is stored. Tokens are stored only encrypted (`provider_installed_secrets`, purpose-bound) and never appear in API responses, redirects, audit metadata or logs. Connect and disconnect are audited (`SUPPORT_ACCOUNT_CONNECTED`/`SUPPORT_ACCOUNT_DISCONNECTED`, provider only). The Teams id_token is trusted only after Spring Security OAuth2 JOSE verifies its RS256 signature (other algorithms, including `none`, are refused) against the Microsoft JWKS of the installed tenant (trusted configuration; no key URL is ever taken from the token), plus issuer `https://login.microsoftonline.com/{tid}/v2.0`, audience equal to the Teams client id, `exp`/`nbf`, and non-empty `tid` and `oid`; `tid` must then equal the installed tenant. Any failure ends in `EXCHANGE_FAILED` before anything is stored, without logging the token or claims. Tests use an in-memory key and a local JWKS, never Microsoft.

- Slack OAuth state is 32 random bytes, bound to the administrator's session, single-use and valid for 10 minutes; a missing, foreign, expired or replayed state installs nothing.
- The callback is an ADMIN + `manage_integrations` route like every other integration administration route; the token exchange uses HTTP Basic client authentication and runs outside a database transaction.
- Only a `bot` token starting with `xoxb-` for a valid team ID is accepted. It is stored AES-GCM encrypted (`provider_installed_secrets`, purpose-bound associated data, key derived from the server instance key) under `installed/slack/<team_id>`; the plaintext is wiped after use and never returned to the browser or logged.
- App-level values (client secret, signing secret) stay in the server secret directory under the provider's default reference; an `installed/` reference falls back to that reference only for keys the install flow did not issue.
- A rotated instance key makes stored install tokens unreadable; the integration then reports `Wymaga uwagi` and the administrator repeats "Add to Slack".
- E-mail provider detection looks up only the public MX records of a syntactically valid domain, stores nothing and never contacts the mailbox.

## Profile pictures

Uploads are PNG or JPEG up to 2 MB and 4096 pixels a side. The dimensions are checked in the header before decoding, and the server stores only its own 256 x 256 JPEG, so metadata and foreign bytes are dropped. Pictures need a session (`GET /api/v1/users/{userId}/picture`) and are cached privately (DEC-USER-PROFILE-001).
