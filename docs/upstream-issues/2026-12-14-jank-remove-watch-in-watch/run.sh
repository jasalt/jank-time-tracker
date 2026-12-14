#!/usr/bin/env bash
# Run the programs with a timeout; exit status 124 means it hung.
# Env: JANK (default: jank), TIMEOUT (seconds, default: 60).
cd "$(dirname "$0")"
JANK=${JANK:-jank}
for ns in repro add control; do
  timeout "${TIMEOUT:-60}" "$JANK" --module-path src run-main "$ns"
  echo "$ns exit status: $?"
done
