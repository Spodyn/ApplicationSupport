# Business hours: exact midnight compatibility

Approved owner request, 2026-11-29; USI-147 persistence extension. The E14
pre-flight already represents overnight schedules as adjacent-date ranges ending
at `24:00` and starting at `00:00`. The former implementation rejected that
exclusive end and its calculator could not read it.

## Compatibility stage

PostgreSQL `TIME` already supports `24:00:00`; no Flyway migration or rewrite of
existing schedules is needed. Read the end as text because JDBC `LocalTime`
cannot represent 24:00. Calculations resolve that exclusive end to the next local
date's start of day, preserving the last minute, timezone/DST and exception
precedence. Existing times and historical snapshots keep their meaning.

The first stage only adds compatible readers. The administration write validator
and UI continue to reject/not offer `24:00`. Deploy this stage before enabling
All day. The subsequent feature release can safely roll back to this reader
release while keeping full-day schedules and Case snapshots. Rolling back to an
older binary that cannot parse `24:00` is unsupported after activation; retain
this compatibility release as the rollback image. Do not truncate data to 23:59
or rewrite historical Case snapshots to make an older binary start.

## Verification

`BusinessTimeCalculatorTests` reproduces the old parser failure and checks exact
midnight, the last minute, 23/25-hour Warsaw DST days and closed/partial date
exceptions. `BusinessHoursIntegrationTests` reads a native PostgreSQL full-day
interval through the actual repository and calculates its final minute. The
existing authorization, audit, validation and schedule bootstrap tests remain.

Local evidence on the compatibility stage: frozen-lockfile install, 348 backend
unit/module/architecture tests plus packaging, 7 focused real-PostgreSQL
integration tests, 101 configuration tests and feature inventory passed. The
new calculator tests first failed twice on the previous `24:00` parser. No
assertions or security controls were removed. Full eight-job push/PR CI must
still qualify the exact published revision; these scoped checks are not a CI
substitute.

## All day feature stage

Settings → Business hours offers Closed, Custom working hours and All day for
each weekday, plus Set all days to All day (24/7). All day preserves the existing
break control; the 24/7 shortcut explicitly removes breaks from all seven days.
Saving uses the existing schedule API, permission and audit path. All day writes
`00:00–24:00`; custom ranges may also end at `24:00`. Starts must remain between
00:00 and 23:59, ends between 00:00 and 24:00, and weekly ranges cannot overlap.
Date-specific CLOSED/OPEN/OVERRIDE behavior remains authoritative. An entirely
closed weekly schedule is still rejected.

Existing schedules require no migration. Since the owner decision of
2026-11-30 a saved calendar applies to every open Case from that moment, while
earlier time keeps the earlier rules; see
[Open Cases and calendar changes](#open-cases-and-calendar-changes). SLA policy
snapshots, Support replies and elapsed customer follow-up semantics are
unchanged. OOO uses the same business-time calculator and is suppressed while
support is open.

The feature release requires the exact-midnight compatibility stage as its
deployed predecessor and rollback floor. Rollback to that image keeps native
PostgreSQL values and Case snapshots readable. Never roll back below that floor
after enabling full-day intervals, and never rewrite historical deadlines.

Additional regressions cover PL/EN component controls, adapter roundtrips with
breaks, browser save/reload, real full-stack UI/API/PostgreSQL persistence and
restoration, authorization, invalid endpoints, overlap, audit and date exceptions.
The full-stack scenario also creates a Case under 24/7, checks that its FRT
follows a saved calendar change, delivers a support reply and customer follow-up,
then checks NRT, the retained owner and unchanged first-response history against
the original full-day snapshot.

Local feature evidence: 349 backend tests plus packaging, 8 focused actual
PostgreSQL integration tests, 157 frontend tests, lint, strict TypeScript,
production build, 72 isolated browser scenarios, OpenAPI generation/lint/client
checks and additive compatibility passed. Scoped V8 coverage remains 87.05%
lines, 84.90% statements, 83.87% functions and 84.84% branches; it is not whole-app
coverage. npm audit reported no known vulnerabilities. Complete exact-HEAD CI
and deployment outcomes remain the integration gate.

Live staging configuration and SLA acceptance are separate; no live settings
were changed during implementation. Exact CI and deployment evidence belongs to
the corresponding PR and final maintenance report.

## Open Cases and calendar changes

`DEC-SLA-OPEN-CALENDAR-001` (owner decision, 2026-11-30). Saving weekly hours,
the timezone or date exceptions locks the active schedule and every open Case,
then moves each Case onto the new calendar in the same transaction. A Case
snapshot keeps the earlier calendar for the time before the change
(`previous.until` and `previous.schedule`), so consumed business time, elapsed
history and resolution metrics do not move. Only future instants of unexpired
response, unclaimed and in-progress deadlines are recalculated to keep the same
business time left. Each changed Case emits `case.sla_changed`. Saving unchanged
rules does nothing. Startup runs the same operation for open Cases left on an
earlier calendar, and reopening a Case applies the active calendar.

No migration is needed. After an application rollback, the previous version
ignores the added snapshot field: it keeps the stored deadline instants but
measures business time before the latest change with the new rules, until the
current version is restored. New Cases wait for a schedule change in progress
before taking their snapshot.
