#!/usr/bin/env bash
# Load-tests a throwaway copy of the whole stack with 2,000 simulated users, then deletes it.
# Your own database is not touched. Stop your running copy first, or the two share the CPU.
#
#   docker compose --profile app build
#   (cd collab-server && npm ci)
#   ./loadtest/run.sh                     # core-api with its normal memory limit
#   CORE_MEM=2g ./loadtest/run.sh         # try another limit
#   SCRIPT=reconnect.mjs ./loadtest/run.sh  # only check live updates after a mass reconnect
set -euo pipefail
cd "$(dirname "$0")/.."
export MSYS_NO_PATHCONV=1   # Git Bash on Windows: leave container paths alone
root=$(pwd -W 2>/dev/null || pwd)
[[ -f .env ]] || { echo "Create .env first (see .env.example)"; exit 1; }
[[ -d collab-server/node_modules ]] || { echo "Run npm ci in collab-server first"; exit 1; }

project=cc-load
dc() { docker compose -p "$project" -f docker-compose.yml -f loadtest/compose.yml --profile app "$@"; }
out=$(mktemp -d)
cleanup() { touch "$out/stop"; wait || true; dc down -v >/dev/null 2>&1 || true; rm -rf "$out"; }
trap cleanup EXIT

dc up -d --no-build --wait postgres redis kafka core-api
dc up -d --no-build
in_web() { docker exec "$project-web-1" "$@"; }
for _ in $(seq 30); do
  in_web wget -qO- --header 'Content-Type: application/json' \
    --post-data '{"username":"seed_user","email":"seed@example.com","password":"local-test-123"}' \
    http://localhost:8080/api/auth/register >/dev/null 2>&1 && break
  sleep 1
done
docker run --rm -v "$root/loadtest:/w:ro" node:22-alpine node /w/seed.mjs \
  | dc exec -T postgres sh -c 'psql -q -v ON_ERROR_STOP=1 -U $POSTGRES_USER $POSTGRES_DB'

# CPU, memory and database pool, sampled every few seconds
while [[ ! -f "$out/stop" ]]; do
  docker stats --no-stream --format '{{.Name}} {{.CPUPerc}} {{.MemUsage}}' | grep "^$project" || true
  in_web wget -qO- -T 3 http://core-api:8080/actuator/prometheus 2>/dev/null \
    | awk '/^hikaricp_connections_(active|pending)/ { sub(/{.*/, "", $1); print $1, $NF }' || true
done > "$out/stats" 2>/dev/null &

docker run --rm --name "$project-gen" --network "${project}_default" --ulimit nofile=65536:65536 \
  -e JWT_SECRET="$(sed -n 's/^JWT_SECRET=//p' .env)" -e STAGES \
  -v "$root/loadtest:/w/test:ro" -v "$root/collab-server/node_modules:/w/node_modules:ro" \
  -w /w node:22-alpine node "test/${SCRIPT:-load.mjs}"

echo; echo "== PEAKS"
awk '/^cc-load/ { m = $3 + 0; if ($3 ~ /GiB/) m *= 1024; if ($2+0 > c[$1]) c[$1] = $2+0; if (m > g[$1]) g[$1] = m }
     /^hikari/  { if ($2+0 > h[$1]) h[$1] = $2+0 }
     END { for (k in g) printf "%-28s cpu %5d%%  mem %5d MB\n", k, c[k], g[k]; for (k in h) print k, h[k] }' "$out/stats" | sort
docker inspect -f 'core-api restarts: {{.RestartCount}}' "$project-core-api-1"
