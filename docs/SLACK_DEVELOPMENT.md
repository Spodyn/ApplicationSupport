# Slack development sandbox setup

This guide is the development-only setup contract for the Unified Support Inbox
Slack integration (`E12-T01` / `E12-T02`). It explains how to create an isolated
Slack app, which permissions and Events API subscriptions are required, how to
expose the local callback through HTTPS, and how the runtime resolves the Slack
signing secret without storing credentials in application configuration.

Do **not** use a production Slack workspace, production credentials, or a shared
production integration while following this guide.

## Frozen callback contract

USI uses Slack's HTTP Events API, not Socket Mode. The Slack Request URL is:

```text
https://<dev-tunnel-host>/api/v1/providers/slack/events
```

For local development the HTTPS tunnel must forward to the **web ingress** on
`http://localhost:3000`. Next.js forwards `/api/*` to the local Spring API, so
Slack follows the same ingress path as the deployed application. Do not tunnel
directly to a browser-only endpoint and do not introduce a second callback path.

The same URL belongs in the ignored local `.env` as
`USI_SLACK_CALLBACK_URL`. The checked-in `.env.example` contains only an inert
`.invalid` placeholder. Runtime configuration rejects retired pre-E12 Slack
callback routes.

## 1. Create an isolated Slack app

1. Open Slack's app management page and choose **Create New App** ->
   **From scratch**.
2. Use an unmistakably development-only name, for example `USI Development -
   <developer>`.
3. Select a dedicated test workspace. Never select a customer or production
   workspace for local development.
4. In **Basic Information**, note the non-secret Client ID if you need it for
   local configuration. `USI_SLACK_CLIENT_ID` may contain this identifier.
5. Do not commit exported app configuration containing credentials or any file
   copied from Slack's credential screens.

A committed Slack manifest is intentionally not part of the USI contract. The
Slack app configuration is small enough to review directly and this avoids
turning an exported credential-bearing artifact into repository state.

Since DEC-ONBOARDING-WIZARD-001 the server renders a credential-free manifest
template (`apps/api/src/main/resources/slack/manifest.template.json`) with this
instance's OAuth redirect and Events URL. It lists exactly the bot scopes and
events in sections 2 and 3; change all three together. Exported app configuration
from Slack's credential screens is still never committed.

## 2. Configure bot token scopes

Under **OAuth & Permissions** -> **Scopes** -> **Bot Token Scopes**, configure
only the scopes required by the current USI Slack feature set:

| Bot scope | Why USI needs it |
| --- | --- |
| `channels:read` | Discover/read metadata for public channels. |
| `channels:history` | Receive/read messages in public channels the app belongs to. |
| `groups:read` | Discover/read metadata for private channels the app belongs to. |
| `groups:history` | Receive/read messages in private channels the app belongs to. |
| `chat:write` | Send support replies as the Slack app/bot. |
| `files:write` | Upload and share clean Case attachments in the original thread. |
| `files:read` | Read attached files and confirm the target share when Slack's completion response is lost. |
| `users:read` | Resolve `<@U…>` mentions and message authors to display names (`users.info`), so stored Case text is readable. |

Do not add `chat:write.public`: monitored public channels must explicitly contain
the app. Do not add workspace-admin, user-token, or unrelated scopes "just in
case". A future feature that genuinely needs another scope must introduce it in
a reviewed ticket and update this guide.

After changing OAuth scopes, reinstall the app to the development workspace so
the granted bot token reflects the current scope set.

To verify attachment intake in the sandbox, grant the bot `files:read` under
**OAuth & Permissions → Bot Token Scopes** and reinstall the app to that workspace.
Use the reinstalled bot credential, join the monitored public channel, and invite
the bot to the monitored private channel. Keep the `message.channels` and
`message.groups` subscriptions. Test a root upload, a file-only reply and a
reply with **Also send to channel**. Slack broadcast pointers may omit file
metadata, which can arrive in the corresponding thread message.

## 3. Configure Events API subscriptions

Open **Event Subscriptions**, enable events, and set the Request URL to the
frozen callback URL:

```text
https://<dev-tunnel-host>/api/v1/providers/slack/events
```

Under **Subscribe to bot events**, subscribe to exactly these message event
families for the current integration:

- `message.channels`
- `message.groups`

USI accepts message events only when `channel_type` is `channel` or `group`,
then filters unsupported subtypes,
message edits/deletes, ignored channels, and the app's own bot messages in the
provider normalization layer. Do not subscribe to broad unrelated event families
as a substitute for that filtering.

## 4. Expose the callback through a public HTTPS tunnel

Start the normal local stack first. The local web ingress remains
`http://localhost:3000` and the API remains behind its `/api` development proxy.
Use any approved HTTPS tunnel that forwards the public origin to local port
`3000`; no tunnel vendor is part of the product contract.

Then update only the ignored local `.env`:

```text
USI_SLACK_CALLBACK_URL=https://<dev-tunnel-host>/api/v1/providers/slack/events
USI_SLACK_CLIENT_ID=<non-secret-client-id>
```

Never put a Slack bot token, signing secret, or client secret in `.env`,
`.env.example`, Next.js configuration, browser code, command-line arguments,
Jira, or a committed file.

A valid public TLS certificate is required. If the tunnel hostname changes,
update both the Slack Events API Request URL and `USI_SLACK_CALLBACK_URL` so they
stay identical.

## 5. Install the app and configure `secret_ref`

Install/reinstall the Slack app to the development workspace after the scopes
are correct.

Two sensitive values are associated with the Slack integration:

- **Signing Secret** from the app's Basic Information/App Credentials area.
- **Bot User OAuth Token** from OAuth & Permissions after installation.

The inbound webhook consumes the signing secret and the outbound Slack delivery adapter consumes the bot token. Both follow the same external-secret boundary.

`Integration.secret_ref` is an opaque **relative directory reference** below the
root configured by `USI_INTEGRATION_SECRETS_DIRECTORY`. For example, an
integration may persist the non-secret locator:

```text
slack/development-workspace
```

For an isolated sandbox workspace and monitored public/private channel, put the
non-secret Slack workspace ID and channel ID in the ignored root `.env` as
`USI_SLACK_TEAM_ID` and `USI_SLACK_CHANNEL_ID`. Start the local API once to
apply Flyway migrations, then run `pnpm local:slack:seed` from the repository
root. This idempotently creates or reuses the customer, Slack integration, and
monitored channel in the local Compose PostgreSQL database. It stores the
locator above, but neither reads nor stores the credential files. See
[`LOCAL_DEVELOPMENT.md`](LOCAL_DEVELOPMENT.md) for the local seed workflow.

The runtime resolves the two Slack credentials from separate files below the
same integration locator:

```text
<USI_INTEGRATION_SECRETS_DIRECTORY>/<secret_ref>/slack-signing-secret
<USI_INTEGRATION_SECRETS_DIRECTORY>/<secret_ref>/slack-bot-token
```

The normal administrator onboarding path does not require database access or
`local:slack:seed`:

1. Sign in as an administrator with `manage_integrations`.
2. Open **Ustawienia -> Integracje -> Dodaj Slack**.
3. Enter the Slack `team_id`, workspace name, and the relative `secret_ref`
   created above. The browser never receives either secret value.
4. Save, run **Testuj**, then **Pobierz kanały**. Discovery uses
   `auth.test` and cursor-paginated `conversations.list` and persists only
   public/private/Slack Connect channels where the app is a member.
5. Create a Customer under **Klienci**, map the discovered Channel under
   **Kanały**, and enable the Integration after the connection test succeeds.

The seed command remains an optional deterministic sandbox shortcut. OAuth app
creation and installation still happen in Slack; the secure external-secret
flow is the functional onboarding mode when OAuth client configuration is not
available.

The reference must be relative, may not contain traversal/backslash segments,
and the resolved file must remain physically below the configured secret root.
The resolver follows the same mounted-file model for `filesystem` and
`configtree` backends and does not bulk-import provider secrets into Spring's
Environment.

Create the directory/file using a method that does not put the secret value in
shell history. The signing-secret file must contain one non-empty value (an
ordinary trailing newline is accepted) and should have owner-only filesystem
permissions. Never commit that file or place it below the repository tree.

The database must never store the resolved signing secret or bot token in
`secret_ref`, `config_json`, workspace fields, errors, audit events, or raw
payloads. `secret_ref` stores the locator only.

## 6. Add the bot to monitored conversations

The app receives channel history/events only for conversations it is allowed to
access. After installation:

1. Invite the app to each public test channel that USI should monitor.
2. Explicitly invite it to each private test channel.

Use test content only. Do not connect the development app to customer support
channels.

## 7. Request verification and acknowledgement contract

The implemented Slack HTTP boundary preserves these rules:

1. Read the **raw request body before JSON parsing**.
2. Read `X-Slack-Request-Timestamp` and `X-Slack-Signature`.
3. Reject timestamps outside the five-minute replay window.
4. Build the Slack v0 signature base string from the version, timestamp and
   exact raw body; verify HMAC-SHA256 with the signing secret using a
   timing-safe comparison.
5. Resolve candidate signing secrets only from non-disabled Slack Integrations.
   For event callbacks, use the payload `team_id` to select the exact configured
   workspace (or one not-yet-bound configuring integration).
6. Handle `type=url_verification` only after request authenticity succeeds. Slack
   can omit `team_id` from this request; in that case require exactly one
   integration whose signing secret verified the request. If `team_id` is present,
   apply the usual workspace selection. Return the supplied challenge in the
   required response shape.
7. For `event_callback`, require `event_id`, durably write/deduplicate the
   authenticated delivery in `inbound_events`, and only then return HTTP 2xx.
8. Heavy normalization/case processing does not run in the request thread; later
   tickets consume the durable inbound row asynchronously/idempotently.
9. Never log the signing secret, bot token, complete authorization headers, or a
   secret-bearing diagnostic dump.

The deprecated verification token from a URL verification payload is not a
replacement for signing-secret verification. The webhook endpoint is exempt
from browser CSRF because Slack cannot supply a browser CSRF token, but only the
exact POST callback route is anonymous/CSRF-exempt; authenticity is enforced by
the Slack HMAC boundary itself.

## 8. Application-side metadata

The Settings/integration model may display non-secret operational information
only, such as:

- configured/connected status;
- Slack workspace external ID and display name;
- health/last-event information;
- an indication that a secret reference is configured.

It must never return or render the resolved bot token or signing secret. Do not
paste credentials into workspace identity fields as a shortcut.

## Verification checklist

Before considering the development Slack app ready for provider work, confirm:

- the app belongs only to a test workspace;
- bot scopes match the reviewed table above and no broad extra scopes remain;
- bot event subscriptions are exactly `message.channels` and `message.groups`
  for the current v1 feature set; DM and group-DM subscriptions are outside scope;
- the Request URL and `USI_SLACK_CALLBACK_URL` both end in
  `/api/v1/providers/slack/events` and use the same public HTTPS tunnel origin;
- the tunnel forwards to local web port `3000`;
- `.env` is ignored by Git and contains no Slack secrets;
- the Integration row has a relative `secret_ref` and the corresponding
  `slack-signing-secret` and `slack-bot-token` files exist only below the
  approved external integration-secret root;
- no token/signing-secret value is present in `git diff`, logs, Jira, screenshots
  committed to the repo, or browser-visible configuration;
- Slack shows the Request URL as verified after the Integration/secret reference
  is configured;
- a signed test event receives HTTP 2xx and produces one durable `inbound_events`
  row even when Slack retries the same `event_id`.

## Cleanup and rotation

If a development credential is exposed, rotate/revoke it in Slack immediately,
remove the local secret material, and treat any committed occurrence as a
security incident rather than merely deleting the newest line. When a sandbox
is no longer needed, uninstall/delete the development app and remove its local
secret directory.

## Slack references

- Events API: https://docs.slack.dev/apis/events-api/
- HTTP Request URLs / URL verification: https://docs.slack.dev/apis/events-api/using-http-request-urls
- Request signature verification: https://api.slack.com/authentication/verifying-requests-from-slack
- Scope reference: https://docs.slack.dev/reference/scopes/
