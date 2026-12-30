# Runs in a throwaway PostgreSQL container. The dump and the row counts come from one database snapshot.
set -euo pipefail
export PGHOST=postgres PGUSER=usi PGDATABASE=usi PGPASSWORD
PGPASSWORD=$(cat /run/db-password)
seal() { openssl enc -aes-256-ctr -salt -pbkdf2 -pass file:/work/passphrase -out "$1"; }
cat > /tmp/dump.sh <<'DUMP'
set -euo pipefail
pg_dump --format=custom --no-owner --no-privileges --snapshot="$SNAPSHOT" </dev/null \
  | openssl enc -aes-256-ctr -salt -pbkdf2 -pass file:/work/passphrase -out /out/database.enc
touch /tmp/dumped
DUMP
psql -X -q -A -t -v ON_ERROR_STOP=1 <<'SQL'
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SELECT pg_export_snapshot() AS snapshot \gset
\setenv SNAPSHOT :snapshot
\! bash /tmp/dump.sh
\o /out/rows.txt
SELECT table_name || '=' || (xpath('/row/n/text()', query_to_xml(format('SELECT count(*) AS n FROM %I.%I', table_schema, table_name), false, true, '')))[1]::text
FROM information_schema.tables WHERE table_schema = 'public' AND table_type = 'BASE TABLE' ORDER BY table_name COLLATE "C";
\o
COMMIT;
SQL
test -f /tmp/dumped
# Files after the database: everything the database points to already exists. Exit 1 only means a file changed meanwhile.
{ tar --create --directory=/objects . || [ $? -eq 1 ]; } | seal /out/objects.enc
tar --create --directory=/settings core integrations | seal /out/settings.enc
openssl cms -encrypt -binary -aes-256-gcm -outform DER -in /work/passphrase -out /out/key.cms /work/backup.crt
