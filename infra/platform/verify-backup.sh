# Restores a backup into an empty database without any network, using only the recovery key, and compares every table.
set -euo pipefail
umask 077
openssl cms -decrypt -inform DER -in /backup/key.cms -inkey /run/recovery.key -out /dev/shm/passphrase
unseal() { openssl enc -d -aes-256-ctr -pbkdf2 -pass file:/dev/shm/passphrase -in "$1"; }
install -d -o postgres -g postgres /tmp/check
gosu postgres initdb --pgdata=/tmp/check --auth=trust --username=usi >/dev/null
gosu postgres pg_ctl --pgdata=/tmp/check --wait --silent --log=/tmp/check/log \
  --options="-c listen_addresses='' -c fsync=off -c full_page_writes=off" start
export PGHOST=/var/run/postgresql PGUSER=usi
createdb usi
unseal /backup/database.enc | pg_restore --dbname=usi --no-owner --no-privileges --exit-on-error
psql -X -q -A -t -v ON_ERROR_STOP=1 --dbname=usi > /tmp/rows.txt <<'SQL'
SELECT table_name || '=' || (xpath('/row/n/text()', query_to_xml(format('SELECT count(*) AS n FROM %I.%I', table_schema, table_name), false, true, '')))[1]::text
FROM information_schema.tables WHERE table_schema = 'public' AND table_type = 'BASE TABLE' ORDER BY table_name COLLATE "C";
SQL
test -s /tmp/rows.txt
cmp /tmp/rows.txt /backup/rows.txt
unseal /backup/objects.enc | tar --list >/dev/null
unseal /backup/settings.enc | tar --list | grep -q USI_PAGINATION_CURSOR_SIGNING_KEY
