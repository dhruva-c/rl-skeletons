#!/usr/bin/env bash
# Builds server/template/: Fabric server at the pinned versions + Fabric API + Carpet + our mod.
# Versions come from mod/gradle.properties (single source of truth).
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(dirname "$HERE")"
TEMPLATE="$HERE/template"
source "$HERE/config.env"

prop() { grep -E "^$1=" "$ROOT/mod/gradle.properties" | cut -d= -f2-; }
MC=$(prop minecraft_version)
LOADER=$(prop loader_version)
INSTALLER=$(prop fabric_installer_version)
FAPI=$(prop fabric_api_version)
CARPET_VERSION=$(prop carpet_version)
CARPET_JAR=$(prop carpet_jar)
CARPET_SHA1=$(prop carpet_sha1)
MOD_VERSION=$(prop version)

fetch() { # url dest [sha1]
  echo "  downloading $(basename "$2")"
  curl -fsSL -o "$2.part" "$1"
  if [[ -n "${3:-}" ]]; then
    local got; got=$(shasum -a 1 "$2.part" | cut -d' ' -f1)
    [[ "$got" == "$3" ]] || { echo "sha1 mismatch for $2: $got != $3" >&2; exit 1; }
  fi
  mv "$2.part" "$2"
}

echo "Minecraft $MC, Loader $LOADER, Fabric API $FAPI, Carpet $CARPET_VERSION"
rm -rf "$TEMPLATE"
mkdir -p "$TEMPLATE/mods"
cd "$TEMPLATE"

# Vanilla server jar (sha1-checked against Mojang's manifest), used by the Fabric launcher.
VERSION_URL=$(curl -fsSL https://piston-meta.mojang.com/mc/game/version_manifest_v2.json \
  | python3 -c "import json,sys; print(next(v['url'] for v in json.load(sys.stdin)['versions'] if v['id']=='$MC'))")
read -r SERVER_URL SERVER_SHA1 < <(curl -fsSL "$VERSION_URL" \
  | python3 -c "import json,sys; s=json.load(sys.stdin)['downloads']['server']; print(s['url'], s['sha1'])")
fetch "$SERVER_URL" server.jar "$SERVER_SHA1"
fetch "https://meta.fabricmc.net/v2/versions/loader/$MC/$LOADER/$INSTALLER/server/jar" fabric-server-launch.jar
echo "serverJar=server.jar" > fabric-server-launcher.properties

# Mods. Fabric API's maven path needs '+' URL-encoded.
FAPI_ENC=${FAPI//+/%2B}
fetch "https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/$FAPI_ENC/fabric-api-$FAPI_ENC.jar" "mods/fabric-api-$FAPI.jar"
fetch "https://api.modrinth.com/maven/maven/modrinth/carpet/$CARPET_VERSION/carpet-$CARPET_VERSION.jar" "mods/$CARPET_JAR" "$CARPET_SHA1"

echo "  building mod"
(cd "$ROOT/mod" && ./gradlew build -q)
cp "$ROOT/mod/build/libs/rlskeletons-$MOD_VERSION.jar" mods/

# Mojang EULA accepted by Dhruva (2026-12-19).
echo "eula=true" > eula.txt

# Training-server properties. launch.sh fills in the per-instance ports.
cat > server.properties <<PROPS
online-mode=false
enforce-secure-profile=false
server-ip=127.0.0.1
server-port=GAME_PORT
enable-rcon=true
rcon.port=RCON_PORT
rcon.password=$RCON_PASSWORD
broadcast-rcon-to-ops=false
level-type=minecraft\:flat
# the_void biome: no natural mob spawns, so no stray mobs ever appear in the arena.
generator-settings={"layers":[{"block":"minecraft:bedrock","height":1},{"block":"minecraft:dirt","height":2},{"block":"minecraft:grass_block","height":1}],"biome":"minecraft:the_void","structure_overrides":[]}
generate-structures=false
difficulty=$DIFFICULTY
view-distance=$VIEW_DISTANCE
simulation-distance=$SIMULATION_DISTANCE
max-tick-time=-1
pause-when-empty-seconds=0
sync-chunk-writes=false
spawn-protection=0
max-players=4
log-ips=false
motd=rl-skeletons training server
PROPS

# Warm-up run: lets the Fabric launcher download libraries and remap once, so instances don't each do it.
echo "  warm-up start (downloads libraries; generates nothing we keep)"
cp server.properties server.properties.tmpl
java -jar fabric-server-launch.jar --initSettings nogui > warmup.log 2>&1 < /dev/null || { tail -40 warmup.log; exit 1; }
mv server.properties.tmpl server.properties
rm -rf world logs warmup.log
echo "Template ready: $TEMPLATE"
