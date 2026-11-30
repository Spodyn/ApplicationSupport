# Appearance and design system

Owner-authorized interface redesign, 30 November 2026. It changes presentation and adds a personal
preference; CaseStatus, roles, permissions, workflow rules, SLA calculations and provider scope are unchanged.

## Themes

Two looks, each in light and dark, from the design handoff:

| Look | API value | Character |
| --- | --- | --- |
| Violet Aura | `VIOLET` | Violet accents, 10px/7px corners |
| Azure Precision | `PRECISION` | Blue accents, neutral surfaces, 6px/4px corners, monospace metadata |

`apps/web/design/tokens.json` is the handoff source. `app/design-tokens.css` declares the same values for
`<html data-look="…" class="light|dark">`, and a unit test fails if they differ. `app/design-system.css`
holds the shared component styles; the few differences between looks are CSS rules there, grouped under
`[data-look="precision"]`. Components never branch on the selected look.

## Preference

- Settings → Personalization is available to every authenticated account. It grants no administrative access.
- `GET`/`PUT /api/v1/users/me/appearance-preferences` read and write only the session account. `PUT` needs CSRF
  and both values. `saved: false` means the account has not chosen and carries the default.
- Migration V62 adds `user_appearance_preferences` (sparse, cascading with the account). It is expand-only, so
  the previous application version keeps working against the new schema.
- A change publishes the existing `application.preferences_changed` hint to that account's sessions.

## Startup and defaults

1. The server renders `data-look` from the `usi-look` cookie, and the light/dark class is applied before paint
   from browser storage. The signed-out screens therefore show the last local appearance.
2. After sign-in the workspace waits for the account preference, applies it and then renders. If it cannot be
   read, the local appearance is used and nothing is saved.
3. A stored account preference always wins. Without one, an explicit light/dark choice made before this feature
   (same `support-inbox-theme` key) is adopted and saved once. Otherwise the default is Violet Aura dark.
   `usi-appearance-owner` records whose choice the browser holds, so one account never inherits another's.

## Related interface behaviour

- Inbox list and case-details widths can be resized by drag or arrow keys; the width is remembered per browser.
- `N` opens notifications when focus is not in a field, menu or dialog.
- Statistics export (CSV, XLSX) is generated in the browser from the records the viewer already received, for the
  active filters. Text that could start a spreadsheet formula is prefixed in CSV; XLSX stores inline strings.
- "More filters" offers closure type and current deadline state. Existing metric definitions are unchanged.
- The Direct Messages list shows the newest message of each conversation (first 160 characters) to its two
  participants. The directory still exposes only account IDs and display names: the handoff's peer e-mail and
  presence are intentionally not shown.
- The sign-in artwork is decorative. Its messenger icons do not indicate supported integrations; v1 providers
  remain Slack, Microsoft Teams and Telegram.
