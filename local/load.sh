#!/usr/bin/env bash
# Measures what one instance of the API takes: 24 tills sell faster and faster, each step for a quarter of a minute. A
# real till has a customer every minute or so, so a hundred sales a second are the rush hour of 6,000 tills. What came
# out last time is in docs/performance.md. See "make load".
#
#   local/load.sh <release>            a release that ci/build.sh has built
#   local/load.sh <release> 240 120    other pauses between two customers of a till, in milliseconds
#
# It has a database of its own, see local/measure/setup.sh. The tills need processors too, and they share those of this
# machine with what they measure. So the numbers are for comparing two releases on one machine, not for planning.
set -euo pipefail
cd "$(dirname "$0")/.."

export POS_API_IMAGE=pos-api:${1:?Usage: local/load.sh <release> [pause...]}
pauses=("${@:2}")
[ ${#pauses[@]} -gt 0 ] || pauses=(1000 480 240 120 0)
./gradlew --quiet :simulator:installDist
# shellcheck source=local/measure/setup.sh
. local/measure/setup.sh
logs=.local/measure
mkdir -p "$logs"
run=$(date +%H%M%S)

# Six new stores with four tills each.
#   sell <log> <seconds> <pause>
sell() {
  compose run --rm --no-TTY --no-deps simulator --address http://api:8080 --email ada@example.com \
    --name "$run $1" --stores 6 --tills 4 --days 0 --live-seconds "$2" --pause-millis "$3" > "$logs/$1.log" 2>&1
}

# What the containers use while the stores are open, one line per look: name, processors in percent, memory.
look_on() {
  until grep --quiet "The stores are open" "$logs/$1.log" 2> /dev/null; do sleep 0.2; done
  while true; do docker stats --no-stream --format '{{.Name}} {{.CPUPerc}} {{.MemUsage}}'; done
}

# Java compiles what is used often while it runs. As long as it does, half of what the API needs is the compiler.
echo "Warming up, for a minute and a half"
sell warm-up 90 20
psql --command "CREATE EXTENSION IF NOT EXISTS pg_stat_statements" --command "SELECT pg_stat_statements_reset()" > /dev/null

printf '\n%9s %9s | %9s %9s %9s | %6s %9s %6s | %s\n' \
  "" "sales" "handing" "over, ms" "" "proces" "sors used" "" "memory"
printf '%9s %9s | %9s %9s %9s | %6s %9s %6s | %s\n' \
  "pause" "a second" "median" "99 %" "slowest" "API" "database" "tills" "of the API"
for pause in "${pauses[@]}"; do
  log=pause-$pause
  : > "$logs/$log.log"
  look_on "$log" > "$logs/$log.stats" &
  observer=$!
  sell "$log" 15 "$pause" || { kill $observer; cat "$logs/$log.log" >&2; exit 1; }
  kill $observer
  # 1234 customers served and 5 lost in 15.02s / 1300 entries in 900 batches: median 5.1 ms, p99 20.0 ms, slowest 30.1 ms
  sales=$(sed -n 's/^\([0-9]*\) customers served.* in \([0-9.]*\)s.*/\1 \2/p' "$logs/$log.log" | awk '{ printf "%.0f", $1 / $2 }')
  read -r median high most < <(sed -n 's/.*median \([0-9.]*\) ms, p99 \([0-9.]*\) ms, slowest \([0-9.]*\) ms.*/\1 \2 \3/p' "$logs/$log.log")
  used() { awk -v name="$1" '$1 ~ name { sum += $2; n++ } END { printf "%.1f", n ? sum / n / 100 : 0 }' "$logs/$log.stats"; }
  memory=$(awk '$1 ~ /measure-api/ { last = $3 } END { print last }' "$logs/$log.stats")
  printf '%6s ms %9s | %9s %9s %9s | %6s %9s %6s | %s\n' "$pause" "$sales" "$median" "$high" "$most" \
    "$(used measure-api)" "$(used measure-database)" "$(used measure-simulator)" "$memory"
done

# A missing index shows here first, see "Refunds made everybody wait" in docs/performance.md.
printf '\nWhat the database was busy with, milliseconds:\n'
psql --command "
  SELECT calls, round(total_exec_time) AS total, round(mean_exec_time::numeric, 2) AS mean,
         round(max_exec_time) AS longest, left(regexp_replace(query, '\s+', ' ', 'g'), 90) AS statement
  FROM pg_stat_statements WHERE query !~ 'pg_advisory' ORDER BY total_exec_time DESC LIMIT 8"
