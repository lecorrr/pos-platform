#!/usr/bin/env bash
# Deploys a release that ci/publish.sh has put into the account. To go back, deploy the release of before.
#
#   ci/deploy.sh staging 1.4.0-3f2a9c1
#   ci/deploy.sh prod 1.4.0-3f2a9c1 --as-planned    does what ci/plan.sh has shown, or nothing
set -euo pipefail
cd "$(dirname "$0")/.."

[ $# -eq 2 ] || [ "${*:3}" = --as-planned ] \
  || { echo "Usage: ci/deploy.sh <environment> <release> [--as-planned]" >&2; exit 2; }
environment=$1 release=$2

# In this order, see the modules operator and api: the database is migrated, and then the instances are replaced. So
# every migration has to suit the release before it too.
ci/apply.sh "$@"
if [ "$environment" = local ]; then
  # Auto Scaling has no real instances in the emulator.
  local/replace-instances.sh "$release"
else
  ci/await-rollout.sh "$environment"
fi
ci/release-office.sh "$environment" "$release"
ci/smoke.sh "$environment" "$release"
