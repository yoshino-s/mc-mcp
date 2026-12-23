#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")" && pwd)"
DIST_DIR="$ROOT_DIR/dist"
MOD_VERSION="${1:-${MOD_VERSION:-}}"

GRADLE_ARGS=(--no-daemon)
if [[ -n "$MOD_VERSION" ]]; then
    GRADLE_ARGS+=("-Pmod_version=${MOD_VERSION}")
fi

echo "==> Running core unit tests..."
"$ROOT_DIR/gradlew" -p "$ROOT_DIR/core" test "${GRADLE_ARGS[@]}"

PROJECTS=(
    "mc12111:MC 1.21.11 (Fabric + NeoForge):fabric neoforge"
    "mc1218:MC 1.21.8 (Fabric + NeoForge):fabric neoforge"
    "mc1214:MC 1.21.4 (Fabric + NeoForge):fabric neoforge"
    "mc121:MC 1.21.1 (Fabric + NeoForge):fabric neoforge"
    "mc1204:MC 1.20.4 (Fabric + Forge + NeoForge):fabric forge neoforge"
    "mc120:MC 1.20.1 (Fabric + Forge):fabric forge"
    "mc119:MC 1.19.2 (Fabric + Forge):fabric forge"
    "mc118:MC 1.18.2 (Fabric + Forge):fabric forge"
)

# Optional filter via PROJECTS_FILTER="mc121 mc120"
for entry in "${PROJECTS[@]}"; do
    IFS=':' read -r proj label loaders <<< "$entry"
    if [[ -n "${PROJECTS_FILTER:-}" ]] && [[ " ${PROJECTS_FILTER} " != *" ${proj} "* ]]; then
        continue
    fi
    echo "==> Building ${label}..."
    rm -rf "${GRADLE_USER_HOME:-$HOME/.gradle}/caches/fabric-loom/minecraftMaven/loom/mappings"
    "$ROOT_DIR/gradlew" -p "$ROOT_DIR/${proj}" remapJar "${GRADLE_ARGS[@]}"
done

mkdir -p "$DIST_DIR"
rm -f "$DIST_DIR"/*.jar

copy_release_jar() {
    local dir="$1"
    for f in "$dir"/mc-mcp-bridge-*.jar; do
        [[ -e "$f" ]] || continue
        case "$f" in
            *-sources.jar|*-dev.jar|*-dev-shadow.jar) continue ;;
            *) cp -v "$f" "$DIST_DIR/" ;;
        esac
    done
}

for entry in "${PROJECTS[@]}"; do
    IFS=':' read -r proj label loaders <<< "$entry"
    if [[ -n "${PROJECTS_FILTER:-}" ]] && [[ " ${PROJECTS_FILTER} " != *" ${proj} "* ]]; then
        continue
    fi
    for loader in $loaders; do
        copy_release_jar "$ROOT_DIR/${proj}/${loader}/build/libs"
    done
done

echo "==> Done! Release JARs in $DIST_DIR:"
ls -lh "$DIST_DIR"
