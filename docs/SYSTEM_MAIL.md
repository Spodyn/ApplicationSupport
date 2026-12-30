# System e-mail

**Decision:** DEC-SYSTEM-MAIL-001, owner approved on 2026-12-03 in the e-mail and voice design review. The owner's choices were:

- universal SMTP;
- self-service password reset by e-mail;
- configuration restricted to the ADMIN role.

**Scope:** this is outgoing system mail only. An e-mail *support channel*, where inbound mail becomes Cases, is a separate later phase and is not part of this change.

## What it sends

| E-mail | Trigger | Recipient | Contains |
|---|---|---|---|
| Password reset | `POST /api/v1/auth/password-reset/request`, or an administrator issues a reset | Account owner | One-time link, valid 5 minutes |
| Invitation | Administrator issues an invitation | Invited account | One-time link, valid 24 hours |
| SLA and operational alert | A notification intent (`sla_breached`, `sla_warning`, `unclaimed_too_long`, `in_progress_too_long`, `integration_disconnected`) matches an enabled e-mail rule | Case owner, all active administrators and/or fixed addresses | Event, Case reference, customer name, severity and a deep link |
| Company deletion code | A superadmin deletes a removed company before 30 days have passed | The fixed address `usi.platform.deletion-email`, never shown | Six digits, valid 5 minutes |
| Test | Administrator clicks *Send test* | The administrator, or an address they enter | Fixed confirmation text |

Notification e-mail follows contract section 14 and carries metadata only. It never includes a customer message body or an attachment. For a Case it names the reference, customer, person who claimed it and, while the first reply is missing, its deadline.

All messages are in English and share one layout (`MailTemplates`): the colours of the dark application theme, the product mark, an animated line that ends at the recipient's initials, a list of facts and one button. The mark (`mail/logo.png`) and the line (`mail/route.gif`) are inline parts of the message, so nothing is loaded from the network. A mail program that does not play GIF files shows the first frame.

## Configuration (Settings → Connections → E-mail)

ADMIN and SUPERADMIN only. Both `/api/v1/admin/mail/**` and the service layer reject every other role. No granular permission grants access, because the settings hold an SMTP credential.

- **Presets** fill in the host, port and security for Gmail/Google Workspace, Microsoft 365 and Amazon SES. *Other SMTP server* accepts any server.
- **Security:**
  - STARTTLS (required, not opportunistic) or SSL/TLS, with server identity checked and TLS 1.2 or 1.3 only.
  - *No encryption* is accepted only without a username, for example an internal relay. The SMTP password is never sent unencrypted.
- **Password:**
  - Write-only. The API returns only `passwordConfigured`.
  - Stored as AES-256-GCM ciphertext. The key is derived by HMAC-SHA256 from `usi.mail.credential-key`, which defaults to the instance `usi.pagination.cursor-signing-key`, using a mail-specific context.
  - Rotating that key makes the stored password unreadable. The administrator then enters it again, and the test reports `SMTP_PASSWORD_UNREADABLE`.
- **Addresses** must be a single plain address. Display names, lists, whitespace and CR/LF header injection are rejected.
- **Concurrency:** every save carries the settings `version`. A stale version returns `409`.
- **Audit:** every save is recorded as `MAIL_SETTINGS_UPDATED` with the host, port, security, enabled flag and whether the password changed. Rule changes are recorded as `MAIL_NOTIFICATION_RULES_UPDATED`. Secret values are never written to the audit log.
- **Disabled mail** sends nothing. Self-service reset then creates no token, and the response stays neutral.

## Mail of the owner's console

DEC-PLATFORM-MAIL-001. *Settings → Superadmin → Superadmin mail* holds a second set of the same settings (`mail_settings` row 2,
`/api/v1/platform/mail/**`). It sends messages about managing companies, today the company deletion code, and the mail of companies without their own server.

- It needs the `SUPERADMIN` role with two-factor sign-in, and saving needs a fresh code in `X-Two-Factor-Code`.
- Its deliveries have the category `PLATFORM`. They never leave through a company's server.
- Company administrators see neither its settings nor its deliveries. Changes are audited as `PLATFORM_MAIL_SETTINGS_UPDATED`.

**Shared with companies (DEC-SHARED-MAIL-001).** A company that has not switched on its own server sends through this one.

- The server agent reports which version each company has. The console answers with the settings and password only when the version
  differs, and the agent passes them to `POST /api/v1/provisioning/mail` of that company, normally within 30 seconds. The company stores
  the password encrypted with its own key (its `mail_settings` row 2 with `provided_version`). The agent never logs it.
- A superadmin turns it off per company in the menu on *Environments*; the company then forgets the server.
- At most 50 notifications in 24 hours per company; the rest wait. Invitations and password resets are not limited.
- The company's administrator sees "Mail provided by HDInbox", can send a test and can set up an own server, which then takes over.
- In the owner's installation nothing falls back: without its own system mail it sends no company mail.

## Delivery

- Account and notification e-mail are queued in `mail_deliveries` in the producer's transaction.
- One-time links and metadata are AES-GCM encrypted at rest. Each queued payload is erased as soon as the delivery reaches `SENT`, `FAILED` or `EXPIRED`.
- **Superseded links:** a newer reset or invitation marks the user's older pending e-mail `EXPIRED`, so a link that no longer works is never delivered.
- **Notification deduplication:** the key is `intentKey + recipient`. A person receives one e-mail per event, however many rules match.
- **Worker:**
  - Claims due rows with `FOR UPDATE SKIP LOCKED` in one autocommitted statement and sends over SMTP with no open database transaction.
  - Records each outcome conditionally.
  - A crashed worker's 2-minute lease expires, and another instance retries the row.
- **Retries:**
  - Exponential backoff of 30 s × 2ⁿ, capped at 30 minutes, for up to 8 attempts.
  - Notification e-mail expires after 24 hours. Account e-mail expires with its token.
  - Permanent failures such as authentication or a rejected recipient fail immediately.
- **Errors** are stored as stable codes only, for example `SMTP_AUTH_FAILED`, `SMTP_TIMEOUT` or `RECIPIENT_REJECTED`. Provider error text is never stored or shown.
- **Loop prevention:** every message sets `Auto-Submitted: auto-generated` and `X-Auto-Response-Suppress: All`.

## Links

- Links use `usi.public-base-url`.
- One-time tokens travel in the URL fragment (`/activate#reset=…` or `/activate#invitation=…`). Browsers never send a fragment to a server or put it in a `Referer` header.
- The activation page reads the fragment once and removes it from the address bar and history.

## Operations

- `usi.mail.worker.enabled` defaults to `true`. `usi.mail.worker.poll-interval` defaults to 5 seconds.
- **Deliverability:** configure SPF, DKIM and DMARC for the sender domain. Gmail requires an app password (2-Step Verification) or the Workspace SMTP relay. Microsoft 365 requires SMTP AUTH on the mailbox. SES requires a verified domain and SMTP credentials.
- **SSRF boundary:** an administrator can point SMTP at any host the server can reach. This is accepted because the role is ADMIN-only and all host, port and security changes are audited.

## Testing

- Ordinary CI uses a disposable Mailpit container (`axllent/mailpit`, pinned by digest) and never contacts a real provider.
- Covered by `SystemMailIntegrationTests`, `MailSafetyTests` and the browser tests mapped to the `MAIL` feature in [REGRESSION_MATRIX.md](REGRESSION_MATRIX.md).
- Delivery through a real Gmail, Microsoft 365 or SES account is owner acceptance and needs the owner's account and domain. It is **NOT RUN** in CI.
