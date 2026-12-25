#!/usr/bin/env bash
# Checks the repository, or one part of it. GitHub and make come here, so they check the same.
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

# Terraform, scripts, images, and a search for secrets.
check_configuration() {
  docker compose --progress quiet build tools
  docker compose --progress quiet run --rm --no-deps --no-TTY tools ci/check-configuration.sh
}

case ${1:-all} in
  all)
    ci/check.sh code
    ci/check.sh page
    ci/check.sh configuration
    ;;
  code | page | configuration) "check_$1" ;;
  *)
    echo "Usage: ci/check.sh [code|page|configuration]" >&2
    exit 2
    ;;
esac
