#!/usr/bin/env bash
# Looks for known holes in a release: in every library that a lock file names, and in what else is in the image. It
# fails if there is a serious one with a fix. If we cannot take the fix yet, the hole goes into .trivyignore.yaml, with
# the reason and a date.
#
#   ci/scan.sh 1.4.0-3f2a9c1
set -euo pipefail
cd "$(dirname "$0")/.."

[ $# -eq 1 ] || { echo "Usage: ci/scan.sh <release>" >&2; exit 2; }
# From here on in the container with the tools, see ci/run.sh. It is about no environment, so any will do.
[ -n "${IN_TOOLS:-}" ] || exec ci/run.sh local tools "ci/${0##*/}" "$@"

look() { trivy "$@" --quiet --scanners vuln --severity HIGH,CRITICAL --ignore-unfixed --table-mode detailed \
  --exit-code 1; }
holes=0
look fs --skip-dirs '**/node_modules' --skip-dirs '**/build' --skip-dirs .local . || holes=1
look image --pkg-types os "pos-api:$1" || holes=1
[ $holes -eq 0 ] || exit 1
echo "No serious hole in $1 that has a fix"
