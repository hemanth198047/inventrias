@echo off
rem Start the platform with Docker Desktop. First run: copy .env.example to .env and set POSTGRES_PASSWORD and BOOTSTRAP_OWNER_PASSWORD.
cd /d "%~dp0\.."
if not exist .env (
  echo No .env file. Run: copy .env.example .env   then edit it ^(set POSTGRES_PASSWORD and BOOTSTRAP_OWNER_PASSWORD^).
  exit /b 1
)
docker compose --env-file .env -f infra\docker-compose.yml up -d --build
if errorlevel 1 exit /b 1
echo Started. Open http://localhost:8080 ^(or the HTTP_PORT you set in .env^).
