# Unified Support Inbox - Decision Registry

**Status:** FROZEN v1 decisions

## Owner override — 2026-11-19 / provider deletion

The owner requested retained information for deleted messages during the Teams audit. A trustworthy provider delete now preserves the last accepted text, author, timestamps and attachments, with a muted explicit deletion marker. Later edits cannot resurrect it. Normal Case authorization, CLEAN-only attachment access, retention expiry and legal erasure still apply. Previously erased text is not reconstructed automatically. Machine decision: `DEC-PROVIDER-DELETED-CONTENT-001`; source: `OWNER_REQUEST_2026_11_19_TEAMS_AUDIT`.

This is the human-readable index. `decision-registry.yaml` is the machine-readable companion used by agents/orchestrators.

## Interpretation

- `FROZEN` means implementation follows the decision unless a later explicit contract override exists.
- Current-ticket later overrides take precedence over older descriptions/comments.
- A normal technical implementation choice does not become a product blocker merely because Jira omitted a class/index/library detail.

## Decision index

| ID | Area | Frozen decision | Source |
|---|---|---|---|
| DEC-SCOPE-001 | v1 scope | Slack + Teams + Telegram; e-mail/AI out | USI-6 / E00 |
| DEC-TENANCY-001 | tenancy | one customer per deployment, no runtime tenant_id | USI-40 |
| DEC-AUTH-001 | auth | local e-mail/password, server sessions, CSRF | USI-33, E04 |
| DEC-AUTH-002 | session | USI_SESSION, 12h idle, no remember-me | E04 pre-flight |
| DEC-RBAC-001 | roles | only USER and ADMIN | USI-32 |
| DEC-RBAC-002 | permissions | exact nine-code catalog | USI-32 |
| DEC-WF-001 | statuses | six canonical Case statuses | USI-35 |
| DEC-WF-002 | ownership | exactly one owner only in VERIFICATION | USI-35 |
| DEC-WF-003 | terminal | RESOLVED/IGNORED never reopen; linked successor | USI-35 / E07 |
| DEC-WF-004 | claim | explicit only; no auto assignment | USI-35 / E09 |
| DEC-IGNORE-001 | threshold | fixed 2 in v1 | USI-36 / E09 |
| DEC-IGNORE-002 | weight | immutable vote snapshot; default1/temp2 | USI-36 |
| DEC-IGNORE-003 | lifetime | voter can never Claim/Reply same Case | USI-36 |
| DEC-ASK-001 | legacy Ask Customer | Superseded by DEC-CASE-CONSECUTIVE-REPLIES-001 | USI-37, E09 |
| DEC-ASK-002 | waiting | Superseded by DEC-OPERATIONAL-SLA-001 | USI-37 / E09 |
| DEC-RESOLVE-001 | normal resolve | current owner from VERIFICATION | USI-35 |
| DEC-RESOLVE-002 | force resolve | ADMIN+force_resolve, any nonterminal | USI-35 |
| DEC-SNOOZE-001 | snooze | per-user, any visible nonterminal, 1m-30d (owner override 2026-11-29) | USI-37 / E09 |
| DEC-READ-001 | unread | per-user sparse state; customer inbound makes eligible users unread | USI-37 / E10 |
| DEC-MSG-001 | message body | safe plain text/Markdown; no raw executable HTML | E08 |
| DEC-MSG-002 | delivery | SENT=provider accepted; retry 8/24h | E08 |
| DEC-ATT-001 | attachment limits | 25MiB/file, 10 files, 50MiB/message; public reply accepts text and/or CLEAN files | E08 |
| DEC-ATT-002 | scan | only CLEAN usable; ClamAV default scanner | E08 / E20 |
| DEC-SLA-001 | response clocks and resolution time | FRT 15m from provider time, NRT 30m from first durable follow-up, business warning at 25% remaining, two TTR results, legacy aging retained | E13 + owner approval for response SLA |
| DEC-SLA-002 | snapshot | Case snapshots SLA policy + schedule/timezone; calendar changes now apply to open Cases (DEC-SLA-OPEN-CALENDAR-001) | E13 |
| DEC-SCHED-001 | business hours | default Mon-Fri09-17; OOO off; DST aware | E14 |
| DEC-SCHED-002 | invalid schedule | weekly opening required; NO_FUTURE_OPENING fallback | final freeze |
| DEC-NOTIFY-001 | defaults | no external rule/destination active by default | E15 |
| DEC-NOTIFY-002 | retry/dedup | sourceEvent+rule+destination, 8/24h | E15 |
| DEC-STATS-001 | access | own stats for USER; global requires ADMIN+view_global_statistics | E16 |
| DEC-ADMIN-001 | current work | /statistics -> Aktualna praca; ADMIN-only read | USI-39 |
| DEC-CHANNEL-IGNORE-001 | ignored channel | future inbound -> IGNORED_BY_CHANNEL; no Case/Message/SLA/read-state | USI-80 |
| DEC-AUDIT-001 | audit | append-only, sanitized metadata, hash-chain evidence | E17 |
| DEC-SLACK-001 | scope | public/private/Connect, no DM/groupDM | E12 |
| DEC-TEAMS-001 | scope | standard channels + group chats; no private/shared | E18 |
| DEC-PROVIDER-TELEGRAM-ACCOUNT-001 | Telegram account | Official account authorization with explicit consent; manual monitoring changes and customer mapping; metadata-only discovery storage; no prior-message import | USI-25 / owner expansion, 2026-11-30 |
| DEC-TG-001 | scope | private/group/supergroup/topics; no broadcast channels | E19 |
| DEC-SEC-001 | secrets | no prod secrets to browser/repo/Codex/CI | E20 |
| DEC-OPS-001 | hosting | dedicated EU Linux VM, no K8s baseline | E22 |
| DEC-OPS-002 | deployment | the operator updates staging (DEC-STAGING-SERVER-001); prod needs human approval | E22/E25 |
| DEC-DR-001 | RPO/RTO | DB<=5m, attachment<=1h, deployment RTO<=2h | E23/final freeze |
| DEC-PERF-001 | load | 200 concurrent, 5k cases/day, 100 events/s burst | E24 |
| DEC-RELEASE-001 | pilot | 5-10 users, >=5 business days, stop criteria | E25 |

## Non-blocking technical resolutions

These are implementation directions already implied by Jira and architecture and are **not** reasons to ask the Product Owner again:

- **Case view model:** API projections map through one explicit DTO -> stable frontend domain/view mapper. Component fixtures are not a second backend contract (`USI-88`).
- **Canonical user identity:** backend user ID is canonical. `User` and `AdministrationUser` frontend shapes are projections of the same identity; do not synchronize identities merely by e-mail when canonical ID exists.
- **Analytics dimensions:** reporting categories may be derived from canonical data but never become additional `CaseStatus` values.
- **Workflow UI:** accepted Claim/Ignore/Ask/Resolve/Snooze/admin actions use server-calculated action availability and stable problem codes; UI does not implement a second state machine (`USI-113`).

## Human-decision boundary

A human decision is required only when a proposed change alters the frozen contract, including scope, workflow, roles/permissions, security boundary, destructive retention semantics, paid/commercial commitments, production authority, pricing/customer commitments, or new legal/compliance obligations.


Slack intake override (user request, 2026-11-09): discover authorized bot channel membership automatically. Active supported Slack channels without a customer mapping create visible Cases with customer NULL, labeled "Nie przypisano". Preserve existing customer mappings and ignored flags; never guess a customer. See INTEGRATIONS.md section 2.4.

## Owner interface extension, 2026-11-10

- DEC-UX-I18N-001: English default and optional Polish interface, immediate switching, account-scoped browser preference, structured catalogs, unchanged user/provider content and technical enums.
- DEC-UX-BULK-001: explicit bounded selection, per-Case permissions/workflow, confirmation and durable partial results for existing Claim/Assign/Resolve/Ignore; normal Resolve never implies Force Resolve.
- DEC-DIRECT-MESSAGES-001: One-to-one internal text messages between active users. Access and realtime hints are participant-only, including for administrators. See [DIRECT_MESSAGES.md](DIRECT_MESSAGES.md).
- DEC-UX-PRESENTATION-001: gray resolved indicators, accessible button feedback, Enter/Shift+Enter composer, SLA shortcut without arrow, no Customer/Channel inbox filter choices, wrapping long conversation messages.

The grouped owner requests of 2026-11-10 and 2026-11-12 define the interface and bulk decisions. The detailed contract is [UX_BULK_I18N.md](UX_BULK_I18N.md).

## Owner Case conversation extension, 2026-11-15

- DEC-CASE-INTERNAL-NOTES-001: Case-scoped internal text notes use existing Reply eligibility for authorship and Case read access for visibility. Notes have a separate persistence and realtime path from customer delivery. See [Product Contract](PRODUCT_CONTRACT.md#9-messages-and-delivery).

## Simplified Case workflow projection

- DEC-CASE-WORKFLOW-PROJECTION-001: four workflow labels with separate Ignore votes and terminal reason. The unassigned work queue excludes waiting, and Archive is an explicit history filter. Existing v1 writes remain compatible. See [Product Contract](PRODUCT_CONTRACT.md#4-canonical-case-state-machine).

- DEC-CASE-WORKFLOW-COMMANDS-001: administrative undo applies to ordinary and forced resolution. Public replies enter owned waiting after delivery. The shared provider-context lock protects active generation uniqueness.
- DEC-OPERATIONAL-SLA-001: each accepted public message establishes an operational deadline. Historical FRT, NRT, TTR and breach records retain their original rules. Waiting expiry creates an internal follow-up reminder.
- DEC-OPERATIONAL-SLA-OVERDUE-001 (owner clarification, 2026-11-28): operational FRT/NRT remaining time pauses outside snapshotted business hours; once `dueAt` is reached, overdue duration grows in elapsed time during all closures. Historical business-time performance measurements remain unchanged.
- DEC-CASE-CONSECUTIVE-REPLIES-001 supersedes DEC-ASK-001. The owner can reply, add notes and resolve in OPEN and ASKED. Provider-confirmed public replies retain ownership. Further replies retain ownership and follow DEC-OPERATIONAL-SLA-001 for their deadline. An eligible agent can explicitly claim historical unassigned waiting. The legacy Ask endpoint is deprecated.

- TECH-TEAMS-SELECTED-FILES-001 (owner approval, 2026-11-19): the sandbox bot receives Graph application `Sites.Selected` and `write` only on USISandbox. A separate transient administrator session assigns the site grant; the bot receives no tenant-wide file access. See [Integration attachment boundaries](INTEGRATIONS.md#teams-attachment-transfer-owner-approved-2026-11-19).

## Owner history recovery catch-up, 2026-12-18

- DEC-RECOVERY-CATCH-UP-001: enabled automatic recovery resumes each monitored channel from its last fully processed automatic range, never across monitoring start or a deliberate disable gap. Replaces the current-window-only overdue rule. See [Product Contract](PRODUCT_CONTRACT.md#owner-approved-history-recovery-2026-11-20).

## Owner history recovery extension, 2026-11-20

- DEC-PROVIDER-HISTORY-RECOVERY-001: opt-in Slack and Teams manual from-date/all-history recovery, independent durable automatic schedules, old-thread replies, permanent provenance and FRT/NRT from durable addition. This replaces the older seven-day Slack-only recovery bound. See [History recovery](HISTORY_RECOVERY.md) and [Product Contract](PRODUCT_CONTRACT.md#owner-approved-history-recovery-2026-11-20).

## Owner provider onboarding extension, 2026-11-20

- DEC-PROVIDER-ADMIN-ONBOARDING-001: admin-managed Slack/Teams connections, per-connection discovery, instance-specific bot/callback, one selected Teams team verified before persistence, and a new team-only package with message/channel-list RSC. Supersedes the earlier group-chat intake profile while preserving historical data. See [provider onboarding](PROVIDER_ONBOARDING.md).

## Owner Case inbox title correction, 2026-11-27

- DEC-CASE-SOURCE-TITLE-001: Case cards use the actual provider source name independently of customer mapping, with a localized missing-name fallback. Discovery renames refresh existing inboxes without changing identity or mappings. See [Product Contract](PRODUCT_CONTRACT.md#owner-approved-case-inbox-titles-2026-11-27).

## Personal inbox modes (owner decision, 2026-11-27)

**DEC-PER-USER-INBOX-MODES-001 — owner approved, 2026-11-27.** Every authenticated account can persist Unified (default) or Separate by platform mode. Provider tabs use the existing server filter and scoped counters; ordinary users gain no administrative privileges. Platform switching clears action targets and retains Case drafts. No grouping, workflow, SLA or provider behavior changes. [Contract](INBOX_PREFERENCES.md).

## Author outbound mutations (owner decision, 2026-11-28)

**DEC-OUTBOUND-MESSAGE-MUTATIONS-001 — owner approved.** Eligible authors may edit/delete delivered Slack/Teams public messages using supported provider operations and confirmed outcomes. Durable commands, safe retries, audited retained history and realtime updates preserve workflow/SLA semantics. Missing actual targets and partial multi-resource deletion are unavailable. Supersedes earlier outbound-mutation exclusions. [Contract](OUTBOUND_MESSAGE_MUTATIONS.md).

## Owner-approved integration, 2026-11-29

DEC-OWNER-APPROVED-INTEGRATION-001 supersedes the USI-247 Jira/external lease requirement for merge. Authenticated owner approval binds exact PR HEAD and main, both eight-job CI runs, strict protection and serialized protected squash. No fictional attestation; no production authority. [Contract](CI_INTEGRATION.md).


## Teams conversation modes — owner request 2026-11-29

Approved by the explicit 2026-11-29 maintenance request: configurable Thread-based and Channel-based Teams standard-channel handling; inherited integration defaults, per-channel override, atomic one-active-Case routing and safe destination changes. Retain existing selected-team security boundary, roles, provider credentials, Slack grouping, workflow and SLA. Deliver through a routing compatibility stage before enabling settings. See [the mode and rollout contract](TEAMS_CONVERSATION_MODES.md).

## Business calendar changes apply to open Cases, 2026-11-30

**DEC-SLA-OPEN-CALENDAR-001 — owner approved.** The global business calendar applies to every open Case from the moment it is saved: paused response clocks start, running clocks continue, consumed business time and history are preserved. SLA policy snapshots are unchanged. Countdowns show hours and minutes; the progress indicator moves continuously. [Contract](BUSINESS_HOURS_ALL_DAY.md#open-cases-and-calendar-changes).

## QA feedback corrections, 2026-12-03

Owner-approved resolutions of the 2026-12-03 QA feedback. No role, permission, provider scope or Case status changes. [Contract](PRODUCT_CONTRACT.md#owner-approved-qa-feedback-corrections-2026-12-03).

- **DEC-SNOOZE-BUSINESS-PRESETS-001.** Tomorrow and Next week resolve on the server to the next business-hours opening (Monday for Next week) from the organisation calendar. They stay selected as presets.
- **DEC-NOTE-ANY-VIEWER-001.** Anyone with Case read access may add an internal note without claiming the Case.
- **DEC-SEARCH-MESSAGE-BODY-001.** Search covers message bodies and notes through trigram indexes. It returns a snippet and includes the searcher's own snoozed Cases. This supersedes the earlier exclusion of full-text search from v1.
- **DEC-CASE-ORDERING-UNREAD-001.** Unread NEW work comes before other active work. Each bucket orders by the latest message, and the navigation badge counts the viewer's unread Cases.
- **DEC-CASE-CONTINUATION-HISTORY-001.** A successor Case is linked in Activity on both Cases and shows the earlier conversation read-only.
- **DEC-INBOX-HEADER-TOTAL-001.** In Separate mode the header and badge total every platform. Quick Views stay scoped to and labelled with the active platform.

## System e-mail, 2026-12-03

**DEC-SYSTEM-MAIL-001 — owner approved.** ADMIN-only universal SMTP sends password-reset links (self-service and administrator-issued), invitations, test messages and metadata-only SLA/operational alerts to the Case owner, active administrators or fixed addresses. The SMTP password is write-only and encrypted. Links are encrypted while queued and erased afterwards. Delivery uses a durable retried queue outside transactions, with no new role or permission. Not a support channel. [Contract](SYSTEM_MAIL.md).

**DEC-EMAIL-CHANNEL-001 — owner approved.** E-mail is a fourth support provider. ADMIN connects an IMAP/SMTP mailbox with a write-only encrypted password over TLS (OAuth for Microsoft 365/Google later). Only new mail is read, read-only. A new e-mail opens a Case and a reply joins its thread's Case; each sender is a channel assigned to a default customer until remapped. Auto-replies and bounces are ignored. Agent replies are threaded and idempotent. Attachments are quarantined and released only after a CLEAN scan. No new role, permission, status or SLA rule. [Contract](EMAIL_CHANNEL.md).

**DEC-ONBOARDING-WIZARD-001 — owner approved (roadmap 2026-12).** One "Dodaj kanał komunikacji" button opens a provider choice. Slack: generated manifest link plus "Add to Slack" OAuth; the bot token is stored encrypted on the server (installed/slack/<team_id>), never in the browser. Teams: Azure Bot steps, optional az script, generated package and admin consent link. Telegram: privacy reminder. E-mail: provider presets detected from the address (MX for company domains) with app-password help. Cards show a connection test and Działa / Wymaga uwagi. No new role, permission, scope or workflow rule. [Onboarding](PROVIDER_ONBOARDING.md).

**DEC-SAVED-REPLIES-001 — owner approved (roadmap 2026-12).** Saved replies: personal templates for every user, team templates edited by administrators (audited without the body), archived instead of deleted. In the composer `/` or the Templates button inserts a reply with Case variables; an unfilled variable blocks sending. Formatting is converted per platform (Slack mrkdwn, Teams markdown, plain text for Telegram and e-mail). Eight editable starter templates. No new role, permission or workflow rule. [Product contract](PRODUCT_CONTRACT.md#owner-approved-saved-replies-2026-12-04).

**DEC-CUSTOMER-HISTORY-001 — owner approved (roadmap 2026-12).** The Case panel lists the customer's other Cases from every channel and links to them. A team note per customer (up to 2000 characters) is read and edited by any user, like internal notes, with an optimistic version and an audit entry without the text. Not a CRM. [Product contract](PRODUCT_CONTRACT.md#owner-approved-customer-history-and-note-2026-12-04).

**DEC-SHORTCUTS-001 — owner approved (roadmap 2026-12).** Keyboard shortcuts on the Cases screen: J/K move through the list, R reply, I internal note (N stays notifications), E resolve, ? cheat sheet. They never fire while typing or with a modifier and only run actions the server offers. After resolving, the next open Case in the list opens. [Product contract](PRODUCT_CONTRACT.md#owner-approved-keyboard-shortcuts-2026-12-04).

**DEC-SCREEN-REVIEW-P2-001 — owner approved (roadmap 2026-12).** The P2 fixes from the screen review: inbox sorting by nearest SLA deadline and customer/channel filters (supersedes `inbox_customer_channel_filter_controls` in DEC-UX-PRESENTATION-001), clearer conversation header, ignore and admin actions, optional Ctrl+Enter sending, a Statistics overview, one Notifications section with test alerts, all-platform channel search, customer counts, a fuller business-hours editor, a bilingual out-of-office message with Polish variables and SLA units. Items 26 and 37 still need an owner decision. [Product contract](PRODUCT_CONTRACT.md#owner-approved-screen-review-p2-fixes-2026-12-04).

**DEC-ROUTING-RULES-001 — owner approved (roadmap 2026-12).** Ordered routing rules give a new Case its owner when intake creates it: channel, customer or phrase conditions (any of them), a single person or a round-robin group that skips inactive and away people. Assignment uses the existing ASSIGN semantics and is audited as SYSTEM; with no matching rule the Case stays NEW. People set a personal "away until". [Product contract](PRODUCT_CONTRACT.md#owner-approved-routing-rules-2026-12-04).

**DEC-WEB-PUSH-001 — owner approved (roadmap 2026-12).** Web Push per device with per-kind choices (new Case, assigned to me, customer reply, SLA warning). VAPID keys stay on the server, pushes are encrypted and sent only to known browser push services, notifications carry metadata only and open the Case. Off until VAPID keys are configured; the service worker still never caches the API. [Product contract](PRODUCT_CONTRACT.md#owner-approved-web-push-and-weekly-report-2026-12-04).

**DEC-WEEKLY-REPORT-001 — owner approved (roadmap 2026-12).** E-mail rules can select a weekly report: every Monday from 08:00 (business-hours time zone) recipients get last week's figures — volume, busiest channels, median first response, first-response SLA met and the oldest open Cases — once per ISO week, without conversation text. [Product contract](PRODUCT_CONTRACT.md#owner-approved-web-push-and-weekly-report-2026-12-04).

**DEC-AI-GEMINI-001 — owner approved (roadmap 2026-12).** Optional AI assistance, off by default and only with a server-side key (free Gemini tier, replaceable provider, fake in CI): conversation summary, reply suggestion the agent edits and sends, and background topic plus "Pilne" flag for new Cases, which routing rules can match. The provider sees Customer/Team-labelled text without names or notes. A used-up daily limit shows "Limit AI na dziś wyczerpany". Supersedes "AI features are outside v1". [Product contract](PRODUCT_CONTRACT.md#owner-approved-ai-assistance-and-translation-2026-12-04).

**DEC-TRANSLATION-001 — owner approved (roadmap 2026-12).** Optional on-click translation (Google Cloud Translation, server side): languages are detected locally, translations are stored and reused, replies can be sent in the customer's language after review with the original kept in history, and a monthly character limit warns at 80% and then blocks. [Product contract](PRODUCT_CONTRACT.md#owner-approved-ai-assistance-and-translation-2026-12-04).

**DEC-WHATSAPP-CHANNEL-001 — owner approved (roadmap 2026-12).** WhatsApp Business (Meta Cloud API) is a support provider. ADMIN connects a number with a verified, write-only token and app secret; signed webhooks only; one active Case per contact. Replies are text only (4096 characters) and only within 24 hours of the customer's last message — no templates; outside the window the composer explains that the agent can reply when the customer writes again. [Product contract](PRODUCT_CONTRACT.md#owner-approved-whatsapp-and-discord-channels-2026-12-04).

**DEC-DISCORD-CHANNEL-001 — owner approved (roadmap 2026-12).** Discord text channels are a support provider through the organisation's own bot (Gateway with the Message Content intent). New channels start ignored until mapped to a customer. A root message opens a Case; replies and its thread join it; agent replies go to the thread or answer the first message, text only (2000 characters), without pings. No DMs. [Product contract](PRODUCT_CONTRACT.md#owner-approved-whatsapp-and-discord-channels-2026-12-04).

**DEC-TEAMS-PERSONAL-001 — owner approved for local testing (2026-12-25).** A personal Microsoft Teams account is a support provider (`TEAMS_PERSONAL`) through a separate AGPL-3.0 bridge program on an unofficial interface. Device-code sign-in, encrypted session, one-to-one and group chats switched off by default, one active Case per chat, replies as the account with text and images, reactions, group names followed. Test accounts only; no SaaS use before a licence and terms review. [Product contract](PRODUCT_CONTRACT.md#personal-microsoft-teams-accounts-local-testing-2026-12-25).

**DEC-PLATFORM-001 — owner approved (2026-12-25).** The owner manages customer companies as separate isolated environments from a console: create, start, stop, update without interruption, return to the previous version, back up, invite administrators. Only server-configured owner accounts with two-factor sign-in reach it, and a separate server program carries out the orders. One customer per deployment (DEC-TENANCY-001) stays. Two-factor sign-in is available to every account. [Environments](../infra/platform/README.md).

**DEC-SENDER-MODE-001 — owner approved (2026-12-18).** Slack and Teams each have an installation-wide sender mode, `BOT` by default; `SUPPORT_ACCOUNT` is one shared OAuth account connected by an admin. Operators keep their own session, permissions and audit; no fallback between modes; monitoring and discovery unchanged. API for ADMIN with `manage_integrations`: read plus versioned, audited change (409 on a stale version, BOT always explicit, discovery untouched); the account mode needs a matching connected account and is not enabled before full readiness. An admin connects, renews and disconnects the shared account through OAuth (Slack user `chat:write` and `files:write`, Graph delegated `ChannelMessage.Send` and `ChannelMessage.ReadWrite`) with single-use session-bound state, workspace/tenant validation and encrypted credentials; the bot credential and the mode stay unchanged. Each reply keeps a sender snapshot (mode, version, identity reference, no tokens) also in the operator audit; delivery and retries stop on a version change or a missing account connection, with no bot fallback. Teams account replies go through Graph under the thread root; unknown results are not resent. Slack account replies use the shared user token under the thread root, also for files. The author edits and deletes them with the same token (owner override 2026-12-25). The author can delete, not edit, a Teams account reply (owner approval 2026-12-25). [Product contract](PRODUCT_CONTRACT.md#owner-approved-slack-and-teams-sender-mode-2026-12-18).

**DEC-AI-CASE-TAGS-001 — owner approved (2026-12-26).** Optional, off by default: AI gives every resolved Case one tag from the administrator's list, judged from the whole conversation, and statistics count resolved Cases per tag. Separate from the assistant switch; never delays or changes resolving; a reopened Case is tagged again. [Product contract](PRODUCT_CONTRACT.md#owner-approved-ai-assistance-and-translation-2026-12-04).

**DEC-RICH-TEXT-001 — owner approved (2026-12-28).** Messages keep the formatting they were written with. The server stores one form (USI markdown, `messages.body_format`) for bold, italic, underline, strikethrough, inline code, code blocks, quotes, links and mentions, and translates it from and to Slack, Teams, personal Teams, Telegram and WhatsApp. The composer has a formatting bar and suggests people after @; a chosen person is notified on Slack, Teams, personal Teams and Telegram. Mentions of people, groups and whole channels are highlighted in the conversation. E-mail and Discord replies stay plain text. Text written by a customer is never executed as markup, and unsupported formatting falls back to its words. [Product contract](PRODUCT_CONTRACT.md#formatting-and-mentions-2026-12-28).

**DEC-MANY-CONNECTIONS-001 — owner approved (2026-12-28).** One installation may connect several workspaces, organisations and accounts of the same platform: Slack workspaces, Teams teams and tenants (a connection may carry its own Microsoft application), Telegram bots and Telegram accounts, WhatsApp numbers, Discord servers, mailboxes and personal Teams accounts. For every Slack and Teams connection the administrator chooses separately whether the bot or its own shared account answers. The choice, its version, the plan and the encrypted account credential belong to that connection only. The choice made in the wizard applies to the next connection. A Telegram account can be connected once. One api_id/api_hash pair serves all Telegram accounts of a server. [Product contract](PRODUCT_CONTRACT.md#many-connections-per-platform-2026-12-28).

**DEC-ACCOUNT-FILES-001 — owner approved (2026-12-28).** The shared Teams account also starts new posts in channel-based channels, deletes them, and sends any file: images up to 2.9 MB inside the message, other files through the channel folder (delegated Files.ReadWrite.All; without it the reply is refused with SENDER_ACCOUNT_FILES_NOT_AUTHORIZED). A document attached in a channel is received through the same permission, only from the folder of that channel. A personal Teams account sends documents as separate messages after the text; a file a customer shares from OneDrive is shown with its name and link and is not copied. Teams group chats stay out of scope of the business connection. [Product contract](PRODUCT_CONTRACT.md#files-and-new-posts-from-accounts-2026-12-28).

**DEC-SETUP-GUIDES-001 — owner approved (2026-12-28).** Every channel has illustrated step-by-step instructions, the same in the connection wizard and in the guide tab, in Polish and English, in both looks and themes. [Product contract](PRODUCT_CONTRACT.md#illustrated-instructions-2026-12-28).

**DEC-MANDATORY-TWO-FACTOR-001 — owner approved (2026-12-29).** Two-factor sign-in uses an authenticator app and has no recovery codes; an administrator resets a lost phone. An administrator with manage_users may require it for administrators or for everyone. The requirement applies at each person's next sign-in and never interrupts people already working: after the password one screen shows the QR code and asks for the password and the code, and the server refuses everything else until both are right. Settings show only the sections the account's permissions open. [Security](SECURITY.md#customer-environments-and-two-factor-sign-in-dec-platform-001).

**DEC-PRODUCT-NAME-001 — owner approved (2026-12-30).** The product is called HDInbox everywhere people see it: screens, e-mail, installation guides, new Slack and Teams app manifests and the authenticator entry. Internal identifiers stay as they are: package names, USI_ settings, encryption contexts and stored Case numbers such as USI-123. An organization name chosen by an administrator is not changed.

**DEC-STAGING-SERVER-001 — owner approved (2026-12-30).** The test server is updated by its operator; GitHub Actions only checks the code and deploys nothing. It may run the same test connections as the local installation. See [STAGING_SERVER.md](STAGING_SERVER.md).

**DEC-ROLES-001 — owner approved (2026-12-30).** There are exactly four roles. SUPERADMIN has access to everything, manages all companies, and is given or taken only by a superadmin with a fresh two-factor code; at least one always remains. ADMIN manages everything in one company and gives the roles ADMIN, USER and CUSTOM. USER only works: Cases, a few basic statistics about the persons own work and the persons own account. CUSTOM is USER plus permissions chosen one by one, never manage_users; permissions can be chosen for no other role. ADMIN and SUPERADMIN must use two-factor sign-in. Switching off someones second step needs the administrators own fresh code. Existing administrators limited to some permissions became CUSTOM; server-configured owners became SUPERADMIN. Supersedes the two-role rule. [Permission matrix](PERMISSION_MATRIX.md).

**DEC-COMPANY-DELETION-001 — owner approved (2026-12-30).** Only a superadmin removes a company, with its typed name and a fresh two-factor code. It stops at once, is listed last as archived with the number of days left, and can be fully restored. Its data, files and backups are deleted automatically after 30 days. The time can be extended by 1 to 12 months at once, up to three years in total. In the first 30 days an earlier deletion needs a random six-digit code sent by e-mail to one address from server configuration: valid for 5 minutes, and the screen says only that it was sent. After the first 30 days a two-factor code is enough, also when the time was extended. [Environments](../infra/platform/README.md#removing-a-company).

**DEC-DAILY-LOGS-001 — owner approved (2026-12-30).** The server keeps the logs of all HDInbox containers in text files, one per UTC day, and deletes each file after 100 days. Only root can read them. Format and size limit: DEC-LOG-VIEWS-001. [Test server](STAGING_SERVER.md#logs).

**DEC-PLATFORM-MAIL-001 — owner approved (2026-12-30).** The owner's console has its own outgoing mail, separate from the system mail each company sets up for itself. Only a superadmin sees and changes it, under Settings, and every change needs a fresh two-factor code, because this mail carries the codes that delete a company. Alerts, invitations and password resets inside a company always use that company's own mail. Neither side ever falls back to the other. [System e-mail](SYSTEM_MAIL.md#mail-of-the-owners-console).

**DEC-SUPERADMIN-COMPANY-ACCESS-001 — owner approved (2026-12-30).** A superadmin has everything an administrator has, in every company, plus the owner's console. For a company in its own installation the superadmin confirms with a fresh two-factor code and gets a one-time link, valid for 2 minutes, that opens the company with full rights for 8 hours. The visit uses the superadmin's own account in that company, without a password and marked HDInbox; administrators of the company see it but cannot change it. The entry is recorded in the console and in the company. Such an account gets no e-mail and is not counted as a person of the company. [Security](SECURITY.md#customer-environments-and-two-factor-sign-in-dec-platform-001).

**DEC-SHARED-MAIL-001 — owner approved (2026-12-30).** The superadmin's mail server also sends the mail of companies that have no server of their own: invitations, password resets and notifications. It is on for every company by default and a superadmin turns it off per company. A company's own server always wins. The company sees only that HDInbox provides its mail, never the server or its password. At most 50 notifications in 24 hours leave each company through the shared server; later ones wait, while sign-in links are never held up. The console's own messages still never leave through a company's server. Replaces the rule of DEC-PLATFORM-MAIL-001 that neither side falls back to the other. [System e-mail](SYSTEM_MAIL.md#mail-of-the-owners-console).

**DEC-LOG-VIEWS-001 — owner approved (2026-12-30).** An administrator, and a custom account with view_audit, reads two logs of the own company in Settings. Audit Logs: every change of settings, accounts, roles, permissions and integrations with the value before and after, and sign-ins including failed ones; kept as long as the company exists. App Logs: work on Cases, delivery results and refused or failed requests of the last 100 days. Every entry has the UTC time, the persons e-mail, the action and the result, and cannot be changed or deleted in the application. Passwords and keys are only named as changed. Message text, passwords, keys and a mistyped sign-in address are never kept. Entries of the owners console are shown only to a superadmin. Server log files are for the owner only: one file per UTC day for all companies with the company, service, level and person on every line, compressed after 7 days, deleted after 100 days or, oldest first, above 5 GB in total. They stay when a company is deleted. Replaces the company folders of DEC-DAILY-LOGS-001. [Security](SECURITY.md), [test server](STAGING_SERVER.md#logs).

**DEC-PASSWORD-RESET-001 — owner approved (2026-12-30).** A password is reset only through a one-time link sent by e-mail or handed over by an administrator. The link carries the token, works once and expires after 5 minutes. A person with two-factor sign-in on also types a current code from the authenticator app before the new password is saved; a missing or wrong code does not use up the link. Two-factor sign-in itself is reset only by an administrator or a superadmin, never by e-mail. A first invitation is valid for 24 hours. Every e-mail is in English for now. [Authentication](AUTHENTICATION.md#password-reset).

**DEC-USER-PROFILE-001 — owner approved (2026-12-30).** Every person edits the own first name, last name, job title and profile picture under Settings, My profile. The picture and job title are shown only to signed-in people of the same company: in direct messages, on the user list and in the own menu. They are never sent to customers. E-mail and role stay with administrators. An uploaded picture is always re-created by the server as a 256 x 256 JPEG, so the original file and its location data are not kept. [Permissions](PERMISSION_MATRIX.md).

**DEC-AI-LIMIT-001 — owner approved (2026-12-30).** Every AI request is counted per calendar month (UTC) with the tokens the provider reports, priced from the provider's paid price list even on the free plan. Each company has a monthly limit in US dollars, 3 by default, which only a superadmin changes: for the own installation in Settings, AI and for a company on the environments page. Administrators see the cost and the limit but cannot change them. From 80 percent the settings warn; at the limit AI stops for this company only until the next month or a higher limit, and waiting background work is kept. A limit of 0 turns AI off. The cost is an estimate for control, not an invoice, and the last requests may pass the limit slightly. The provider's own spending cap stays as the second protection. [Operations](OPERATIONS.md#ai-assistance-and-translation-dec-ai-gemini-001-dec-translation-001).
