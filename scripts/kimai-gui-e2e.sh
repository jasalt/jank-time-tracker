#!/usr/bin/env bash
# Runs KIMAI-TESTING.md's interactive scenarios through jktt-qt against a
# local Kimai fixture, headless, saving screenshots and results to OUT_DIR.
#
# Usage: KIMAI_TOKEN_FILE=FILE scripts/kimai-gui-e2e.sh OUT_DIR
#
# Environment: KIMAI_URL (default http://127.0.0.1:8001). Expects the fixture
# project and activity to be the first in Kimai's lists. Only entries this run
# creates are stopped or deleted; the completed first one stays as evidence.
set -euo pipefail
out=${1:?usage: KIMAI_TOKEN_FILE=FILE kimai-gui-e2e.sh OUT_DIR}
url=${KIMAI_URL:-http://127.0.0.1:8001}
token=$(<"${KIMAI_TOKEN_FILE:?KIMAI_TOKEN_FILE must name a file holding the API token}")
root=$(cd "$(dirname "$0")/.." && pwd)

"$root/build.sh" cli
"$root/build.sh" kimai-gui
mkdir -p "$out"
out=$(cd "$out" && pwd)
config_home=$(mktemp -d)
trap 'rm -rf "$config_home"' EXIT
export XDG_CONFIG_HOME=$config_home HOME=$config_home
unset GTT_PROVIDER GTT_SERVER_URL GTT_API_KEY GTT_USER_ID GTT_WORKSPACE_ID GTT_WORKSPACE_NAME

"$root/target/jktt" configure --provider kimai --server-url "$url" --api-key "$token" >/dev/null
QT_QPA_PLATFORM=${QT_QPA_PLATFORM:-offscreen} "$root/target/jktt-qt-kimai" "$out" 2>&1 \
  | sed "s/$token/<redacted>/g" | tee "$out/gui-results.txt"
