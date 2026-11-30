# Bulk Actions contrast correction — 2026-11-29

Scope: USI-113, owner request sections 8–9; baseline `a9ca64c9816cc872c1b7021d01d5d7160472ef73`.

The inbox intentionally keeps its accepted dark surfaces in both application themes. Bulk outline buttons inherited pale inbox text but used the shared light-theme `bg-card`, producing unreadable resting labels. The new browser regression reproduced **1.82:1** contrast for disabled Resolve in light mode before the correction. The test also requires an explicit visible focus outline in both themes.

The correction scopes existing dark-surface colors to the Bulk toolbar, covering Assign, Resolve, Ignore, Claim, Select visible, Select all matching and Clear selection. Hover/active, visible keyboard focus and muted but readable disabled/loading states are explicit. The matching selector exposes `aria-busy`; selection, permissions, confirmation, workflow and API behavior remain unchanged. No dependency, migration, global button palette or navigation change.

Local results:

| Check | Result |
| --- | --- |
| Frozen lockfile install | PASS |
| ESLint, TypeScript | PASS |
| Frontend unit | PASS, 154 tests |
| Production build | PASS |
| Targeted browser | PASS, 5 tests, zero retries |
| Measured browser contrast | PASS, >=4.5:1 in light/dark default, hover, focus, active, disabled and loading states |
| Keyboard selection clearing | PASS, Enter activates Clear selection |
| V8 measured scope | PASS: lines 87.05%, statements 84.90%, functions 83.87%, branches 84.84% |
| Inventory and diff checks | PASS |

The V8 scope covers existing security/configuration/auth/transport and operational SLA modules; it does not measure toolbar CSS. Browser assertions measure the actual rendered colors, including transparency and disabled opacity, instead of checking CSS class names. Existing selection/Assign/retry browser scenarios still pass. Exact-HEAD push/PR CI is authoritative before integration. Staging and real-provider acceptance remain NOT RUN by this worker.

Restart: worktree `ApplicationSupport-maintenance-bulk`, branch `codex/USI-113-bulk-contrast`. Local red/green logs and Playwright trace/screenshots remain in that worktree; no live data or provider credentials were used.
