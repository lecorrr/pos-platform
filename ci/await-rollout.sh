#!/usr/bin/env bash
# Waits until the instances of an environment run what Terraform has set. Terraform itself only starts the rollout.
set -euo pipefail
cd "$(dirname "$0")/.."

environment=${1:?Usage: ci/await-rollout.sh <environment>}
# From here on in the container with the tools, see ci/run.sh.
[ -n "${IN_TOOLS:-}" ] || exec ci/run.sh "$1" tools "ci/${0##*/}" "$@"
group=$(ci/terraform.sh "$environment" platform output -raw autoscaling_group)

deadline=$((SECONDS + 30 * 60))
while [ $SECONDS -lt $deadline ]; do
  read -r status percent reason < <(aws autoscaling describe-instance-refreshes --auto-scaling-group-name "$group" \
    --max-records 1 --query 'InstanceRefreshes[0].[Status,PercentageComplete,StatusReason]' --output text)
  case $status in
    # None: the group is new and has never been refreshed.
    Successful | None)
      echo "The instances are up to date"
      exit 0
      ;;
    Pending | InProgress | Baking | RollbackInProgress | Cancelling)
      echo "$status, ${percent/None/0}%"
      sleep 15
      ;;
    *)
      echo "The rollout ended as $status: $reason" >&2
      echo "The instances run the release of before again. Deploy that release, so that everything else does too." >&2
      exit 1
      ;;
  esac
done
echo "The rollout takes more than 30 minutes" >&2
exit 1
