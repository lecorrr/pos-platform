#!/usr/bin/env bash
# Waits until containers that stand in for instances are ready, as the load balancer does on AWS. Their image has
# nothing in it that could ask, so the container with the tools does.
#
#   local/await-instances.sh 1 2
set -euo pipefail
cd "$(dirname "$0")/.."

for number in "$@"; do
  # Without local/curlrc, which leads everything to the emulator.
  ci/run.sh local tools curl --disable --silent --fail --output /dev/null --retry 90 --retry-delay 1 --retry-all-errors \
    "http://api-$number:8081/actuator/health/readiness" \
    || { echo "It does not get ready. See: docker compose logs api-$number" >&2; exit 1; }
done
