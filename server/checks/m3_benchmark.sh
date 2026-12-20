#!/usr/bin/env bash
# Milestone 3 throughput benchmark: decision steps/s for a random policy on 1, 4 and 6 servers in
# /tick sprint mode, and 1 and 4 servers in /tick rate mode. Runs under caffeinate (no idle sleep),
# with a cool-down between runs. Results: runs/bench/m3_<timestamp>.json
# Usage: server/checks/m3_benchmark.sh [seconds_per_run] [cooldown_seconds]
set -euo pipefail

SECONDS_PER_RUN="${1:-60}"
COOLDOWN="${2:-30}"
HERE="$(cd "$(dirname "$0")/.." && pwd)"
ROOT="$(dirname "$HERE")"
OUT="$ROOT/runs/bench"
TMP="$(mktemp -d)"
mkdir -p "$OUT"
STAMP=$(date +%Y%m%d_%H%M%S)

run() { # servers speed_mode
  python3 -c 'import json,sys; c=json.load(open(sys.argv[1])); c["speed_mode"]=sys.argv[2]; json.dump(c, open(sys.argv[3],"w"))' \
    "$HERE/mod_config.json" "$2" "$TMP/config_$2.json"
  MOD_CONFIG="$TMP/config_$2.json" "$HERE/launch.sh" "$1" > /dev/null
  (cd "$ROOT/trainer" && .venv/bin/python random_rollout.py --servers "$1" --episodes 1000000 \
      --seconds "$SECONDS_PER_RUN" --warmup-steps 300 --json "$TMP/result_$1_$2.json" > /dev/null)
  "$HERE/stop.sh" > /dev/null
  echo "$1 servers, $2: $(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["decision_steps_per_s"])' "$TMP/result_$1_$2.json") decision steps/s"
  sleep "$COOLDOWN"
}

export -f run
caffeinate -i bash -c "
  set -euo pipefail
  HERE='$HERE' ROOT='$ROOT' TMP='$TMP' SECONDS_PER_RUN='$SECONDS_PER_RUN' COOLDOWN='$COOLDOWN'
  export HERE ROOT TMP SECONDS_PER_RUN COOLDOWN
  run 1 sprint; run 1 rate; run 4 sprint; run 4 rate; run 6 sprint
"
python3 - "$TMP" "$OUT/m3_$STAMP.json" <<'PY'
import glob, json, os, sys
tmp, out = sys.argv[1], sys.argv[2]
results = [json.load(open(f)) | {"speed_mode": os.path.basename(f).split("_")[2].removesuffix(".json")}
           for f in sorted(glob.glob(os.path.join(tmp, "result_*.json")))]
json.dump(results, open(out, "w"), indent=2)
print("wrote", out)
PY
