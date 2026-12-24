@echo off
rem Builds and starts the Docker stack in a throwaway project with throwaway secrets, checks that it serves and signs in, then removes it and its data.
rem Needs Docker Desktop (Windows 10/11 includes curl.exe) and internet access to pull base images. Your own .env and data are not touched.
setlocal enabledelayedexpansion
cd /d "%~dp0\.."
set PORT=18080
set PROJECT=retailverify
set PW=Verify-%RANDOM%%RANDOM%%RANDOM%-x9
set ENVF=%TEMP%\retailverify.env
(
  echo POSTGRES_PASSWORD=pg%RANDOM%%RANDOM%%RANDOM%%RANDOM%
  echo BOOTSTRAP_OWNER_PASSWORD=%PW%
  echo BOOTSTRAP_OWNER_MUST_CHANGE=false
  echo HTTP_PORT=%PORT%
) > "%ENVF%"
set DC=docker compose -p %PROJECT% --env-file "%ENVF%" -f infra\docker-compose.yml
echo Building and starting (the first run downloads images and can take several minutes)...
%DC% up -d --build
if errorlevel 1 ( echo FAIL: docker compose up --build & goto :cleanup_fail )
echo PASS: images built and containers started
set TRIES=0
:wait
set /a TRIES+=1
for /f %%c in ('curl.exe -s -o NUL -w "%%{http_code}" http://localhost:%PORT%/api/auth/csrf') do set CODE=%%c
if "%CODE%"=="204" goto :up
if "%CODE%"=="200" goto :up
if %TRIES% GEQ 90 ( echo FAIL: backend did not answer within 3 minutes & goto :cleanup_fail )
timeout /t 2 /nobreak >NUL
goto :wait
:up
echo PASS: backend answers through the web container
for /f %%c in ('curl.exe -s -o NUL -w "%%{http_code}" http://localhost:%PORT%/') do set CODE=%%c
if not "%CODE%"=="200" ( echo FAIL: the app page is not served & goto :cleanup_fail )
echo PASS: app page served
for /f %%c in ('curl.exe -s -o NUL -w "%%{http_code}" http://localhost:%PORT%/actuator/health') do set CODE=%%c
if not "%CODE%"=="404" ( echo FAIL: actuator is reachable from outside & goto :cleanup_fail )
echo PASS: actuator is not exposed through the web container
set JAR=%TEMP%\retailverify.cookies
curl.exe -s -c "%JAR%" -o NUL http://localhost:%PORT%/api/auth/csrf
set TOKEN=
for /f "tokens=7" %%t in ('findstr XSRF-TOKEN "%JAR%"') do set TOKEN=%%t
for /f %%c in ('curl.exe -s -b "%JAR%" -H "X-XSRF-TOKEN: %TOKEN%" -H "Content-Type: application/json" -o NUL -w "%%{http_code}" -d "{\"username\":\"owner\",\"password\":\"%PW%\"}" http://localhost:%PORT%/api/auth/login') do set CODE=%%c
if not "%CODE%"=="200" ( echo FAIL: owner could not sign in, status %CODE% & goto :cleanup_fail )
echo PASS: owner signs in with the bootstrap password
echo All checks passed. Removing the throwaway stack.
%DC% down -v >NUL 2>&1
del "%ENVF%" "%JAR%" 2>NUL
exit /b 0
:cleanup_fail
%DC% logs --tail=40 backend
%DC% down -v >NUL 2>&1
del "%ENVF%" "%JAR%" 2>NUL
exit /b 1
