#!/usr/bin/env bash
# Shows what a release would change in an environment, and keeps the plan, so that ci/deploy.sh does exactly what
# somebody has looked at.
#
#   ci/plan.sh prod 1.4.0-3f2a9c1
set -euo pipefail
cd "$(dirname "$0")/.."

[ $# -eq 2 ] || { echo "Usage: ci/plan.sh <environment> <release>" >&2; exit 2; }
# From here on in the container with the tools, see ci/run.sh.
[ -n "${IN_TOOLS:-}" ] || exec ci/run.sh "$1" tools "ci/${0##*/}" "$@"
mkdir -p "$PLANS"
# A plan changes nothing, so it needs no lock, and leaves none behind when somebody stops it. If the state changes before
# it is applied, Terraform refuses it.
ci/terraform.sh "$1" platform plan -input=false -lock=false -var "release=$2" "-out=$PLANS/$1-$2.tfplan"
