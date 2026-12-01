#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
COMPOSE_FILE="$ROOT_DIR/docker-compose.yml"
BACKEND_ENV="$ROOT_DIR/backend/.env"

PGADMIN_CONTAINER="shiftwork-pgadmin"
PGADMIN_IMAGE="${PGADMIN_IMAGE:-dpage/pgadmin4}"
PGADMIN_PORT="${PGADMIN_PORT:-5050}"
PGADMIN_EMAIL="${PGADMIN_EMAIL:-admin@local.dev}"
PGADMIN_PASSWORD="${PGADMIN_PASSWORD:-admin}"

POSTGRES_CONTAINER="shiftwork-postgres"

err() {
  printf 'Error: %s\n' "$*" >&2
}

load_db_config() {
  if [[ -f "$BACKEND_ENV" ]]; then
    set -a
    # shellcheck disable=SC1090
    source "$BACKEND_ENV"
    set +a
  fi

  DB_NAME="${POSTGRES_DB:-shiftwork}"
  DB_PORT="${POSTGRES_PORT:-54322}"
  DB_USER="${SPRING_DATASOURCE_USERNAME:-postgres}"
  DB_PASSWORD="${SPRING_DATASOURCE_PASSWORD:-${POSTGRES_PASSWORD:-postgres}}"
}

check_docker() {
  if ! command -v docker >/dev/null 2>&1; then
    err "Docker CLI not found. Install Docker Desktop and try again."
    exit 1
  fi

  if ! docker info >/dev/null 2>&1; then
    err "Docker is installed, but the Docker daemon is not running. Start Docker Desktop and try again."
    exit 1
  fi

  if ! docker compose version >/dev/null 2>&1; then
    err "'docker compose' is not available. Update Docker Desktop or install the Compose plugin."
    exit 1
  fi
}

container_exists() {
  docker ps -a --filter "name=^/$1$" --format '{{.Names}}' | grep -qx "$1"
}

container_running() {
  docker ps --filter "name=^/$1$" --format '{{.Names}}' | grep -qx "$1"
}

ensure_postgres_running() {
  if container_running "$POSTGRES_CONTAINER"; then
    return 0
  fi

  printf 'Starting %s via Docker Compose...\n' "$POSTGRES_CONTAINER"
  if [[ -f "$BACKEND_ENV" ]]; then
    docker compose --env-file "$BACKEND_ENV" -f "$COMPOSE_FILE" up -d --wait
  else
    docker compose -f "$COMPOSE_FILE" up -d --wait
  fi
}

port_in_use() {
  local port="$1"
  if command -v lsof >/dev/null 2>&1; then
    lsof -nP -iTCP:"$port" -sTCP:LISTEN >/dev/null 2>&1
    return $?
  fi
  return 1
}

wait_for_pgadmin() {
  local url="http://localhost:$PGADMIN_PORT"
  printf 'Waiting for pgAdmin at %s' "$url"
  for _ in {1..45}; do
    if ! container_running "$PGADMIN_CONTAINER"; then
      printf '\n'
      err "pgAdmin container stopped unexpectedly. Check logs with: docker logs $PGADMIN_CONTAINER"
      exit 1
    fi
    if command -v curl >/dev/null 2>&1; then
      if curl -fsS -o /dev/null "$url" 2>/dev/null; then
        printf ' ready.\n'
        return 0
      fi
    fi
    printf '.'
    sleep 1
  done
  printf '\n'
  printf 'pgAdmin is still starting up. Refresh %s in a few seconds if it does not load immediately.\n' "$url"
}

open_browser() {
  local url="$1"
  case "$(uname -s)" in
    Darwin)
      open "$url" >/dev/null 2>&1 || true
      ;;
    Linux)
      if command -v xdg-open >/dev/null 2>&1; then
        xdg-open "$url" >/dev/null 2>&1 || true
      fi
      ;;
  esac
}

print_connection_info() {
  cat <<EOF

============================================================
  Shiftwork Database Browser UI (pgAdmin 4)
============================================================
  Browser URL : http://localhost:$PGADMIN_PORT
  pgAdmin Login:
    Email     : $PGADMIN_EMAIL
    Password  : $PGADMIN_PASSWORD

  Add New Server (first time only):
    General tab -> Name : Shiftwork Local
    Connection tab:
      Host name/address : host.docker.internal
      Port              : $DB_PORT
      Maintenance DB    : $DB_NAME
      Username          : $DB_USER
      Password          : $DB_PASSWORD

  Stop pgAdmin when done:
    ./scripts/db-ui.sh stop
============================================================

EOF
}

start_pgadmin() {
  check_docker
  load_db_config
  ensure_postgres_running

  if container_running "$PGADMIN_CONTAINER"; then
    local mapped_port
    mapped_port="$(docker port "$PGADMIN_CONTAINER" 80/tcp 2>/dev/null | head -n1 | awk -F: '{print $NF}')"
    if [[ -n "$mapped_port" ]]; then
      PGADMIN_PORT="$mapped_port"
    fi
    printf '%s is already running on port %s.\n' "$PGADMIN_CONTAINER" "$PGADMIN_PORT"
  else
    if container_exists "$PGADMIN_CONTAINER"; then
      docker rm -f "$PGADMIN_CONTAINER" >/dev/null
    fi

    if port_in_use "$PGADMIN_PORT"; then
      err "Port $PGADMIN_PORT is already in use. Re-run with a different port, e.g.: PGADMIN_PORT=5051 ./scripts/db-ui.sh"
      exit 1
    fi

    printf 'Starting %s (%s) on port %s...\n' "$PGADMIN_CONTAINER" "$PGADMIN_IMAGE" "$PGADMIN_PORT"
    docker run --rm -d \
      --name "$PGADMIN_CONTAINER" \
      --add-host=host.docker.internal:host-gateway \
      -p "$PGADMIN_PORT:80" \
      -e "PGADMIN_DEFAULT_EMAIL=$PGADMIN_EMAIL" \
      -e "PGADMIN_DEFAULT_PASSWORD=$PGADMIN_PASSWORD" \
      "$PGADMIN_IMAGE" >/dev/null

    wait_for_pgadmin
  fi

  print_connection_info
  open_browser "http://localhost:$PGADMIN_PORT"
}

stop_pgadmin() {
  check_docker
  if container_running "$PGADMIN_CONTAINER"; then
    docker stop "$PGADMIN_CONTAINER" >/dev/null
    printf 'Stopped %s.\n' "$PGADMIN_CONTAINER"
  elif container_exists "$PGADMIN_CONTAINER"; then
    docker rm -f "$PGADMIN_CONTAINER" >/dev/null
    printf 'Removed stopped %s container.\n' "$PGADMIN_CONTAINER"
  else
    printf '%s is not running.\n' "$PGADMIN_CONTAINER"
  fi
}

status_pgadmin() {
  check_docker
  if container_running "$POSTGRES_CONTAINER"; then
    printf '%s: running\n' "$POSTGRES_CONTAINER"
  else
    printf '%s: stopped\n' "$POSTGRES_CONTAINER"
  fi

  if container_running "$PGADMIN_CONTAINER"; then
    local mapped_port
    mapped_port="$(docker port "$PGADMIN_CONTAINER" 80/tcp 2>/dev/null | head -n1 | awk -F: '{print $NF}')"
    printf '%s: running (http://localhost:%s)\n' "$PGADMIN_CONTAINER" "${mapped_port:-$PGADMIN_PORT}"
  else
    printf '%s: stopped\n' "$PGADMIN_CONTAINER"
  fi
}

case "${1:-start}" in
  start)
    start_pgadmin
    ;;
  stop)
    stop_pgadmin
    ;;
  status)
    status_pgadmin
    ;;
  -h|--help|help)
    printf 'Usage: %s [start|stop|status]\n' "$(basename "$0")"
    ;;
  *)
    printf 'Usage: %s [start|stop|status]\n' "$(basename "$0")" >&2
    exit 2
    ;;
esac
