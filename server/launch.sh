#!/usr/bin/env bash
# Usage: server/launch.sh N
# Recreates server/instances/0..N-1 from server/template/ with unique ports and starts each headless.
# Mod config: MOD_CONFIG (default server/mod_config.json) is copied to each instance's
# config/rlskeletons.json with that instance's bridge_port filled in.
set -euo pipefail

N="${1:?usage: launch.sh N}"
HERE="$(cd "$(dirname "$0")" && pwd)"
source "$HERE/config.env"
MOD_CONFIG="${MOD_CONFIG:-$HERE/mod_config.json}"
[[ -d "$HERE/template" ]] || { echo "No template; run server/setup.sh first." >&2; exit 1; }
mkdir -p "$HERE/instances"

for ((i = 0; i < N; i++)); do
  INST="$HERE/instances/$i"
  if [[ -f "$INST/server.pid" ]] && kill -0 "$(cat "$INST/server.pid")" 2>/dev/null; then
    echo "instance $i already running (pid $(cat "$INST/server.pid")); run server/stop.sh first" >&2
    exit 1
  fi
  rm -rf "$INST"
  cp -Rc "$HERE/template" "$INST"   # -c: APFS clone, near-free copy
  GAME_PORT=$((GAME_PORT_BASE + i))
  RCON_PORT=$((RCON_PORT_BASE + i))
  BRIDGE_PORT=$((BRIDGE_PORT_BASE + i))
  sed -i '' -e "s/GAME_PORT/$GAME_PORT/" -e "s/RCON_PORT/$RCON_PORT/" "$INST/server.properties"
  mkdir -p "$INST/config"
  python3 -c 'import json,sys; c=json.load(open(sys.argv[1])); c["bridge_port"]=int(sys.argv[2]); json.dump(c, open(sys.argv[3],"w"), indent=2)' \
    "$MOD_CONFIG" "$BRIDGE_PORT" "$INST/config/rlskeletons.json"
  (cd "$INST" && { nohup java "-Xms$JVM_MEMORY" "-Xmx$JVM_MEMORY" -jar fabric-server-launch.jar nogui \
      > console.log 2>&1 < /dev/null & echo $! > server.pid; })
  echo "instance $i: pid $(cat "$INST/server.pid"), game $GAME_PORT, rcon $RCON_PORT, bridge $BRIDGE_PORT"
done
