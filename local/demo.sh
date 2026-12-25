#!/usr/bin/env bash
# Fills the local platform with a merchant whose shops have been open for two weeks, and compares at the end what the
# back office says with what really happened. Every further run adds more shops. See "make demo".
set -euo pipefail
cd "$(dirname "$0")/.."

address=http://pos.localhost:4566 email=ada@example.com password=correct-horse-battery-staple
./gradlew --quiet :simulator:installDist

if [ -f .local/merchant ]; then
  # To the second, because a merchant cannot have two stores of the same name.
  newcomer=(--name "$(date +%H:%M:%S)")
else
  link=$(ci/create-merchant.sh local "Corner Coffee" "Ada Byron" "$email")
  newcomer=(--invitation "${link##*/}")
fi
# Once somebody has signed up, the next run has to know, whatever else happens in this one.
touch .local/merchant
ci/run.sh local --env "POS_PASSWORD=$password" simulator --address "$address" --email "$email" "${newcomer[@]}" \
  --troubles --mistakes "$@"
echo
echo "Sign in at $address as $email with the password $password"
