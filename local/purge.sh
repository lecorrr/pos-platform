#!/usr/bin/env bash
# Removes from this machine whatever the project has put there, apart from its source code, see "make purge".
#
#   local/purge.sh --dry-run    only says what it would do
set -euo pipefail
cd "$(dirname "$0")/.."

mode=${1:-}
local/down.sh "$@"
run() { if [[ $mode == --dry-run ]]; then echo "$*"; else "$@"; fi; }

# The images of the stack, what the emulator has fetched for functions and databases, and what the tests have.
wanted() {
  docker compose --profile '*' config --images
  docker image ls --format '{{.Repository}}:{{.Tag}}' --filter 'reference=pos-*' --filter 'reference=localhost:4566/pos-*' \
    --filter 'reference=testcontainers/ryuk'
  printf '%s\n' ministackorg/ministack:1.6.4 public.ecr.aws/lambda/java:21 postgres:18-alpine
}
for image in $(wanted | sort --unique); do
  if docker image inspect "$image" > /dev/null 2>&1; then
    # Docker refuses if a container of another project needs the image, and that is right.
    run docker image rm "$image" || true
  fi
done
! docker volume inspect pos_terraform > /dev/null 2>&1 || run docker volume rm pos_terraform

# All of it comes back with the next build.
run rm -rf build pricing/build shared/build schema/build api/build register/build simulator/build \
  functions/receipts/build functions/operator/build .gradle .kotlin \
  build-logic/build build-logic/.gradle build-logic/.kotlin settings-gradle.lockfile pricing/.jqwik-database \
  backoffice/node_modules backoffice/dist backoffice/test-results backoffice/playwright-report \
  backoffice/src/api/office.d.ts

echo
echo "What is left belongs to your other projects too, so it is up to you:"
for directory in "$HOME/.gradle" "$HOME/.npm" "$HOME/.cache/ms-playwright"; do
  [ ! -d "$directory" ] || du --summarize --human-readable "$directory"
done
echo "$(docker system df --format '{{.Type}}: {{.Size}}' | grep 'Build Cache'), empty it with: docker builder prune"
