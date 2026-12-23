#!/usr/bin/env bash
# Stop the platform. Data is kept in the Docker volume; use "docker compose ... down -v" only if you really want to delete it.
set -euo pipefail
cd "$(dirname "$0")/.."
docker compose --env-file .env -f infra/docker-compose.yml down
