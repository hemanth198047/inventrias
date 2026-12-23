@echo off
rem Stop the platform. Data is kept in the Docker volume.
cd /d "%~dp0\.."
docker compose --env-file .env -f infra\docker-compose.yml down
