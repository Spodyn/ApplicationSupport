# Telegram account mode

Telegram authorizes the account as a whole. USI discovers supported private conversations, groups, supergroups and forums, stores their configuration metadata and enables business ingestion only for manually monitored chats linked to an active customer. New chats default to Ignored. Secret chats, protected content, broadcast channels and self-deleting messages are excluded. The Bot API callback has its own authentication and transport.

## Staging setup

1. Obtain the application's own API ID and hash through the owner account at [Telegram API development tools](https://my.telegram.org). Keep the values outside chat, source control and CI.
2. In the deployed staging UI, sign in as an administrator with manage_integrations. Open Settings → Integrations → Add Telegram and enter the application credentials in the protected form.
3. Review the access scope and select Connect with QR code. Scan it from Telegram → Settings → Devices → Link Desktop Device. Complete Telegram's two-step verification if prompted. Phone, login code and Telegram's email challenges are supported when the provider requests them.
4. When the account is authorized, run Test and enable the integration. In Settings → Channels, assign a customer and manually enable monitoring only on explicitly approved test conversations. Select chats individually or use the confirmation dialog for an explicit bulk selection.
5. For acceptance, send from an approved test account and verify one Case and the expected unread, SLA and real-time events. Send a reply from USI and confirm it in Telegram. Repeat with a forum topic and a supported attachment. Send from an ignored test chat and verify absence of the payload and business effects. Check reconnect after an application restart and revoke the session through the account dialog when testing is finished.

The sign-in dialog shows where Telegram sent the code when TDLib identifies the delivery method. **Resend code** becomes available when Telegram offers another delivery method and its cooldown has elapsed. **Start sign-in over** clears the current sign-in attempt and returns to the phone and QR choices. A slow code check keeps the TDLib session and shows that Telegram's reply is pending.

The API image builds TDLib from the immutable official source revision `b29c8c09a51ca05c7e74b075be5a275c597a0e32`. Staging mounts the session volume at `/run/usi-telegram`. The process runs as the API workload's unprivileged user. The server derives an AES-GCM vault key with a distinct context from its configured pagination secret. The vault contains a randomly generated, separate TDLib database key. The server's existing secret store can also provision `telegram/account/telegram-api-id`, `telegram/account/telegram-api-hash` and `telegram/account/telegram-session-key` (base64 for 32 random bytes). Keep all three files together and readable only by the API workload. Media downloads use ephemeral container storage prior to the normal quarantine, scan and object-storage flow.

## Local and CI

CI uses a synthetic process with no provider network and the same orchestration and PostgreSQL pipeline. Linux uses `/usr/bin/python3` for the process fixture. On Windows set the Maven property `usi.test.python` to the actual Python executable, obtainable via `python -c "import sys; print(sys.executable)"`. The native bridge requires Linux and can be run in the API container with disposable dependencies, a distinct session volume, and `USI_PROVIDERS_TELEGRAM_ACCOUNT_TEST_DC=true` when exercising Telegram's isolated test data centers. Use separately provisioned credentials and test accounts for provider acceptance.

To exercise Cases on a disposable local stack, configure RabbitMQ and enable both `USI_OUTBOX_RELAY_ENABLED=true` and `USI_TELEGRAM_INBOUND_WORKER_ENABLED=true`. These settings deliver the stored inbound event to the Case worker. The test profile disables the relay by default.

Replies and message edits/deletions also require `USI_MESSAGES_DELIVERY_WORKER_ENABLED=true`. For attachments, provision the configured S3 bucket and set the local object-storage endpoint and credentials and the ClamAV host and port. The upload route requires object storage and the attachment must pass scanning before delivery.

## Delivery and recovery

A native connection reconnects automatically. A process restart restores the encrypted session, binds it to the original Telegram account and reloads chat metadata. There is no full-history download and no resync control in the account mode. A newly authorized session never imports past messages. Approved updates flow through the normal inbox, conversation grouping, SLA, unread and activity services.

USI reports Sent only after Telegram confirms a provider message ID. Text longer than the provider limit is split into individually checkpointed parts. When a crash or network failure leaves a send unconfirmed after dispatch, the delivery reports an uncertain outcome and does not send the part again automatically. The author can edit a confirmed single text message or add or edit the caption of a confirmed single document. Either can be deleted when Telegram allows it. A delivered message split into multiple provider parts is unavailable for editing and deletion. Editing or deleting such a confirmed message in a Telegram client updates the saved USI message. The Channels tab names the first missing prerequisite of each conversation: no customer, monitoring disabled, connection not enabled, or ready to receive. Incoming supported file types include photos, documents, audio, video, voice notes and animations. Files are forwarded outbound as documents to preserve their bytes.

[Telegram user authorization](https://core.telegram.org/api/auth) · [TDLib JSON API](https://core.telegram.org/tdlib/getting-started)

## Replace application credentials

For credentials supplied in Settings, open the Telegram account dialog, disconnect the account and wait for the login screen. Select **Change Telegram application credentials**, save the replacement API ID and hash, then authorize the same Telegram account again. The replacement preserves the TDLib database key, Case history and existing channel settings. Confirm that the revoked server session disappears from Telegram's Devices list.

For host-provisioned credentials, disconnect first, replace the API ID and hash under `telegram/account` through the instance's protected secret management, and restart the API before authorizing again. Keep the existing session key. Coordinate changes to the instance pagination secret with an authorized administrator because the vault key depends on it.
