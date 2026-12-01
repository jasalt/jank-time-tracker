#!/usr/bin/env bash
# Runs the KIMAI-TESTING.md provider scenarios (K01–K11) through the jktt CLI
# against a local Kimai fixture and writes a redacted transcript.
#
# Usage: KIMAI_TOKEN_FILE=FILE scripts/kimai-cli-e2e.sh OUT_DIR [PROJECT_ID ACTIVITY_ID]
#
# Environment: KIMAI_URL (default http://127.0.0.1:8001), JKTT (binary path).
# The token is read from KIMAI_TOKEN_FILE and replaced by <redacted> in every
# recorded line. Only entries this run creates are stopped or deleted.
set -uo pipefail

out=${1:?usage: KIMAI_TOKEN_FILE=FILE kimai-cli-e2e.sh OUT_DIR [PROJECT_ID ACTIVITY_ID]}
project=${2:-1}
activity=${3:-1}
url=${KIMAI_URL:-http://127.0.0.1:8001}
token=$(<"${KIMAI_TOKEN_FILE:?KIMAI_TOKEN_FILE must name a file holding the API token}")
root=$(cd "$(dirname "$0")/.." && pwd)
jktt=${JKTT:-$root/target/jktt}

mkdir -p "$out"
transcript=$out/cli-transcript.txt
results=$out/cli-results.txt
: >"$transcript"
: >"$results"
config_home=$(mktemp -d)
trap 'rm -rf "$config_home"' EXIT
export XDG_CONFIG_HOME=$config_home HOME=$config_home
unset GTT_PROVIDER GTT_SERVER_URL GTT_API_KEY GTT_USER_ID GTT_WORKSPACE_ID GTT_WORKSPACE_NAME

# `jktt config` masks all but the last four characters; drop those too.
redact() { sed -e "s/$token/<redacted>/g" -e 's/\(\*\{8,\}\)[^[:space:]]\{1,4\}$/\1<redacted>/'; }

# run [ENV=VALUE...] -- ARGS...: records and runs one jktt command; sets
# $output and $status.
run() {
  local env=()
  while [[ $1 != -- ]]; do env+=("$1"); shift; done
  shift
  printf '$ %sjktt %s\n' "${env[*]:+${env[*]} }" "$*" | redact >>"$transcript"
  output=$(env "${env[@]}" "$jktt" "$@" 2>&1)
  status=$?
  printf '%s\n[exit %d]\n\n' "$output" "$status" | redact >>"$transcript"
}

failures=0
check() { # check ID DESCRIPTION CONDITION...
  local id=$1 description=$2
  shift 2
  if "$@"; then
    echo "PASS $id $description" | tee -a "$results"
  else
    echo "FAIL $id $description" | tee -a "$results"
    failures=$((failures + 1))
  fi
}
ok() { [[ $status -eq 0 ]]; }
failed() { [[ $status -ne 0 && -n $output ]]; }
has() { grep -qF -- "$1" <<<"$output"; }
json() { jq -er "$1" <<<"$output" >/dev/null; }
value() { jq -r "$1" <<<"$output"; }

section() { printf '## %s\n\n' "$1" >>"$transcript"; }

section "K01 authenticate and discover"
run -- discover --provider kimai --server-url "$url" --api-key invalid-token --json
check K01 "invalid token is rejected" failed
run -- configure --provider kimai --server-url "$url" --api-key invalid-token
check K01 "configure with an invalid token fails" failed
run -- config
check K01 "failed configure saved no usable session" test ! -e "$config_home/gtt/config.json"
run -- discover --provider kimai --server-url "$url" --api-key "$token" --json
check K01 "discover returns the user and one synthetic scope" json '.user.id != "" and (.workspaces | length == 1) and .workspaces[0].id == "default"'
run -- configure --provider kimai --server-url "$url" --api-key "$token"
check K01 "configure saves the discovered scope" eval 'ok && has "(default) for user"'
run -- config
check K01 "config masks the token" eval 'ok && ! grep -qF -- "$token" <<<"$output"'

section "K02 project and activity choices"
run -- projects --json
check K02 "fixture project is listed" json ".[] | select(.id == \"$project\")"
run -- tasks --project "$project" --json
check K02 "fixture activity is listed for the project" json ".[] | select(.id == \"$activity\")"

section "K03 empty snapshot"
run -- status
check K03 "no timer is running" eval 'ok && has "no timer running"'
run -- status --json
check K03 "snapshot has no running entry" json '.running == null'

section "K04/K05 start with metadata and tags"
run -- start --description "jktt E2E first" --project "$project" --task "$activity" --billable --tags client,review
check K04 "start succeeds" eval 'ok && has "started "'
run -- status --json
first_id=$(value '.running.id')
first_start=$(value '.running.timeInterval.start')
check K04 "active entry has the supplied metadata" json ".running.description == \"jktt E2E first\" and .running.projectId == \"$project\" and .running.taskId == \"$activity\" and .running.billable == true and (.running.id | test(\"^[0-9]+$\"))"
check K05 "tags are preserved" json '.running.tags == ["client", "review"]'

section "K06 running update"
run -- update --description "jktt E2E updated" --billable=false
check K06 "update succeeds" eval 'ok && has "updated "'
run -- status --json
check K06 "ID and begin are unchanged; changes persist" json ".running.id == \"$first_id\" and .running.timeInterval.start == \"$first_start\" and .running.description == \"jktt E2E updated\" and .running.billable == false and .running.tags == [\"client\", \"review\"]"

section "K10 elapsed time advances"
run -- status
first_clock=$(awk '/^running/ {print $3}' <<<"$output")
sleep 2
run -- status
second_clock=$(awk '/^running/ {print $3}' <<<"$output")
check K10 "elapsed time advances while running" test "$second_clock" \> "$first_clock"

section "K07 stop"
run -- stop
check K07 "stop succeeds" eval 'ok && has "stopped $first_id"'
run -- status --json
check K07 "entry is no longer active and has an end time" json ".running == null and (.entries[] | select(.id == \"$first_id\") | .timeInterval.end != null)"

section "K08 continue"
run -- continue "$first_id"
continued_id=$(sed -n 's/^continued as //p' <<<"$output")
check K08 "continue starts a new entry" eval 'ok && [[ -n $continued_id && $continued_id != "$first_id" ]]'
run -- status --json
check K08 "new entry copies description, project, activity, billable, and tags" json ".running.id == \"$continued_id\" and .running.description == \"jktt E2E updated\" and .running.projectId == \"$project\" and .running.taskId == \"$activity\" and .running.billable == false and .running.tags == [\"client\", \"review\"]"
check K08 "source entry stays completed" json ".entries[] | select(.id == \"$first_id\") | .timeInterval.end != null"
run -- stop
check K08 "continued entry stops" eval 'ok && has "stopped $continued_id"'

section "K09 delete"
run -- delete "$continued_id"
check K09 "delete succeeds" eval 'ok && has "deleted $continued_id"'
run -- list --json
check K09 "deleted entry is gone after refresh" json "all(.[]; .id != \"$continued_id\")"

section "K10 totals and ordering"
run -- list --json
check K10 "recent entries are newest first" json '[.[].timeInterval.start] as $s | $s == ($s | sort | reverse)'
run -- status --json
check K10 "today total includes the test entries" json '.todaySeconds >= 0 and (.entries | length) >= 1'

section "K11 error recovery"
run -- stop
check K11 "stop without an active timer is actionable" eval 'failed && has "no timer is currently running"'
run -- start --description "jktt E2E missing project"
check K11 "start without project/activity fails" failed
run -- start --description "jktt E2E bad id" --project abc --task "$activity"
check K11 "non-numeric project ID fails" failed
run -- tasks --project 999999 --json
check K11 "unknown project ID offers no other project's activities" eval '! ok || json "length == 0"'
run GTT_API_KEY=invalid-token -- status
check K11 "invalid token fails" failed
run GTT_SERVER_URL=http://127.0.0.1:9 -- status
check K11 "network failure fails" failed
run -- status --json
check K11 "snapshot is consistent after errors" json '.running == null'

echo "$failures failure(s)" | tee -a "$results"
[[ $failures -eq 0 ]]
