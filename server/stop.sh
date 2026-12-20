#!/usr/bin/env bash
# Stops every running instance under server/instances/ (RCON "stop", then SIGTERM, then SIGKILL).
set -uo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
source "$HERE/config.env"

for PIDFILE in "$HERE"/instances/*/server.pid; do
  [[ -f "$PIDFILE" ]] || continue
  INST="$(dirname "$PIDFILE")"; i="$(basename "$INST")"; PID="$(cat "$PIDFILE")"
  if ! kill -0 "$PID" 2>/dev/null; then rm -f "$PIDFILE"; continue; fi
  python3 "$HERE/rcon.py" --port $((RCON_PORT_BASE + i)) --password "$RCON_PASSWORD" stop >/dev/null 2>&1 \
    || kill -TERM "$PID" 2>/dev/null
  for _ in $(seq 60); do kill -0 "$PID" 2>/dev/null || break; sleep 0.5; done
  if kill -0 "$PID" 2>/dev/null; then kill -TERM "$PID"; sleep 5; kill -KILL "$PID" 2>/dev/null; fi
  rm -f "$PIDFILE"
  echo "instance $i stopped"
done
