#!/usr/bin/env bash
# Start the whole CodeCircle stack in Docker Compose and print the public link.
# Works in GitHub Codespaces and on any Linux machine with Docker.
set -euo pipefail
cd "$(dirname "$0")/.."

if [[ ! -f .env ]]; then
  echo "Creating .env with fresh random secrets..."
  {
    echo "POSTGRES_DB=codecircle"
    echo "POSTGRES_USER=codecircle"
    echo "POSTGRES_PASSWORD=$(openssl rand -hex 24)"
    echo "JWT_SECRET=$(openssl rand -base64 48 | tr -d '\n')"
    echo "JUDGE_WORKERS=1"  # small machines: 2 programs at once is plenty
  } > .env
fi

echo "Building and starting all services (the first run takes 5-10 minutes)..."
docker compose --profile app up -d --build

echo "Waiting for core-api to become healthy..."
for _ in $(seq 1 90); do
  state=$(docker inspect -f '{{.State.Health.Status}}' "$(docker compose ps -q core-api)" 2>/dev/null || true)
  [[ "$state" == "healthy" ]] && break
  sleep 5
done
if [[ "${state:-}" != "healthy" ]]; then
  echo "core-api did not become healthy. Last logs:"
  docker compose logs --tail 60 core-api
  exit 1
fi

if [[ -n "${CODESPACE_NAME:-}" ]]; then
  # Make the app reachable by anyone with the link (interviewers, friends).
  gh codespace ports visibility 8080:public -c "$CODESPACE_NAME" >/dev/null 2>&1 \
    || echo "Could not make port 8080 public automatically: Ports tab -> right-click 8080 -> Port Visibility -> Public"
  url="https://${CODESPACE_NAME}-8080.${GITHUB_CODESPACES_PORT_FORWARDING_DOMAIN:-app.github.dev}"
else
  url="http://localhost:8080"
fi

echo
echo "CodeCircle is running: $url"
echo "The judge downloads its language images (gcc, python, java) in the background;"
echo "the first Run may take a minute. Stop everything with: docker compose --profile app down"
