#!/usr/bin/env bash
# Puts a release that ci/build.sh has made into the account of an environment. One that is there already stays as it is.
#
#   ci/publish.sh staging 1.4.0-3f2a9c1
set -euo pipefail
cd "$(dirname "$0")/.."

[ $# -eq 2 ] || { echo "Usage: ci/publish.sh <environment> <release>" >&2; exit 2; }
# From here on in the container with the tools, see ci/run.sh.
[ -n "${IN_TOOLS:-}" ] || exec ci/run.sh "$1" tools "ci/${0##*/}" "$@"
environment=$1 release=$2

account=$(aws sts get-caller-identity --query Account --output text)
place=s3://pos-$account-releases/releases/$release

if aws s3 ls "$place/release.json" > /dev/null; then
  echo "$release is in $environment already"
  exit 0
fi

# The emulator's registry has another address.
registry=${POS_REGISTRY:-$account.dkr.ecr.us-east-1.amazonaws.com}
if ! aws ecr describe-images --repository-name pos-api --image-ids "imageTag=$release" > /dev/null 2>&1; then
  aws ecr get-login-password | docker login --username AWS --password-stdin "$registry" > /dev/null 2>&1
  docker tag "pos-api:$release" "$registry/pos-api:$release"
  docker push --quiet "$registry/pos-api:$release" > /dev/null
fi

aws s3 cp --recursive --only-show-errors build/release "$place"
# Last, because it says that all the rest is there.
(cd build/release && find . -type f | sort | xargs sha256sum) \
  | jq --raw-input --slurp --arg release "$release" \
    '{release: $release, files: split("\n") | map(select(. != "") | split("  ") | {(.[1] | ltrimstr("./")): .[0]}) | add}' \
  | aws s3 cp --only-show-errors - "$place/release.json"
echo "$release is in $environment"
