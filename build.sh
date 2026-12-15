#!/usr/bin/env bash
# AOT-compile the command line (target/jktt) and the desktop tracker
# (target/jktt-qt).
#   ./build.sh                  both
#   ./build.sh cli | qt         one
#   ./build.sh gui-dev          run interactive Qt fixtures with nREPL (JIT)
#   ./build.sh smoke            the desktop smoke test (target/jktt-qt-smoke)
#   ./build.sh kimai-gui        the desktop Kimai test (target/jktt-qt-kimai)
# Run inside `devenv shell` (see devenv.nix), or see tools/jank-env.sh for the
# legacy system-library setup.
# Env: JANK (jank executable, default: jank on PATH), OPT (default: 2),
#      CLJN_QT (cljn-qt checkout, default: ../cljn-qt)
set -euo pipefail
cd "$(dirname "$0")"
source tools/jank-env.sh

OPT=${OPT:-2}
CLJN_QT=${CLJN_QT:-../cljn-qt}
what=${1:-all}

if [[ $what != cli && ! -f $CLJN_QT/src/cljn_qt/core.jank ]]; then
  echo "Cannot find cljn-qt at $CLJN_QT. Set CLJN_QT to its checkout." >&2
  exit 1
fi

# jank caches each compiled module by its .jank source, so a change to a header
# it includes would go unnoticed: drop the cache when a header is newer.
if [[ $what != cli && -d target/_cache && -n $(find src "$CLJN_QT/src" -name '*.hpp' -newer target/_cache) ]]; then
  rm -rf target/_cache
fi

qt_build() { # qt_build NAMESPACE NAME MODULE-PATH
  "$JANK" -O"$OPT" "${qt_flags[@]}" "${curl_flags[@]}" -I src -I "$CLJN_QT/src" \
    --module-path "$CLJN_QT/src:$3" \
    compile "$1" --name "$2"
  echo "built target/$2"
}

if [[ $what == smoke-dev ]]; then
  mkdir -p target/screenshots
  export QT_QPA_PLATFORM=offscreen
  exec "$JANK" "${qt_flags[@]}" "${curl_flags[@]}" -I src -I "$CLJN_QT/src" \
    --module-path "$CLJN_QT/src:src:test" run-main jktt.smoke-dev -- "${@:2}"
fi

if [[ $what == gui-dev ]]; then
  case ${QT_QPA_PLATFORM:-auto} in
    auto|wayland*)
      if [[ -z ${WAYLAND_DISPLAY:-} && -z ${WAYLAND_SOCKET:-} && -z ${DISPLAY:-} ]]; then
        echo 'No display in this shell. Run gui-dev inside a graphical session (use waypipe ssh for Lima).' >&2
        exit 1
      fi ;;
  esac
  echo 'Starting the fixture window and local nREPL (first JIT startup may take a moment)…' >&2
  exec "$JANK" "${qt_flags[@]}" "${curl_flags[@]}" -I src -I "$CLJN_QT/src" \
    --module-path "$CLJN_QT/src:src:test" \
    run-main jktt.gui-dev
fi

if [[ $what == all || $what == cli ]]; then
  "$JANK" -O"$OPT" "${curl_flags[@]}" -I src \
    --module-path src compile jktt.cli --name jktt
  echo "built target/jktt"
fi

if [[ $what == all || $what == qt ]]; then
  qt_build jktt.qt jktt-qt src
fi

if [[ $what == smoke ]]; then
  qt_build jktt.qt-smoke-test jktt-qt-smoke src:test
fi

if [[ $what == kimai-gui ]]; then
  qt_build jktt.qt-kimai-test jktt-qt-kimai src:test
fi
