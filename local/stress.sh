#!/usr/bin/env bash
# Gives the running platform a much worse day than any shop would, and then looks whether it has kept its promises. At
# the end comes a list of what held and what did not. See "make stress".
#
#   local/stress.sh                              everything, about half an hour
#   local/stress.sh rush steady                  some of it: rush, steady, drills
#   STEADY_MINUTES=60 local/stress.sh steady     an hour of steady work instead of five minutes
#
# It works with chains of stores of its own, and touches no others. When the memory of this machine gets short, it
# stops, before the kernel chooses something to kill.
set -euo pipefail
cd "$(dirname "$0")/.."

parts=("$@")
[ $# -gt 0 ] || parts=(rush steady drills)
for part in "${parts[@]}"; do
  [[ $part =~ ^(rush|steady|drills)$ ]] || { echo "Usage: local/stress.sh [rush] [steady] [drills]" >&2; exit 2; }
done
minutes=${STEADY_MINUTES:-5}

run=$(date +%m%d-%H%M%S)
export POS_RUN=$run
logs=.local/stress/$run
mkdir -p "$logs"
# shellcheck source=local/platform.sh
. local/platform.sh

# After a build, Gradle and the compiler wait for the next one for hours, with more than 2 GB that the tills need now.
# Whoever is building something keeps theirs.
mapfile -t idle < <(./gradlew --status | awk '$2 == "IDLE" { print $1 }')
[ ${#idle[@]} -eq 0 ] || { kill "${idle[@]}" 2> /dev/null || true; sleep 4; }

# In the rush a chain keeps a processor busy and takes 300 MB, with its receipts in the emulator. Gradle, the browser and
# the functions take 1.5 GB together.
least_memory=700
available() { awk '/^MemAvailable/ { printf "%d", $2 / 1024 }' /proc/meminfo; }
free=$(available)
chains=$(((free - least_memory - 1500) / 300))
[ $chains -le "$(nproc)" ] || chains=$(nproc)
[ "$chains" -le 8 ] || chains=8
[ "$chains" -ge 2 ] || { echo "It needs 2.8 GB of memory besides the platform, and $free MB are free" >&2; exit 1; }

results=()
failures=0
# A line of the list at the end. It has held if the command after the two texts succeeds.
#   verdict <about what> <how it went> <command>
verdict() {
  local word=ok
  "${@:3}" || { word=FAILED failures=$((failures + 1)); }
  results+=("$(printf '%-7s %-34s %s' "$word" "$1" "$2")")
  say "$word: $1: $2"
}

watchers=()
finished=''
finish() {
  # Whoever presses Ctrl-C a second time or closes the window wants it all to be gone as well.
  trap '' INT TERM HUP PIPE
  rm -f "$logs/rush-hour"
  [ ${#watchers[@]} -eq 0 ] || kill "${watchers[@]}" 2> /dev/null || true
  end_run
  [ -n "$finished" ] || echo "Stopped before the end. The logs are in $logs" >&2
}
trap finish EXIT
trap 'exit 130' INT

# A new chain of stores sells in the background, see simulator/.
#   open_chain <name> <address of the server> [options of the simulator]
declare -A open_chains=()
open_chain() {
  {
    link=$(ci/create-merchant.sh local "Stress test, $1" "Olga Owner" "stress-$run-$1@example.com" 2> "$logs/$1.log")
    ci/run.sh local --name "pos-stress-$run-$1" --env POS_PASSWORD=correct-horse-battery-staple simulator \
      --address "$2" --email "stress-$run-$1@example.com" --invitation "${link##*/}" "${@:3}" >> "$logs/$1.log" 2>&1
  } &
  open_chains[$1]=$!
}

# Waits until they have closed and compared their books with those of the server.
#   await_chains <what is on>
await_chains() {
  local name wrong='' went
  for name in "${!open_chains[@]}"; do
    wait "${open_chains[$name]}" || wrong+=" $name"
  done
  open_chains=()
  went=$(sed -n 's/^\([0-9]*\) customers served and .* \([0-9]*\) power cuts$/\1 \2/p' "$logs/$1"-*.log \
    | awk '{ served += $1; cuts += $2 } END { printf "%d customers, %d power cuts", served, cuts }')
  verdict "The books, $1" "$went, $([ -n "$wrong" ] && echo "NOT in order:$wrong" || echo "every sale is there, once")" \
    [ -z "$wrong" ]
}

guard_memory() {
  while [ "$(available)" -ge $least_memory ]; do sleep 1; done
  echo "Less than $least_memory MB of memory are left. Close something, and try again" >&2
  kill $$
}

# How the requests went that somebody outside has made meanwhile, see look_on.
#   outside <what is on> <how many in a hundred may be asked to come back later> <how many may fail>
outside() {
  local went held=true
  went=$(awk -v put_off="$2" -v lost="$3" '
    { all++ } $2 == 503 { later++ } $2 !~ /^(200|503)$/ { failed++ } $3 > slowest { slowest = $3 }
    END {
      printf "%d of %d told to come back later, %d failed, the slowest took %.1f s", later, all, failed, slowest
      exit !all || later * 100 > all * put_off || failed * 100 > all * lost
    }' "$logs/$1.outside") || held=false
  verdict "Requests from outside, $1" "$went" $held
}

# The names of the alarms that Prometheus finds, one to a line.
#   alarms <query>
alarms() {
  local answer
  answer=$(curl --silent --get --data-urlencode "query=$1" http://localhost:9090/api/v1/query || true)
  [[ $answer == *'"status":"success"'* ]] || { echo "Prometheus does not answer" >&2; return 1; }
  { grep --only-matching '"alertname":"[^"]*"' <<< "$answer" || true; } | cut --delimiter '"' --fields 4 | sort --unique
}

# What went off since a part began, without those that were about to do that already.
#   look_at_alarms <part> <those that may go off, as a pattern>
look_at_alarms() {
  local new wrong
  new=$(alarms "max_over_time(ALERTS{alertstate=\"firing\"}[$((SECONDS - began + 1))s])" \
    | comm -13 "$logs/$1.alarms-before" - | paste --serial --delimiters ,) || new="Prometheus does not answer"
  wrong=$(tr , '\n' <<< "$new" | grep --invert-match --extended-regexp "^($2)?$" || true)
  verdict "Alarms, $1" "${new:-none}" [ -z "$wrong" ]
}

# Every chain works through a week as fast as it can and then goes on in the present, with bad networks, power cuts and
# people who miscount. Meanwhile a browser clicks through the back office, strangers try every door, and hundreds of
# requests never end.
#
# The tills and the strangers go straight to the instances. The emulator does all its work in one thread, so its front
# door would be full long before the application has much to do.
rush() {
  local number strangers browser went held=true
  say "$chains chains with $((chains * 12)) tills sell as fast as they can, and nobody leaves them in peace"
  touch "$logs/rush-hour"
  for ((number = 1; number <= chains; number++)); do
    open_chain "rush-$number" "http://api-$((number % 2 + 1)):8080" --seed "$number" --stores 3 --tills 4 --days 7 \
      --customers 30 --live-seconds 40 --troubles --mistakes
  done
  ci/run.sh local tools local/strangers.sh "$logs/rush-hour" > "$logs/strangers" 2> "$logs/strangers.errors" &
  strangers=$!
  # Everything has to work. How long it may take is another question on such a day. The browser opens a receipt too, and
  # thousands are before it in the queue.
  ci/e2e.sh local --timeout 900000 > "$logs/browser.log" 2>&1 &
  browser=$!
  await_chains rush
  wait $browser || held=false
  rm "$logs/rush-hour"
  wait $strangers || true

  went=$(grep --only-matching --extended-regexp '[0-9]+ (passed|failed|flaky|skipped|did not run)' "$logs/browser.log" \
    | paste --serial --delimiters , | sed 's/,/, /g') || went="it did not get that far, see $logs/browser.log"
  verdict "The back office in a real browser" "$went" $held

  # Whoever has too much to do may ask them to come back later.
  held=true
  went=$(awk 'NF == 4 { asked++; if ($3 ~ "^(" $2 "|503)$") refused++; else others[$1 " got " $3]++ }
    $4 > slowest { slowest = $4 }
    END {
      printf "%d requests, %d refused, the slowest after %.1f s", asked, refused, slowest
      for (other in others) printf ", %s: %d times", other, others[other]
      exit !asked || refused < asked
    }' "$logs/strangers") || held=false
  verdict "Strangers at every door" "$went" $held
  outside rush 10 1
  # With so much to do, tills are asked to come back later, and somebody should hear of that.
  look_at_alarms rush 'TillsFailFast|TillsFailSlowly|DatabaseConnectionsUsedUp'
}

# A busy day without any trouble, through the front door: 24 tills with a customer every second.
steady() {
  local number median='?' most=99999 slowest='?'
  say "4 chains with 24 tills sell steadily, for $minutes minutes"
  for number in 1 2 3 4; do
    open_chain "steady-$number" "$address" --seed "$number" --stores 2 --tills 3 --days 0 \
      --live-seconds $((minutes * 60)) --pause-millis 1000
  done
  await_chains steady
  # Of the chain that had to wait longest.
  read -r median most slowest < <(
    sed -n 's/.*median \([0-9.]*\) ms, p99 \([0-9.]*\) ms, slowest \([0-9.]*\) ms.*/\1 \2 \3/p' "$logs"/steady-*.log \
      | sort --numeric-sort --key 2 | tail --lines 1
  ) || true
  verdict "Handing over a sale, steady" "median $median ms, 99 % $most ms, slowest $slowest ms" \
    awk -v most="$most" 'BEGIN { exit most > 1000 }'
  outside steady 0 0
  look_at_alarms steady ''
}

drills() {
  local held=true
  say "Six drills, a quarter of an hour, see docs/drills.md"
  # Whoever presses Ctrl-C still hears how the drills repair what they have broken.
  local/drills.sh 2>&1 | { trap '' INT; tee "$logs/drills.log" | sed --unbuffered 's/^/          /'; } || held=false
  verdict "Drills" "in $(grep --count '| every sale is there, once$' "$logs/drills.log" || true) of 6 every sale is there, once" $held
}

# Every container of the platform, and since when it has been running.
containers() {
  local ours
  mapfile -t ours < <(docker ps --all --quiet --filter label=com.docker.compose.project=pos \
    --filter label=com.docker.compose.oneoff=False)
  docker inspect --format '{{.Name}} {{.State.Status}} {{.State.StartedAt}}' "$database" "${ours[@]}" | sort
}

# Messages that nobody could work off, so that a person has to look at them.
given_up() {
  echo $(($(messages receipts-failed) + $(messages settlements-failed)))
}

# What must not happen as long as nobody breaks anything on purpose.
look_at_instances() {
  local died memory errors warnings
  containers > "$logs/containers.after"
  died=$(comm -13 "$logs/containers.before" "$logs/containers.after" | cut --delimiter ' ' --fields 1 | paste --serial --delimiters ,)
  memory=$(awk '/^pos-api-/ && $3 + 0 > most { most = $3 + 0 } END { printf "%d", most }' "$logs/containers.used")
  verdict "Containers that died" "${died:-none}, the API used at most $memory of 768 MB of memory" [ -z "$died" ]

  { docker logs --since "$since" pos-api-1-1; docker logs --since "$since" pos-api-2-1; } 2>&1 \
    | { grep --extended-regexp '"level":"(ERROR|WARN)"' || true; } > "$logs/api.log"
  errors=$(grep --count '"level":"ERROR"' "$logs/api.log" || true)
  warnings=$(grep --count '"level":"WARN"' "$logs/api.log" || true)
  verdict "The log of the API" "$errors errors and $warnings warnings" [ "$errors" -eq 0 ]
}

# Once everybody has gone home, every sale has its receipt.
#   look_at_receipts <part>
look_at_receipts() {
  local closed=$SECONDS wanted missing lost
  await_receipts || true
  closed=$((SECONDS - closed))
  receipts_wanted > "$logs/receipts.wanted"
  receipts_there > "$logs/receipts.there"
  wanted=$(wc -l < "$logs/receipts.wanted")
  missing=$(comm -23 "$logs/receipts.wanted" "$logs/receipts.there" | wc -l)
  lost=$(($(given_up) - given_up_before))
  verdict "Receipts, $1" "$wanted sales and refunds, $missing without a page after $closed s, $lost messages given up" \
    [ $((wanted > 0 && missing + lost == 0)) -eq 1 ]
}

title="Stress test of pos-platform $(sed -n '/^## /{s///p;q}' CHANGELOG.md), release $(version), $(nproc) processors"
echo "$title, $free MB of memory free"
echo "Watch it in Grafana at http://localhost:3000. The logs are in $logs"
local/await-instances.sh 1 2
./gradlew --quiet :simulator:installDist
# The first time, a browser comes over the network, which is 1 GB. Docker shows how far it is.
docker compose pull --policy missing simulator browser
given_up_before=$(given_up)
containers > "$logs/containers.before"
while true; do docker stats --no-stream --format '{{.Name}} {{.CPUPerc}} {{.MemUsage}}' || true; done > "$logs/containers.used" &
watchers+=($!)
guard_memory &
watchers+=($!)

is_loaded=''
for part in "${parts[@]}"; do
  # The drills break things on purpose, so everything else has to be settled before them.
  [ "$part" != drills ] || [ -z "$is_loaded" ] || { look_at_instances; is_loaded=''; }
  printf '\n== %s\n' "$part"
  began=$SECONDS
  alarms ALERTS > "$logs/$part.alarms-before"
  look_on > "$logs/$part.outside" &
  observer=$!
  watchers+=("$observer")
  "$part"
  kill "$observer"
  look_at_receipts "$part"
  [ "$part" = drills ] || is_loaded=yes
done
[ -z "$is_loaded" ] || look_at_instances

finished=yes
{
  printf '\n== %s, %d minutes\n' "$title" $((SECONDS / 60))
  printf '%s\n' "${results[@]}"
  if [ $failures -eq 0 ]; then echo "All of it held"; else echo "$failures of ${#results[@]} did not hold. The logs are in $logs"; fi
} | tee "$logs/summary.txt"
[ $failures -eq 0 ]
