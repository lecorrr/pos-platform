#!/usr/bin/env bash
# Applies the plan of ci/plan.sh, or makes one if nobody has asked for it before. Not so with --as-planned: then somebody
# has said yes to a plan, and another one must not take its place.
set -euo pipefail
cd "$(dirname "$0")/.."

[ $# -eq 2 ] || [ "${*:3}" = --as-planned ] \
  || { echo "Usage: ci/apply.sh <environment> <release> [--as-planned]" >&2; exit 2; }
# From here on in the container with the tools, see ci/run.sh.
[ -n "${IN_TOOLS:-}" ] || exec ci/run.sh "$1" tools "ci/${0##*/}" "$@"
plan=$PLANS/$1-$2.tfplan
if [ ! -f "$plan" ]; then
  [ $# -eq 2 ] || { echo "The plan that somebody said yes to is gone. Start again and look at a new one" >&2; exit 1; }
  ci/plan.sh "$1" "$2"
fi
# Used up, whether it works or not: the next attempt has to look again.
trap 'rm -f "$plan"' EXIT
TF_DATA_DIR=$TERRAFORM_DATA/platform-$1 terraform -chdir=infra/platform apply -input=false "$plan"
