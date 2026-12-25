#!/usr/bin/env bash
# Runs Terraform on an environment, with the account, the state and the variables of that environment:
#
#   ci/terraform.sh staging platform plan -var release=1.4.0-3f2a9c1
#   ci/terraform.sh staging platform output
set -euo pipefail
cd "$(dirname "$0")/.."

[ $# -ge 3 ] || { echo "Usage: ci/terraform.sh <environment> account|jenkins|platform <command> [options]" >&2; exit 2; }
# From here on in the container with the tools, see ci/run.sh.
[ -n "${IN_TOOLS:-}" ] || exec ci/run.sh "$1" tools "ci/${0##*/}" "$@"
environment=$1 configuration=$2 command=$3
shift 3
[ -f "infra/$configuration/environments/$environment.tfvars" ] || { echo "No such environment: $environment" >&2; exit 2; }

export TF_DATA_DIR=$TERRAFORM_DATA/$configuration-$environment
account=$(aws sts get-caller-identity --query Account --output text)
backend=("-backend-config=bucket=pos-$account-state")
# Only the emulator has an address of its own, and it wants the bucket in the path.
[ -z "${AWS_ENDPOINT_URL:-}" ] || backend+=("-backend-config=use_path_style=true")

terraform="terraform -chdir=infra/$configuration"
init=(init -input=false -lockfile=readonly "${backend[@]}")
# The first one only succeeds if the state is where it was last time, and then writes nothing. So people who sign up
# merchants at the same moment do not lock each other out.
$terraform "${init[@]}" > /dev/null 2>&1 || $terraform "${init[@]}" -reconfigure -lock-timeout=1m > /dev/null

case $command in
  plan | apply | destroy | import) exec $terraform "$command" "-var-file=environments/$environment.tfvars" "$@" ;;
  *) exec $terraform "$command" "$@" ;;
esac
