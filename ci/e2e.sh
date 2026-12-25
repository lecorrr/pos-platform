#!/usr/bin/env bash
# Tries an environment the way its users do. A new merchant opens stores, which sell for three days and make mistakes,
# and at the end the books have to agree. Then a real browser clicks through the back office.
#
#   ci/e2e.sh staging
#   ci/e2e.sh local --grep taxes    only the browser tests with that name
set -euo pipefail
cd "$(dirname "$0")/.."

environment=${1:?Usage: ci/e2e.sh <environment> [options of Playwright]}
shift
email="e2e-$(date +%s)@example.com" password=$(openssl rand -hex 16)

./gradlew --quiet :simulator:installDist
link=$(ci/create-merchant.sh "$environment" "Corner Coffee" "Ada Byron" "$email")
address=${link%/invitation/*}
ci/run.sh "$environment" --env "POS_PASSWORD=$password" simulator --address "$address" --email "$email" \
  --invitation "${link##*/}" --stores 2 --tills 1 --days 3 --customers 20 --mistakes

[ -d backoffice/node_modules ] || (cd backoffice && npm ci --no-audit --no-fund --silent)
ci/run.sh "$environment" --user "$(id -u):$(id -g)" --env "POS_ADDRESS=$address" --env "POS_EMAIL=$email" \
  --env "POS_PASSWORD=$password" browser npx playwright test "$@"
