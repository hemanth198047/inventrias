@echo off
rem Stop the platform. Data is kept in the Docker volume.
cd /d "%~dp0\.."
set ENVARG=
if exist .env set ENVARG=--env-file .env
set POSTGRES_PASSWORD=unused-for-stop
docker compose %ENVARG% -f infra\docker-compose.yml down
