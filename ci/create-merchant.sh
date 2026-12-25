#!/usr/bin/env bash
# Signs up a merchant, and prints the address where the owner chooses a password. Send it to them: it is valid for
# three days and works once.
#
#   ci/create-merchant.sh staging "Corner Coffee" "Ada Byron" ada@example.com
set -euo pipefail
cd "$(dirname "$0")/.."

[ $# -eq 4 ] || { echo 'Usage: ci/create-merchant.sh <environment> "<merchant>" "<owner>" <e-mail of the owner>' >&2; exit 2; }
# From here on in the container with the tools, see ci/run.sh.
[ -n "${IN_TOOLS:-}" ] || exec ci/run.sh "$1" tools "ci/${0##*/}" "$@"
environment=$1
address=$(ci/terraform.sh "$environment" platform output -raw office_address)
request=$(jq --null-input --arg name "$2" --arg owner "$3" --arg email "$4" \
  '{action: "create-merchant", name: $name, ownerName: $owner, ownerEmail: $email}')
answer=$(ci/operator.sh "$environment" "$request")
echo "$address/invitation/$(jq -r .invitationToken <<< "$answer")"
