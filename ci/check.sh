#!/usr/bin/env bash
# Checks the repository. GitHub comes here too, so it checks the same.
set -euo pipefail
cd "$(dirname "$0")/.."

# Format, warnings as errors, tests, and whether the tests notice a changed line.
./gradlew --quiet check pitest
