#!/usr/bin/env bash
# Looks at an environment from outside after a deployment: are all parts there, and is what should be closed closed?
set -euo pipefail
cd "$(dirname "$0")/.."

[ $# -eq 2 ] || { echo "Usage: ci/smoke.sh <environment> <release>" >&2; exit 2; }
# From here on in the container with the tools, see ci/run.sh.
[ -n "${IN_TOOLS:-}" ] || exec ci/run.sh "$1" tools "ci/${0##*/}" "$@"
environment=$1 release=$2

outputs=$(ci/terraform.sh "$environment" platform output -json)
office=$(jq -r .office_address.value <<< "$outputs")
receipts=$(jq -r .receipts_address.value <<< "$outputs")
bucket=$(jq -r .office_bucket.value <<< "$outputs")
s3=${AWS_ENDPOINT_URL:-https://s3.us-east-1.amazonaws.com}
answer=$(mktemp)
trap 'rm -f "$answer"' EXIT
failures=0

# expect <what> <address> <status> [text that the answer, headers included, must have]
expect() {
  local status
  status=$(curl --silent --max-time 20 --include --output "$answer" --write-out '%{http_code}' "$2") || true
  if [ "$status" != "$3" ]; then
    echo "FAILED  $1: $status instead of $3 from $2"
    failures=$((failures + 1))
  elif [ -n "${4:-}" ] && ! grep --quiet --ignore-case --fixed-strings -- "$4" "$answer"; then
    echo "FAILED  $1: no '$4' in the answer from $2"
    failures=$((failures + 1))
  else
    echo "ok      $1"
  fi
}

expect "The API runs the release and reaches its database" "$office/api/health" 200 "$release"
expect "The back office is there" "$office/" 200 '<div id="root">'
expect "An address inside the back office leads to it" "$office/sales" 200 '<div id="root">'
expect "The browser runs no scripts from elsewhere" "$office/" 200 "content-security-policy: default-src 'none'"
expect "Nobody gets into the back office without signing in" "$office/api/office/v1/session" 401
expect "Nobody gets a price book without the token of a till" "$office/api/register/v1/state" 401
expect "The metrics are not public" "$office/actuator/prometheus" 200 '<div id="root">'
expect "A receipt that is not there yet has a friendly page" "$receipts/smoke/not-a-receipt" 404 "<html"
expect "The bucket of the page is closed" "$s3/$bucket/index.html" 403
if [[ $office == https:* ]]; then
  expect "Plain HTTP leads to HTTPS" "http://${office#https://}/" 301
fi

[ $failures -eq 0 ] || { echo "$failures of the checks failed" >&2; exit 1; }
