#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
RUN_DIR="$ROOT_DIR/.run"
mkdir -p "$RUN_DIR"

# Ensure common macOS tool locations are on PATH even in non-login shells.
for dir in /Applications/Docker.app/Contents/Resources/bin /usr/local/bin /opt/homebrew/bin; do
  if [[ -d "$dir" && ":$PATH:" != *":$dir:"* ]]; then
    PATH="$dir:$PATH"
  fi
done
export PATH

DOCKER_START_TIMEOUT="${DOCKER_START_TIMEOUT:-120}"
BACKEND_START_TIMEOUT="${BACKEND_START_TIMEOUT:-120}"
UI_START_TIMEOUT="${UI_START_TIMEOUT:-60}"

is_docker_running() {
  docker info >/dev/null 2>&1
}

ensure_docker_running() {
  if ! command -v docker >/dev/null 2>&1; then
    printf 'Docker CLI not found. Install Docker Desktop and try again.\n' >&2
    exit 1
  fi

  if is_docker_running; then
    printf 'Docker daemon is already running.\n'
  else
    local os_name
    os_name="$(uname -s)"
    case "$os_name" in
      Darwin)
        local ctx
        ctx="$(docker context show 2>/dev/null || printf 'default')"
        if [[ "$ctx" == "colima" ]] && command -v colima >/dev/null 2>&1; then
          printf 'Docker daemon is not running. Starting Colima...\n'
          colima start
        elif [[ "$ctx" == *orbstack* ]] && [[ -d "/Applications/OrbStack.app" ]]; then
          printf 'Docker daemon is not running. Starting OrbStack...\n'
          open -g -a OrbStack
        else
          printf 'Docker daemon is not running. Starting Docker Desktop...\n'
          if ! docker desktop version >/dev/null 2>&1 || ! docker desktop start --detach >/dev/null 2>&1; then
            if ! open -g -a Docker >/dev/null 2>&1; then
              printf 'Failed to launch Docker Desktop. Open Docker.app manually and try again.\n' >&2
              exit 1
            fi
          fi
        fi
        ;;
      Linux)
        printf 'Docker daemon is not running. Attempting to start Docker service...\n'
        if command -v systemctl >/dev/null 2>&1; then
          if ! systemctl start docker >/dev/null 2>&1 && ! sudo -n systemctl start docker >/dev/null 2>&1; then
            printf 'Could not start Docker automatically. Run "sudo systemctl start docker" and try again.\n' >&2
            exit 1
          fi
        else
          printf 'Docker daemon is not running and systemctl is unavailable. Start Docker manually and try again.\n' >&2
          exit 1
        fi
        ;;
      *)
        printf 'Docker daemon is not running. Start Docker manually and try again.\n' >&2
        exit 1
        ;;
    esac

    printf 'Waiting for Docker daemon to become ready'
    local waited=0
    while ! is_docker_running; do
      if (( waited >= DOCKER_START_TIMEOUT )); then
        printf '\nTimed out after %ss waiting for Docker daemon.\n' "$DOCKER_START_TIMEOUT" >&2
        exit 1
      fi
      printf '.'
      sleep 1
      ((waited += 1))
    done
    printf ' ready.\n'
  fi

  if ! docker compose version >/dev/null 2>&1; then
    printf '"docker compose" is not available. Update Docker Desktop or install the Compose plugin.\n' >&2
    exit 1
  fi
}

stop_service() {
  local name="$1"
  local pid_file="$RUN_DIR/$name.pid"
  if [[ -f "$pid_file" ]]; then
    local pid
    pid="$(cat "$pid_file")"
    if [[ -n "$pid" ]] && kill -0 "$pid" 2>/dev/null; then
      kill "$pid" 2>/dev/null || true
      for _ in {1..15}; do
        kill -0 "$pid" 2>/dev/null || break
        sleep 1
      done
      if kill -0 "$pid" 2>/dev/null; then
        kill -TERM -- "-$pid" 2>/dev/null || true
        sleep 1
      fi
      if kill -0 "$pid" 2>/dev/null; then
        kill -KILL "$pid" 2>/dev/null || true
      fi
    fi
    rm -f "$pid_file"
  fi
}

stop_port() {
  local port="$1"
  local pids
  pids="$(lsof -tiTCP:"$port" -sTCP:LISTEN 2>/dev/null || true)"
  if [[ -n "$pids" ]]; then
    kill $pids 2>/dev/null || true
    for _ in {1..15}; do
      pids="$(lsof -tiTCP:"$port" -sTCP:LISTEN 2>/dev/null || true)"
      [[ -z "$pids" ]] && break
      sleep 1
    done
    if [[ -n "$pids" ]]; then
      kill -KILL $pids 2>/dev/null || true
    fi
  fi
}

stop_services() {
  stop_port 5173
  stop_port 8080
  stop_service ui
  stop_service backend
}

is_url_ready() {
  local url="$1"
  local port="$2"
  if command -v curl >/dev/null 2>&1; then
    curl -fsS -o /dev/null "$url" 2>/dev/null
  else
    lsof -nP -iTCP:"$port" -sTCP:LISTEN >/dev/null 2>&1
  fi
}

wait_for_service() {
  local label="$1"
  local pid="$2"
  local url="$3"
  local port="$4"
  local log_file="$5"
  local timeout="$6"

  printf 'Waiting for %s at %s' "$label" "$url"
  local waited=0
  while ! is_url_ready "$url" "$port"; do
    if ! kill -0 "$pid" 2>/dev/null; then
      printf '\n%s exited unexpectedly before becoming ready. Recent logs (%s):\n' "$label" "$log_file" >&2
      tail -n 40 "$log_file" >&2 || true
      return 1
    fi
    if (( waited >= timeout )); then
      printf '\nTimed out after %ss waiting for %s. Recent logs (%s):\n' "$timeout" "$label" "$log_file" >&2
      tail -n 40 "$log_file" >&2 || true
      return 1
    fi
    printf '.'
    sleep 1
    waited=$((waited + 1))
  done
  printf ' ready.\n'
}

spawn_detached() {
  local log_file="$1"
  shift
  if command -v setsid >/dev/null 2>&1; then
    nohup setsid "$@" </dev/null >"$log_file" 2>&1 &
  elif command -v python3 >/dev/null 2>&1; then
    nohup python3 -c 'import os, sys; os.setsid(); os.execvp(sys.argv[1], sys.argv[1:])' "$@" </dev/null >"$log_file" 2>&1 &
  else
    nohup "$@" </dev/null >"$log_file" 2>&1 &
  fi
}

start_services() {
  if [[ ! -f "$ROOT_DIR/backend/.env" ]]; then
    printf 'Missing backend/.env. Copy backend/.env.example and configure it first.\n' >&2
    exit 1
  fi
  if [[ ! -f "$ROOT_DIR/ui/.env.local" ]]; then
    printf 'Missing ui/.env.local. Copy ui/.env.example and configure it first.\n' >&2
    exit 1
  fi

  if [[ ! -x "$ROOT_DIR/ui/node_modules/.bin/vite" ]]; then
    printf 'UI dependencies missing. Installing via npm --prefix ui ci...\n'
    npm --prefix "$ROOT_DIR/ui" ci
  fi

  ensure_docker_running

  printf 'Ensuring Postgres container is up...\n'
  docker compose --env-file "$ROOT_DIR/backend/.env" -f "$ROOT_DIR/docker-compose.yml" up -d --wait

  local backend_pid=""
  if is_url_ready "http://localhost:8080/api/health" 8080; then
    printf 'Backend is already running on http://localhost:8080.\n'
  else
    stop_port 8080
    stop_service backend
    spawn_detached "$RUN_DIR/backend.log" \
      bash -c 'cd "$1" && set -a && source .env && set +a && exec ./gradlew :control-plane:bootRun' _ "$ROOT_DIR/backend"
    backend_pid="$!"
    echo "$backend_pid" > "$RUN_DIR/backend.pid"
  fi

  local ui_pid=""
  if is_url_ready "http://localhost:5173" 5173; then
    printf 'UI is already running on http://localhost:5173.\n'
  else
    stop_port 5173
    stop_service ui
    spawn_detached "$RUN_DIR/ui.log" \
      bash -c 'cd "$1" && exec npm run dev -- --host localhost' _ "$ROOT_DIR/ui"
    ui_pid="$!"
    echo "$ui_pid" > "$RUN_DIR/ui.pid"
  fi

  if [[ -n "$backend_pid" ]]; then
    if ! wait_for_service "backend" "$backend_pid" "http://localhost:8080/api/health" 8080 "$RUN_DIR/backend.log" "$BACKEND_START_TIMEOUT"; then
      [[ -n "$ui_pid" ]] && { stop_port 5173; stop_service ui; }
      stop_port 8080
      stop_service backend
      exit 1
    fi
  fi
  if [[ -n "$ui_pid" ]]; then
    if ! wait_for_service "UI" "$ui_pid" "http://localhost:5173" 5173 "$RUN_DIR/ui.log" "$UI_START_TIMEOUT"; then
      stop_port 5173
      stop_service ui
      [[ -n "$backend_pid" ]] && { stop_port 8080; stop_service backend; }
      exit 1
    fi
  fi

  printf 'Shiftwork is live.\n'
  printf 'UI:      http://localhost:5173\n'
  printf 'Backend: http://localhost:8080\n'
  printf 'Logs:    %s/*.log\n' "$RUN_DIR"
}

print_status() {
  if is_docker_running; then
    printf 'Docker:   running\n'
  else
    printf 'Docker:   stopped\n'
  fi

  if is_url_ready "http://localhost:8080/api/health" 8080; then
    printf 'Backend:  running (http://localhost:8080)\n'
  else
    printf 'Backend:  stopped\n'
  fi

  if is_url_ready "http://localhost:5173" 5173; then
    printf 'UI:       running (http://localhost:5173)\n'
  else
    printf 'UI:       stopped\n'
  fi
}

case "${1:-restart}" in
  start)
    start_services
    ;;
  run)
    stop_services
    start_services
    trap 'stop_services' INT TERM
    pids=()
    for name in backend ui; do
      if [[ -f "$RUN_DIR/$name.pid" ]]; then
        pid="$(cat "$RUN_DIR/$name.pid")"
        [[ -n "$pid" ]] && pids+=("$pid")
      fi
    done
    if (( ${#pids[@]} > 0 )); then
      wait "${pids[@]}"
    fi
    ;;
  stop)
    stop_services
    printf 'Stopped Shiftwork UI and backend.\n'
    ;;
  restart)
    stop_services
    start_services
    ;;
  status)
    print_status
    ;;
  *)
    printf 'Usage: %s [start|run|stop|restart|status]\n' "$(basename "$0")" >&2
    exit 2
    ;;
esac
