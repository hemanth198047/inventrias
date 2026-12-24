#!/usr/bin/env bash
# Restore a backup into the compose database. DESTRUCTIVE: replaces the current data. Stop the backend first (scripts/stop.sh), keep the db running.
set -euo pipefail
cd "$(dirname "$0")/.."
dump="${1:?usage: restore.sh backups/retail-....dump}"
( cd "$(dirname "$dump")" && sha256sum -c "$(basename "$dump").sha256" )
read -r -p "This REPLACES all current data with $dump. Type RESTORE to continue: " ans
[ "$ans" = "RESTORE" ] || { echo "Cancelled."; exit 1; }
[ -f .env ] && set -a && . ./.env && set +a
db="${POSTGRES_DB:-retail}"; user="${POSTGRES_USER:-retail}"
dc() { docker compose --env-file .env -f infra/docker-compose.yml "$@"; }
dc exec -T db psql -U "$user" -d postgres -c "DROP DATABASE IF EXISTS $db WITH (FORCE)" -c "CREATE DATABASE $db OWNER $user"
dc exec -T db pg_restore -U "$user" --no-owner --exit-on-error -d "$db" < "$dump"
echo "Restored. Start the platform again with scripts/start.sh."
