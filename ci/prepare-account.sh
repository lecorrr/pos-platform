#!/usr/bin/env bash
# Prepares an AWS account: the bucket for Terraform's state, and then what the platform needs there before it can live
# in it, see infra/account. The account "tools" gets Jenkins instead, see infra/jenkins. An administrator runs it once
# per account, and again when one of these changes, with credentials in the environment, see docs/aws.md.
#
#   ci/prepare-account.sh staging
set -euo pipefail
cd "$(dirname "$0")/.."

environment=${1:?Usage: ci/prepare-account.sh <environment> [options of terraform apply]}
if [ -z "${IN_TOOLS:-}" ]; then
  # Not as the pipeline, whose role does not exist yet.
  administrator=(--env AWS_PROFILE=local-administrator)
  if [ "$environment" != local ]; then
    : "${AWS_ACCESS_KEY_ID:?Bring the credentials of an administrator of the account along, see docs/aws.md}"
    administrator=()
  fi
  exec ci/run.sh "$environment" "${administrator[@]}" tools ci/prepare-account.sh "$@"
fi

account=$(aws sts get-caller-identity --query Account --output text)
bucket=pos-$account-state

if ! aws s3api head-bucket --bucket "$bucket" 2> /dev/null; then
  aws s3api create-bucket --bucket "$bucket" > /dev/null
  echo "Made the bucket $bucket"
fi
# A state that got lost or broken can be brought back from an earlier version.
aws s3api put-bucket-versioning --bucket "$bucket" --versioning-configuration Status=Enabled
aws s3api put-public-access-block --bucket "$bucket" --public-access-block-configuration \
  BlockPublicAcls=true,IgnorePublicAcls=true,BlockPublicPolicy=true,RestrictPublicBuckets=true

configuration=account
[ "$environment" != tools ] || configuration=jenkins
ci/terraform.sh "$environment" "$configuration" apply "${@:2}"
