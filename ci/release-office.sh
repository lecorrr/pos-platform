#!/usr/bin/env bash
# Puts the page of the back office online, once the API answers with the same release: a page must not ask for what the
# API cannot do yet.
set -euo pipefail
cd "$(dirname "$0")/.."

[ $# -eq 2 ] || { echo "Usage: ci/release-office.sh <environment> <release>" >&2; exit 2; }
# From here on in the container with the tools, see ci/run.sh.
[ -n "${IN_TOOLS:-}" ] || exec ci/run.sh "$1" tools "ci/${0##*/}" "$@"
environment=$1 release=$2

outputs=$(ci/terraform.sh "$environment" platform output -json)
address=$(jq -r .office_address.value <<< "$outputs")
bucket=$(jq -r .office_bucket.value <<< "$outputs")
account=$(aws sts get-caller-identity --query Account --output text)

running=
for _ in $(seq 60); do
  running=$(curl --silent --max-time 10 "$address/api/health" | jq -r .version 2> /dev/null || true)
  [ "$running" != "$release" ] || break
  sleep 5
done
[ "$running" = "$release" ] || { echo "$address answers with '$running' and not with $release" >&2; exit 1; }

files=$(mktemp -d)
trap 'rm -rf "$files"' EXIT
aws s3 cp --recursive --only-show-errors "s3://pos-$account-releases/releases/$release/office" "$files"
# The names in assets/ change with their content, so browsers may keep them for ever. Those of earlier releases stay,
# because somebody may have a page open that still loads one.
aws s3 cp --recursive --only-show-errors "$files/assets" "s3://$bucket/assets" \
  --cache-control "public, max-age=31536000, immutable"
rm -rf "$files/assets"
# The page itself comes last and is asked for every time.
aws s3 cp --recursive --only-show-errors "$files" "s3://$bucket" --cache-control "no-cache"
echo "The back office of $release is at $address"
