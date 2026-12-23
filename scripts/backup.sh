#!/usr/bin/env bash
# Logical backup of the database to backups/retail-YYYYmmdd-HHMMSS.dump (pg_dump custom format) plus a SHA-256 file.
# Works against the compose database by default; set PGHOST/PGPORT/PGUSER/PGPASSWORD/PGDATABASE to back up any PostgreSQL directly.
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p backups
out="backups/retail-$(date +%Y%m%d-%H%M%S).dump"
if [ -n "${PGHOST:-}" ]; then
  pg_dump --format=custom --no-owner --file="$out" "${PGDATABASE:-retail}"
else
  [ -f .env ] && set -a && . ./.env && set +a
  docker compose --env-file .env -f infra/docker-compose.yml exec -T db pg_dump -U "${POSTGRES_USER:-retail}" --format=custom --no-owner "${POSTGRES_DB:-retail}" > "$out"
fi
[ -s "$out" ] || { echo "Backup is empty; something went wrong." >&2; rm -f "$out"; exit 1; }
( cd backups && sha256sum "$(basename "$out")" > "$(basename "$out").sha256" )
echo "Wrote $out ($(du -h "$out" | cut -f1))."
echo "A backup you have never restored is a hope, not a backup. Run scripts/verify-backup.sh $out"
