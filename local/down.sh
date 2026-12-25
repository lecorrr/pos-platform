#!/usr/bin/env bash
# Stops the local stack, what measures it, and Jenkins, and forgets their data, see "make down". What only takes up disk
# stays, so the next start is fast.
#
#   local/down.sh --dry-run    only says what it would do
set -euo pipefail
cd "$(dirname "$0")/.."

mode=${1:-}
[[ $mode == "" || $mode == --dry-run ]] || { echo "Usage: local/down.sh [--dry-run]" >&2; exit 2; }
run() { if [[ $mode == --dry-run ]]; then echo "$*"; else "$@"; fi; }

# The emulator first, or it starts its functions and its database again. They are containers that Compose does not know.
run docker compose stop aws
mapfile -t containers < <(docker ps --all --quiet --filter network=pos --filter label=ministack)
[ ${#containers[@]} -eq 0 ] || run docker rm --force --volumes "${containers[@]}"
run docker compose --profile '*' down --remove-orphans
run docker compose --file local/measure/compose.yaml --profile '*' down --volumes --remove-orphans
# By its label, because its file asks for settings that only local/jenkins.sh knows.
mapfile -t containers < <(docker ps --all --quiet --filter label=com.docker.compose.project=pos-jenkins)
if [ ${#containers[@]} -gt 0 ]; then
  run docker rm --force --volumes "${containers[@]}"
  run docker network rm pos-jenkins_default
fi

# Those of Compose, except the one with what the tools have downloaded: Terraform's provider for AWS alone is 700 MB.
# And the one of the database, which the emulator has made.
mapfile -t volumes < <(
  docker volume ls --quiet --filter label=com.docker.compose.project=pos | grep --invert-match terraform
  docker volume ls --quiet --filter name=instance-pos-local-data
)
[ ${#volumes[@]} -eq 0 ] || run docker volume rm "${volumes[@]}"
run rm -rf .local

# Gradle keeps up to a gigabyte ready for the next build.
run ./gradlew --quiet --stop
