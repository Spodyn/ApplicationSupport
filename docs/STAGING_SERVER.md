# Test server

One Ubuntu 24.04 server runs the whole application in containers (DEC-STAGING-SERVER-001). It is a test server, not
production: the page title and the sign-in screen are marked STAGING. The address of the server and its credentials are
not kept in this repository.

GitHub Actions only checks the code. A merge to `main` deploys nothing; a release is put on the server by its operator.
The former deployment over VPN to the previous server was removed on 2026-12-30.

## What runs there

- `infra/staging/compose.yaml`: Caddy, web, API, PostgreSQL 18, RabbitMQ, MinIO and ClamAV.
- Only Caddy has ports published to the network (80 and 443). It obtains and renews the HTTPS certificate by itself. `/actuator`,
  `/api/v1/provisioning` and `/api/v1/platform-agent` are answered with 404 from the network.
- Web and API run as non-root users, with read-only file systems and without capabilities.
- Data lives in named volumes. Never run `down --volumes` on the server.

## Configuration

`init_state.py` creates the state directory once and never changes existing values:

```bash
python3 infra/staging/init_state.py --directory /srv/hdinbox/state --admin-email <address>
```

| Folder in `state` | Content |
| --- | --- |
| `core` | Random passwords and the server key, as files read by Spring (`USI_CORE_SECRETS_DIRECTORY`). Optional keys, such as `usi.ai.gemini-api-key` and `usi.platform.agent-token`, are files here too. |
| `integrations` | Provider secrets by `secret_ref`, for example `slack/default` |
| `addons` | Optional separately distributed programs, for example the personal Teams bridge |
| `trust`, `minio-tls`, `ca` | Private certificate for traffic to the object storage. It is valid for one year. |
| `recovery` | The age key of backups. Keep a second copy outside the server. |

A second name that only leads to the application, such as the bare domain, goes to `USI_REDIRECT_ADDRESS`.

Values that are not secret go to `state/runtime.env`: `USI_PUBLIC_HOST`, image names, `USI_SLACK_CLIENT_ID`,
`USI_TEAMS_APP_ID`, `USI_TEAMS_CLIENT_ID`, `USI_TEAMS_TENANT_ID`, `USI_TEAMS_PERSONAL_BRIDGE`, `USI_PLATFORM_ENABLED`,
`USI_PLATFORM_OWNER_EMAIL` and `USI_PLATFORM_DELETION_EMAIL` (receives the code for deleting a removed company early). Two-factor sign-in of the platform owner cannot be turned off here.

## Companies

A server that also runs companies' environments adds `infra/staging/compose.companies.yaml` and the agent; the steps are in
[infra/platform/README.md](../infra/platform/README.md#installing-the-agent-on-a-server). It publishes two ports that the network cannot
reach: the API for the agent on `127.0.0.1:8082`, and the malware scanner on Docker's bridge address for the companies' containers.
`USI_COMPANY_DOMAIN` in `runtime.env` is the domain above their addresses.

### Gemini refuses the location of the server

Google places some IPv4 addresses in the wrong country and answers "User location is not supported" (`AI_LOCATION_REJECTED`) although
the server stands in a supported one. Add `-f compose.gemini.yaml` to the compose command: a small relay then reaches Gemini over the
server's own IPv6 address. Use it only when the server really stands in a country Google supports.

## Moving data from another installation

- Stored provider secrets, mail passwords and two-factor secrets are encrypted with the server key. A database copied to
  a server with another key must have them encrypted again. Never reuse the key from `.env.example`: it is public.
- Only one installation may receive the events of an integration. Stop the old one before the provider addresses change.

## Alarms

`monitor.py` runs every minute from a systemd timer. It checks the services, the public address, the certificate, the companies'
environments, disk space and the server agent, and reports to an outside watcher (a "dead man's switch" service that accepts
`POST <address>` for success and `POST <address>/fail` for a problem). The watcher e-mails the owner when a problem lasts three minutes,
when the reports stop because the whole server is down, and when everything works again. The report names only the failed part.

Put the watcher's private address in `state/watcher-url` (mode 600). Without that file the results are only in
`journalctl -u hdinbox-monitor`.

```bash
install -m 644 hdinbox-monitor.service hdinbox-monitor.timer /etc/systemd/system/
systemctl daemon-reload && systemctl enable --now hdinbox-monitor.timer
```

## Logs

What the containers print is copied to text files, one per UTC day for all companies, for example `/srv/hdinbox/logs/2026-12-30.txt`.
Every line has the UTC time, company, service, level, the person's e-mail and the message; further lines of an error are indented.
Routine lines and database values are left out, and a line repeated in a row is written once with a count. Files older than a week are
compressed (`zless 2026-12-01.txt.gz`), and files older than 100 days are deleted. If all files together exceed 5 GB, the oldest go
earlier. Only root can read the folder. The logs of a deleted company stay until they expire (DEC-LOG-VIEWS-001).

`--name` in `hdinbox-logs.service` is the company name shown for the main installation.

`daily_logs.py` runs every minute from a systemd timer:

```bash
install -m 644 hdinbox-logs.service hdinbox-logs.timer /etc/systemd/system/
systemctl daemon-reload && systemctl enable --now hdinbox-logs.timer
```

Run `systemctl start hdinbox-logs.service` before containers are recreated: Docker removes the log of a container together with it, so
lines printed since the last run, less than a minute old, would be lost.

## Checks

```bash
python3 -m unittest discover -s scripts/tests -p test_staging_deployment.py
python3 infra/staging/test_compose.py
python3 infra/staging/smoke.py --origin https://<host> --public-only
```

`test_compose.py` starts a disposable copy with its own random data and removes only that copy. CI runs it in the
`infrastructure` job together with the image scan, which fails on every HIGH or CRITICAL finding.

Before an update take a database dump. Migrations only add, so the previous image keeps working on the new schema.

`USI_JAVA_PREFER_IPV4` is on by default, because the HTTP client timed out on an IPv6 route without egress.
