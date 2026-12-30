# Environments for customer companies (DEC-PLATFORM-001)

One company is one environment: its own database, queue, file storage, passwords, accounts and version. Environments share only the
server and the malware scanner. The owner manages them in the owner's own USI, page **Środowiska**; `agent.py` carries the orders out.

```
owner's USI  <--(agent asks for orders, own token)--  agent.py  --docker compose-->  usi-env-<slug>
```

The web application never touches Docker. The agent opens no port. Only a superadmin with two-factor sign-in sees the page; the
first one is the account named in `USI_PLATFORM_OWNER_EMAIL`.

## Releasing a new version

```
python infra/platform/build_release.py --state DIR --version 2027.01.10
```

This builds both images with current system packages and refuses to offer them when a database change would interrupt people
(`migrations.py`) or when a HIGH or CRITICAL vulnerability with a fix is found. Nobody is updated yet: the console shows
**Aktualizuj** next to each environment, so one company can go first.

An update: backup → trial restore of that backup → new version starts beside the old one → check → traffic moves → the old one finishes
its requests and stops. A failure before the traffic moves leaves the old version running. **Wróć do poprzedniej wersji** does the same in
the other direction and keeps the data.

An update replaces the application only. New versions of the database, queue, file storage and entrance (`DEFAULTS` in `agent.py`)
reach an environment on **Zatrzymaj** and then **Uruchom**: a short planned break, so agree on it with the customer. Restart the agent first
so that it knows the new versions, and make a backup before a new database version.

Database changes must work with both versions at once. Add first; remove in a later version, marked `-- contract: <version>`.

Images that already run on the server are offered without building them again, after the same two checks:
`build_release.py --state DIR --version V --api-image IMAGE --web-image IMAGE`.

## Installing the agent on a server

The server runs `infra/staging` ([STAGING_SERVER.md](../../docs/STAGING_SERVER.md)). A company gets the address
`https://<company>.<USI_COMPANY_DOMAIN>`:

```
visitor --HTTPS--> main Caddy --network hdinbox-companies--> usi-env-<company> (its own Caddy) --> its web and API
```

The main Caddy finds the company by its name in that network, so adding or removing one changes no configuration. It asks for a
certificate at the first visit and only when the company's entrance answers. A stopped company is answered with 503.

1. DNS: one record `*.<USI_COMPANY_DOMAIN>` with the server's address, without a proxy in front.
2. `docker network create --internal hdinbox-companies`
3. `USI_COMPANY_DOMAIN` in `state/runtime.env`, and `-f compose.yaml -f compose.companies.yaml` in every compose command of the main installation.
4. This folder as `/srv/hdinbox/app/platform`, and `/srv/hdinbox/platform/settings.json`: `{"entranceNetwork": "hdinbox-companies"}`.
5. A release (above) with `--state /srv/hdinbox/platform`.
6. `hdinbox-agent.service` into `/etc/systemd/system`, then `systemctl daemon-reload && systemctl enable --now hdinbox-agent`.

The service reads the token from the main installation's `core/usi.platform.agent-token`; there is no second copy. What it does is in
`journalctl -u hdinbox-agent`. After changing files of the agent: `systemctl restart hdinbox-agent`.

One new company takes about 1 GB of memory (measured on 2026-12-30), more with use, and about 0.8 GB extra during an update. Docker's default address pools have room for
about nine companies (three networks each); more need `default-address-pools` in `/etc/docker/daemon.json`.

## Proof

`python infra/platform/acceptance.py --state DIR SLUG` signs a test administrator in and keeps reading and writing through the public
entrance while you press **Aktualizuj** or **Wróć**. It fails on any failed request and on any lost write. Test environments only.

## Removing a company

**Usuń firmę** asks for the company's name and a two-factor code (DEC-COMPANY-DELETION-001). The environment stops at once and moves to the
end of the list, marked **Zarchiwizowana**, with the number of days left. Until then **Przywróć** starts it again with all its data.

After 30 days the agent deletes the database, files, passwords and backups (`DELETE`: `docker compose down --volumes` and the whole
`environments/<slug>` folder). It refuses while the environment is running, and it can safely be repeated after a failure. **Przedłuż**
moves the date by up to 12 months at a time. Deleting in the first 30 days needs the code e-mailed to `USI_PLATFORM_DELETION_EMAIL`, so
the superadmin mail (Settings → Superadmin mail) must work. Copies of backups kept elsewhere are not touched; delete them separately.

## AI in companies

Two optional values in the agent's `settings.json`: `geminiKeyFile` (path of the owner's Gemini key; the agent copies it to every company
at its next start or update) and `geminiRelay` (`true` where `infra/staging/compose.gemini.yaml` runs). AI still stays off until the
company's administrator turns it on. **Limit AI…** sets the company's monthly budget (DEC-AI-LIMIT-001); the agent passes it on with its
next heartbeat, and the company's own installation enforces it even when the console is unreachable.

## Backups

Every update and every day. Encrypted, restored on trial before they count, newest 14 kept in `environments/<slug>/backups`.
Restoring replaces the data and interrupts work: `python infra/platform/agent.py --state DIR restore SLUG BACKUP`.

A backup on the same disk does not survive the loss of the server. Copy `backups` **and separately** the environment's `core` folder (it
holds the key; without it no backup can be read) to another place before the first real customer.

## Not ready for customers yet

Environments run with the `local` profile. On an HTTPS address the agent turns on secure session cookies, required two-factor sign-in for
administrators and the visitor's real address. Before a real customer: the `prod` profile, encrypted storage traffic, an off-site backup,
server monitoring, and an independent security test. Give customers a domain separate from the owner's own installation, because a
subdomain can set cookies for the name above it.
