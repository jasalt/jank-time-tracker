#!/usr/bin/env bash
# Run the jank repro, its control and the plain clang-repl repro; print exit
# statuses. Env: JANK (default: jank), CLANG_REPL (default: clang-repl).
cd "$(dirname "$0")"
JANK=${JANK:-jank}
CLANG_REPL=${CLANG_REPL:-clang-repl}
for ns in repro control; do
  "$JANK" -I src --module-path src run-main "$ns"
  echo "$ns exit status: $?"
done
"$CLANG_REPL" < clang-repl.cpp > /dev/null 2>&1
echo "clang-repl exit status: $?"
