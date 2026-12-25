# shellcheck shell=bash
# How local/drills.sh and local/stress.sh look at the running platform. They set "logs", the folder for their logs, read
# this file and then have
#
#   say                a line with the time in front
#   as_administrator   a command of the tools that may do everything in the emulator
#   since              when this run began
#   version            the release that answers
#   psql               the database, as the owner of its tables
#   look_on            asks from outside, four times a second, until it is stopped
#   queue, messages    the address of a queue, and how much is in it
#   receipts_wanted    the receipts that this run should have made
#   receipts_there     those of them that can be looked at
#   receipts_waiting   how many receipts have still to be made
#   await_receipts     waits for the last one, as long as they get fewer
#   await              waits until a command succeeds, but not for ever
#   end_run            stops what was started for this run, and waits until nothing of it is left

: "${logs:?}"
# Numbers with a point, wherever this runs. Where people write a comma, awk would read 2.5 as 2.
export LC_ALL=C.UTF-8

# Every container that is started for this run has it as a label, however many scripts are in between.
export POS_RUN=${POS_RUN:-$(date +%m%d-%H%M%S)}

address=http://pos.localhost:4566
receipts=s3://pos-local-000000000000-receipts/receipts/
since=$(date --utc +%FT%TZ)
merchants="SELECT merchant_id FROM merchants WHERE created_at >= '$since'"

# If the window has been closed nobody sees it, but what comes after it still has to happen.
say() { echo "$(date +%T)  $*" || true; }

as_administrator() { ci/run.sh local --env AWS_PROFILE=local-administrator tools "$@" 2>> "$logs/tools.log"; }
version() { curl --silent "$address/api/health" | sed -n 's/.*"version":"\([^"]*\)".*/\1/p'; }

database=$(docker ps --quiet --filter network=pos --filter label=ministack=rds)
[ -n "$database" ] && [ -n "$(version)" ] || { echo "The platform is not running, see make up" >&2; exit 1; }
psql() { docker exec "$database" psql --username pos_owner --quiet --tuples-only --no-align "$@"; }

# One line each time: when, the status and the seconds it took. No answer is an answer too.
look_on() {
  local answer
  while true; do
    answer=$(curl --silent --output /dev/null --max-time 5 --write-out '%{http_code} %{time_total}' "$address/api/health" || true)
    echo "$EPOCHREALTIME $answer"
    sleep 0.25
  done
}

# "receipts" or "settlements", and with "-failed" behind it the queue of the messages that were given up.
queue() { as_administrator aws sqs get-queue-url --queue-name "pos-local-$1" --query QueueUrl --output text; }

# With those that somebody is working on.
messages() {
  as_administrator aws sqs get-queue-attributes --queue-url "$(queue "$1")" --output text \
    --attribute-names ApproximateNumberOfMessages ApproximateNumberOfMessagesNotVisible \
    --query 'sum(values(Attributes)[].to_number(@))' | cut --delimiter . --fields 1
}

# Only those of the merchants that have signed up since this run began. The emulator would take minutes to list all the
# receipts that are there after a stress test.
receipts_wanted() {
  psql --dbname pos --command "SELECT merchant_id || '/' || receipt_token FROM sales WHERE merchant_id IN ($merchants)
    UNION ALL SELECT merchant_id || '/' || receipt_token FROM refunds WHERE merchant_id IN ($merchants)" | sort
}
receipts_there() {
  # It fails for a merchant that has none.
  { psql --dbname pos --command "$merchants" | as_administrator xargs -I {} aws s3 ls --recursive "$receipts{}/" || true; } \
    | sed 's#.* receipts/##' | sort
}

# First the outbox and then the queue: one that moves on in between counts twice. The other way round it would be
# missed.
receipts_waiting() {
  local unsent unmade
  unsent=$(psql --dbname pos --command "SELECT count(*) FROM outbox")
  unmade=$(messages receipts)
  [ -n "$unsent" ] && [ -n "$unmade" ] && echo $((unsent + unmade))
}

# How long that takes says nothing. A fast machine sells more and has more of them to make, and the emulator gets slower
# the longer its queue is. So it only gives up when none has been made for more than three minutes: after three, a
# message that went wrong is tried again.
await_receipts() {
  local left fewest='' fewer=$SECONDS told=$SECONDS
  until left=$(receipts_waiting) && [ "$left" = 0 ]; do
    if [ -n "$left" ] && [ "$left" -lt "${fewest:-$((left + 1))}" ]; then
      fewest=$left fewer=$SECONDS
    fi
    if [ $((SECONDS - fewer)) -ge 200 ]; then
      say "Gave up: ${fewest:-an unknown number of} receipts have still to be made, and for three minutes none was"
      return 1
    fi
    if [ $((SECONDS - told)) -ge 30 ]; then
      say "${fewest:-An unknown number of} receipts have still to be made"
      told=$SECONDS
    fi
    sleep 2
  done
}

# Gives up after five minutes.
#   await <command...>
await() {
  local last=$((SECONDS + 300))
  until "$@"; do
    if [ $SECONDS -ge $last ]; then
      say "Gave up after five minutes: $*"
      return 1
    fi
    sleep 2
  done
}

# At Ctrl-C "docker compose run" is gone at once, and its container goes on. Another one may just be starting, so that
# Docker shows it a moment later. Therefore nothing may be left for a whole second.
end_run() {
  local running=() started quiet=0
  for _ in {1..200}; do
    mapfile -t running < <(docker ps --quiet --filter "label=platform.pos.run=$POS_RUN")
    # Not only those that "jobs" calls running: after a signal bash may no longer notice who has ended.
    started=$(jobs -p)
    # They are asked and not killed, because Terraform has to finish what it has begun.
    # shellcheck disable=SC2086
    if [ ${#running[@]} -gt 0 ]; then
      docker stop --timeout 60 "${running[@]}" > /dev/null 2>&1 || true
      quiet=0
    elif ! kill -0 $started 2> /dev/null; then
      # In a trap, "return" alone would hand on how the command before it went, and that is why everything ends.
      [ $((quiet += 1)) -lt 5 ] || return 0
    fi
    sleep 0.2
  done
}
