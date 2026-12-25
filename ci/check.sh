#!/usr/bin/env bash
# Checks the repository, or one part of it. GitHub comes here too, so it checks the same.
#
#   ci/check.sh page
set -euo pipefail
cd "$(dirname "$0")/.."

# Format, warnings as errors, tests against a real PostgreSQL, coverage, and whether the tests notice a changed line.
check_code() {
  ./gradlew --quiet check pitest
}

# The contract, format, types and tests of the back office.
check_page() {
  cd backoffice
  npm ci --no-audit --no-fund --silent
  npm run --silent check
}

case ${1:-all} in
  all)
    ci/check.sh code
    ci/check.sh page
    ;;
  code | page) "check_$1" ;;
  *)
    echo "Usage: ci/check.sh [code|page]" >&2
    exit 2
    ;;
esac
