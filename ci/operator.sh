#!/usr/bin/env bash
# Calls the operator's function, see functions/operator, and prints its answer:
#
#   ci/operator.sh prod '{"action": "after-restore"}'
set -euo pipefail
cd "$(dirname "$0")/.."

[ $# -eq 2 ] || { echo "Usage: ci/operator.sh <environment> <request>" >&2; exit 2; }
# From here on in the container with the tools, see ci/run.sh.
[ -n "${IN_TOOLS:-}" ] || exec ci/run.sh "$1" tools "ci/${0##*/}" "$@"
environment=$1 request=$2

function=$(ci/terraform.sh "$environment" platform output -raw operator_function)
answer=$(mktemp)
trap 'rm -f "$answer"' EXIT
# The command succeeds even if the function has failed, so its result has to be looked at.
failed=$(aws lambda invoke --function-name "$function" --cli-binary-format raw-in-base64-out --cli-read-timeout 900 \
  --payload "$request" --query FunctionError --output text "$answer")
if [ "$failed" != None ]; then
  cat "$answer" >&2
  exit 1
fi
cat "$answer"
