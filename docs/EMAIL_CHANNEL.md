# E-mail support channel

**Decision:** DEC-EMAIL-CHANNEL-001, owner approved on 2026-12-03. The owner's choices were:

- a reply to an e-mail joins the same Case, and a new e-mail opens a new Case;
- attachments are supported, but must be handled safely;
- the customer is assigned by **sender address**: each sender is a channel that can be mapped to a customer;
- sign-in uses an IMAP/SMTP **password now**; Microsoft 365 and Google OAuth sign-in come in a later phase.

E-mail becomes a fourth support provider (`EMAIL`) next to Slack, Microsoft Teams and Telegram. The workflow, the six Case statuses, roles, permissions and SLA definitions are unchanged. Outgoing system mail (password reset, invitations, alerts) remains a separate feature; see [SYSTEM_MAIL.md](SYSTEM_MAIL.md).

## Connecting a mailbox (Settings → Integrations → Add e-mail)

ADMIN role with `manage_integrations` only. The endpoints are under `/api/v1/admin/integrations/**`:

| Endpoint | Purpose |
|---|---|
| `POST /api/v1/admin/integrations/email` | Connect a mailbox (creates the `EMAIL` integration) |
| `GET /api/v1/admin/integrations/{id}/email-mailbox` | Read the settings; the password is never returned |
| `PUT /api/v1/admin/integrations/{id}/email-mailbox` | Change the settings (optimistic `version`) |
| `POST /api/v1/admin/integrations/{id}/email-mailbox/test` | Check IMAP and SMTP sign-in |

- **Presets:** Gmail / Google Workspace and Zoho Mail fill in the servers. *Other IMAP/SMTP server* accepts any server. Microsoft 365 is not offered, because it no longer accepts basic authentication; it arrives with OAuth.
- **Transport:** SSL/TLS or mandatory STARTTLS for both IMAP and SMTP, TLS 1.2 or 1.3, with server identity verified. Unencrypted connections are rejected.
- **Verification:** the mailbox is saved only after IMAP and SMTP sign-in succeed. The server step that failed is reported as a stable code (for example `IMAP_AUTH_FAILED`), never as the server's text.
- **Password:** write-only. It is stored as AES-256-GCM ciphertext (purpose `mailbox-password`, key from `usi.mail.credential-key`, which defaults to the instance cursor-signing key). It is never returned, logged or audited. An empty password on update keeps the stored one. For Gmail, use an app password.
- **Default customer:** required. Senders who write for the first time are assigned to it, so no mail is lost. On the Channels tab, the administrator can move a sender to the right customer or ignore it.
- Changing the server, account, address or folder restarts reading from that moment on; old mail is never imported.

## How mail becomes Cases

1. **Polling.** A scheduler (`usi.email.poller.*`) claims one due mailbox at a time (`FOR UPDATE SKIP LOCKED`, 3-minute lease). It opens the folder **read-only** and fetches with peek, so messages are not marked as read. It reads at most 25 new messages per batch by UID; when more are waiting, it polls again immediately.
   - The first poll reads only mail received since the mailbox was connected. After the server reports a new `UIDVALIDITY`, it reads mail from the last hour, because the old UIDs no longer identify messages. Duplicates are prevented by the idempotent message key.
   - The cursor advances only after the batch's inbound events are committed.
   - Failures back off exponentially from the poll interval to at most 30 minutes, and report to integration health.
2. **Intake.** Each new message is stored as an authenticated inbound event (`provider = EMAIL`) together with its sender channel. The provider message key is the `Message-ID`; a message without one gets a key derived from `UIDVALIDITY` and UID. Delivery is idempotent on that key.
3. **Ignored without a Case:**
   - automatic mail: `Auto-Submitted` other than `no`, `Precedence: bulk/junk/auto_reply`, `X-Autoreply`, `multipart/report`, an empty `Return-Path`;
   - bounces from `mailer-daemon` and `postmaster`;
   - the mailbox's own copies.

   This prevents auto-reply loops.
4. **Threading.** The worker looks up `In-Reply-To` first, then `References` from newest to oldest, in the mailbox's thread index. The index records every received message and every reply the application sends.
   - **Reply in a known thread:** joins the thread's channel and conversation, so a colleague who replies with a CC joins the same Case.
   - **No known reference:** a new e-mail. It opens a conversation of its own in the sender's channel, and the subject becomes the first line of the Case message.
   - Grouping then follows the frozen rules: an active Case in the same conversation receives the message. A reply after the Case was resolved opens a new related Case.
5. **Body.** Plain text is preferred. HTML-only mail is reduced to text: scripts, styles and markup are removed, and entities are decoded. In a reply, the quoted history below the new text is dropped. The body is limited to 20,000 characters.

## Agent replies

- A reply goes over SMTP from the mailbox to the sender of the conversation, with the subject `Re: <original subject>` (no double prefix).
- `In-Reply-To` and `References` (up to 20 entries) keep it in the customer's thread.
- The `Message-ID` is derived from the delivery idempotency key, and it is recorded in the thread index before sending. A retried delivery is therefore recognized as the same message, and the customer's answer to it is attributed to the same Case.
- Only attachments whose scan result is `CLEAN` are sent; otherwise delivery fails permanently with `ATTACHMENT_NOT_CLEAN`.
- SMTP errors are classified into stable codes (`SMTP_AUTH_FAILED`, `RECIPIENT_REJECTED`, `SMTP_MESSAGE_TOO_LARGE`, `SMTP_TEMPORARY_FAILURE`, …). Temporary failures use the common outbound retry.

## Attachments

- At most 20 attachments per message are recorded. File names are decoded, stripped of control characters and limited to 255 characters.
- A file larger than 25 MiB is recorded without content and with scan error `POLICY_ATTACHMENT_SIZE`.
- Each remaining file gets a durable job (`email_attachment_jobs`, `SKIP LOCKED`, 5-minute lease). The worker fetches the MIME part from IMAP into a bounded temporary file and stores it in the quarantined object storage with its SHA-256. It then runs the common attachment security scan (malware and file type policy).
- The file can be downloaded or forwarded only after a `CLEAN` result. A failed transfer is retried up to 7 times within 24 hours. After that, the attachment keeps a stable error code (for example `EMAIL_FILE_MESSAGE_DELETED` or `EMAIL_FILE_UNAVAILABLE`), never the server text.

## Configuration properties

| Property | Default | Meaning |
|---|---|---|
| `usi.email.poller.enabled` | `true` | Poll connected mailboxes |
| `usi.email.poller.interval` | `60s` | Time between polls of one mailbox |
| `usi.email.inbound-worker.enabled` | `true` | Turn stored e-mail events into Cases and transfer attachments |

Rotating `usi.mail.credential-key` (or the cursor-signing key it defaults to) requires re-entering every mailbox password (error `MAILBOX_PASSWORD_UNREADABLE`).

## Not in this phase

- Microsoft 365 and Google OAuth sign-in.
- Importing mail received before the mailbox was connected.
- Multiple recipients, CC/BCC handling for replies, and HTML replies. Replies are plain text to the conversation's sender.
- Real-mailbox acceptance. CI uses in-process GreenMail only (IMAPS and SMTPS with a test certificate).
