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

echo "==> Building MC 1.21.1 (Fabric + NeoForge)..."
"$ROOT_DIR/gradlew" -p "$ROOT_DIR/mc121" build "${GRADLE_ARGS[@]}"

echo "==> Building MC 1.20.1 (Fabric + Forge)..."
"$ROOT_DIR/gradlew" -p "$ROOT_DIR/mc120" build "${GRADLE_ARGS[@]}"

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

copy_release_jar "$ROOT_DIR/mc121/fabric/build/libs"
copy_release_jar "$ROOT_DIR/mc121/neoforge/build/libs"
copy_release_jar "$ROOT_DIR/mc120/fabric/build/libs"
copy_release_jar "$ROOT_DIR/mc120/forge/build/libs"

echo "==> Done! Release JARs in $DIST_DIR:"
ls -lh "$DIST_DIR"
