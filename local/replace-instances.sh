#!/usr/bin/env bash
# Replaces the containers that stand in for the instances of the API, one after the other, with what Terraform has just
# set for them. On AWS an instance refresh does this. Part of ci/deploy.sh.
set -euo pipefail
cd "$(dirname "$0")/.."

export POS_RELEASE=${1:?Usage: local/replace-instances.sh <release>}
mkdir -p .local
outputs=$(ci/terraform.sh local platform output -json)
output() { ci/run.sh local tools jq -r "$1" <<< "$outputs"; }
output '.api_environment.value | to_entries[] | "\(.key)=\(.value)"' > .local/api.env
targets=$(output .target_group.value)

for instance in 1:172.30.7.11 2:172.30.7.12; do
  target=(--target-group-arn "$targets" --targets "Id=${instance#*:}")
  ci/run.sh local tools aws elbv2 deregister-targets "${target[@]}"
  # The old one finishes what it has begun, and gets nothing new.
  docker compose --progress quiet up --detach --no-deps --force-recreate "api-${instance%%:*}"
  local/await-instances.sh "${instance%%:*}"
  ci/run.sh local tools aws elbv2 register-targets "${target[@]}"
done
