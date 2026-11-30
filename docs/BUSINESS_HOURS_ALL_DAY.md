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

This first stage only adds compatible readers. The administration write validator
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

Live staging configuration and SLA acceptance are separate; no live settings
were changed during implementation. Exact CI and deployment evidence belongs to
the corresponding PR and final maintenance report.
