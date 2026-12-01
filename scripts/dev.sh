#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
RUN_DIR="$ROOT_DIR/.run"
mkdir -p "$RUN_DIR"

stop_service() {
  local name="$1"
  local pid_file="$RUN_DIR/$name.pid"
  if [[ -f "$pid_file" ]]; then
    local pid
    pid="$(cat "$pid_file")"
    if kill -0 "$pid" 2>/dev/null; then
      kill "$pid"
      for _ in {1..30}; do
        kill -0 "$pid" 2>/dev/null || break
        sleep 1
      done
      if kill -0 "$pid" 2>/dev/null; then
        kill -TERM -- "-$pid" 2>/dev/null || kill "$pid" 2>/dev/null || true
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
  stop_service ui
  stop_service backend
  stop_port 5173
  stop_port 8080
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
    printf 'UI dependencies are missing. Run npm --prefix ui ci first.\n' >&2
    exit 1
  fi

  docker compose --env-file "$ROOT_DIR/backend/.env" -f "$ROOT_DIR/docker-compose.yml" up -d --wait

  (
    cd "$ROOT_DIR/backend"
    set -a
    source .env
    set +a
    exec ./gradlew :control-plane:bootRun
  ) >>"$RUN_DIR/backend.log" 2>&1 &
  echo "$!" > "$RUN_DIR/backend.pid"

  (
    cd "$ROOT_DIR/ui"
    exec npm run dev -- --host localhost
  ) >>"$RUN_DIR/ui.log" 2>&1 &
  echo "$!" > "$RUN_DIR/ui.pid"

  printf 'Started Shiftwork UI and backend.\n'
  printf 'UI:      http://localhost:5173\n'
  printf 'Backend: http://localhost:8080\n'
  printf 'Logs:    %s/*.log\n' "$RUN_DIR"
}

case "${1:-restart}" in
  start)
    start_services
    ;;
  run)
    stop_services
    start_services
    trap 'stop_services' INT TERM
    wait "$(cat "$RUN_DIR/backend.pid")" "$(cat "$RUN_DIR/ui.pid")"
    ;;
  stop)
    stop_services
    printf 'Stopped Shiftwork UI and backend.\n'
    ;;
  restart)
    stop_services
    start_services
    ;;
  *)
    printf 'Usage: %s [start|run|stop|restart]\n' "$(basename "$0")" >&2
    exit 2
    ;;
esac
