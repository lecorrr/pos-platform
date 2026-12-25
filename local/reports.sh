#!/usr/bin/env bash
# Measures how long the back office waits when a merchant has a year of sales behind it, and writes down how PostgreSQL
# gets the answers. What came out last time is in docs/performance.md. See "make reports".
#
#   local/reports.sh <release>    a release that ci/build.sh has built
#
# It has a database of its own, see local/measure/setup.sh.
set -euo pipefail
cd "$(dirname "$0")/.."

export POS_API_IMAGE=pos-api:${1:?Usage: local/reports.sh <release>}
# shellcheck source=local/measure/setup.sh
. local/measure/setup.sh
logs=.local/measure
mkdir -p "$logs"

day() { date --utc --date "$1" +%F; }
yesterday=to=$(day yesterday)
year="from=$(day '365 days ago')&$yesterday" month="from=$(day '30 days ago')&$yesterday"
sale=$(request "sales?$year&limit=1" | grep --only-matching '"saleId":"[^"]*"' | cut --delimiter '"' --fields 4)
next=$(request "sales?$year&limit=200" | sed 's/.*"next":"\([^"]*\)".*/\1/')

names=() addresses=()
look_at() { names+=("$1") addresses+=("$2"); }
look_at "Sales per day, a month" "reports/daily-sales?$month"
look_at "Sales per day, a year" "reports/daily-sales?$year"
look_at "Products that sell best, a month" "reports/top-products?$month"
look_at "Products that sell best, a year" "reports/top-products?$year"
look_at "Sales tax, a month" "reports/sales-tax?$month"
look_at "Sales tax, a year" "reports/sales-tax?$year"
look_at "The list of sales, first page" "sales?$year"
look_at "The list of sales, fifth page" "sales?$year&after=$next"
look_at "One sale" "sales/$sale"
look_at "Shifts" "shifts"
look_at "What does not add up" "discrepancies"

printf '%-40s %10s %10s\n' "Milliseconds" "median" "slowest"
for i in "${!names[@]}"; do
  # Once before it counts: what a report reads is in memory for whoever opens it next.
  request "${addresses[i]}" --output /dev/null
  mapfile -t times < <(for _ in {1..11}; do
    request "${addresses[i]}" --output /dev/null --write-out '%{time_total}\n'
  done | sort --numeric-sort | awk '{ printf "%.0f\n", $1 * 1000 }')
  printf '%-40s %10s %10s\n' "${names[i]}" "${times[5]}" "${times[10]}"
done

# The same requests once more, and PostgreSQL logs its plans.
psql --command "ALTER SYSTEM SET auto_explain.log_min_duration = 0" --command "SELECT pg_reload_conf()" > /dev/null
sleep 1
for i in "${!names[@]}"; do
  since=$(date +%s.%N)
  request "${addresses[i]}" --output /dev/null
  { echo "######## ${names[i]}"; compose logs --no-log-prefix --since "$since" database; echo; }
done > "$logs/plans.log" 2>&1
psql --command "ALTER SYSTEM RESET auto_explain.log_min_duration" --command "SELECT pg_reload_conf()" > /dev/null
echo "How PostgreSQL got the answers is in $logs/plans.log"
