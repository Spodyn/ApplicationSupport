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

## Not ready for the internet yet

Environments run with the `local` profile behind a plain HTTP entrance on `127.0.0.1`. Before a real customer: a public entrance with TLS that
sets the client address (and `trusted_proxies` in the inner Caddy), the `prod` profile, encrypted storage traffic, an off-site backup,
server monitoring, and an independent security test.
