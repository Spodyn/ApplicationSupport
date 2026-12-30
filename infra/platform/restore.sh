# Puts a backup in place of the current data. The replaced database stays under another name.
set -euo pipefail
umask 077
openssl cms -decrypt -inform DER -in /backup/key.cms -inkey /run/recovery.key -out /dev/shm/passphrase
unseal() { openssl enc -d -aes-256-ctr -pbkdf2 -pass file:/dev/shm/passphrase -in "$1"; }
export PGHOST=postgres PGUSER=usi PGPASSWORD
PGPASSWORD=$(cat /run/db-password)
dropdb --if-exists --maintenance-db=postgres usi_restoring
createdb --maintenance-db=postgres usi_restoring
unseal /backup/database.enc | pg_restore --dbname=usi_restoring --no-owner --no-privileges --exit-on-error
unseal /backup/objects.enc | tar --extract --directory=/objects
psql -X -q -v ON_ERROR_STOP=1 -v before="usi_before_$(date -u +%Y%m%d%H%M%S)" --dbname=postgres <<'SQL'
SELECT count(pg_terminate_backend(pid)) FROM pg_stat_activity WHERE datname = 'usi' \g /dev/null
ALTER DATABASE usi RENAME TO :"before";
ALTER DATABASE usi_restoring RENAME TO usi;
SQL
