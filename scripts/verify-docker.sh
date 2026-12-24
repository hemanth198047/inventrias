#!/usr/bin/env bash
# Builds and starts the Docker stack in a throwaway project with throwaway secrets, checks that it really serves and signs in, then removes it (including its data).
# Needs Docker with Compose and internet access to pull base images. It does not touch your own .env or your real data volume.
# Prints PASS/FAIL per check and exits non-zero on the first failure.
set -uo pipefail
cd "$(dirname "$0")/.."
PORT="${VERIFY_PORT:-18080}"; PROJECT=retailverify
PW="Verify-$(head -c 12 /dev/urandom | base64 | tr -dc 'A-Za-z0-9')-x9"
ENVF="$(mktemp)"
cat > "$ENVF" <<EOT
POSTGRES_PASSWORD=$(head -c 18 /dev/urandom | base64 | tr -dc 'A-Za-z0-9')
BOOTSTRAP_OWNER_PASSWORD=$PW
BOOTSTRAP_OWNER_MUST_CHANGE=false
HTTP_PORT=$PORT
EOT
dc() { docker compose -p "$PROJECT" --env-file "$ENVF" -f infra/docker-compose.yml "$@"; }
cleanup() { dc down -v >/dev/null 2>&1; rm -f "$ENVF" "$ENVF.jar"; }
trap cleanup EXIT
fail() { echo "FAIL: $1"; dc logs --tail=40 backend 2>&1 | sed 's/^/  | /'; exit 1; }
pass() { echo "PASS: $1"; }

echo "Building and starting (first run downloads images and can take several minutes)..."
dc up -d --build || fail "docker compose up --build"
pass "images built and containers started"

for i in $(seq 1 90); do
  code=$(curl -s -o /dev/null -w '%{http_code}' "http://localhost:$PORT/api/auth/csrf" || true)
  [ "$code" = "204" ] || [ "$code" = "200" ] && break; sleep 2
done
[ "$code" = "204" ] || [ "$code" = "200" ] || fail "backend did not answer through nginx within 3 minutes (last status $code)"
pass "backend answers through the web container"

[ "$(curl -s -o /dev/null -w '%{http_code}' "http://localhost:$PORT/")" = "200" ] || fail "the app page is not served"
pass "app page served"
[ "$(curl -s -o /dev/null -w '%{http_code}' "http://localhost:$PORT/some/deep/link")" = "200" ] || fail "deep link does not fall back to the app"
pass "deep links fall back to the app"
[ "$(curl -s -o /dev/null -w '%{http_code}' "http://localhost:$PORT/actuator/health")" = "404" ] || fail "actuator is reachable from outside"
pass "actuator is not exposed through the web container"
curl -s -D - -o /dev/null "http://localhost:$PORT/" | grep -qi 'content-security-policy' || fail "security headers missing"
pass "security headers present"

JAR="$ENVF.jar"
curl -s -c "$JAR" -o /dev/null "http://localhost:$PORT/api/auth/csrf"
TOKEN=$(awk '$6=="XSRF-TOKEN"{print $7}' "$JAR")
code=$(curl -s -b "$JAR" -H "X-XSRF-TOKEN: $TOKEN" -H 'Content-Type: application/json' -o /dev/null -w '%{http_code}' -d "{\"username\":\"owner\",\"password\":\"$PW\"}" "http://localhost:$PORT/api/auth/login")
[ "$code" = "200" ] || fail "owner could not sign in (status $code)"
pass "owner signs in with the bootstrap password"
[ "$(dc ps --format '{{.Health}}' backend 2>/dev/null | head -1)" = "healthy" ] || fail "backend container is not reporting healthy"
pass "backend container healthcheck is healthy"
echo "All checks passed. Removing the throwaway stack."
