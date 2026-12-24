#!/usr/bin/env bash
# Start the platform with Docker Compose. First run: copy .env.example to .env and set POSTGRES_PASSWORD and BOOTSTRAP_OWNER_PASSWORD.
set -euo pipefail
cd "$(dirname "$0")/.."
[ -f .env ] || { echo "No .env file. Run: cp .env.example .env   then edit it (set POSTGRES_PASSWORD and BOOTSTRAP_OWNER_PASSWORD)." >&2; exit 1; }
docker compose --env-file .env -f infra/docker-compose.yml up -d --build
echo "Started. Open http://localhost:${HTTP_PORT:-8080}  (sign in as the owner you configured)."
