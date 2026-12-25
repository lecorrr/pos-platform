#!/usr/bin/env bash
# Breaks the running platform while shops are selling, and checks afterwards that every sale has arrived, once. What
# came out last time is in docs/drills.md. See "make drills".
#
#   local/drills.sh                     all of them, about a quarter of an hour
#   local/drills.sh instance restore    some of them
set -Eeuo pipefail
cd "$(dirname "$0")/.."

drills=("$@")
[ $# -gt 0 ] || drills=(instance database receipts release restore passwords)

address=http://pos.localhost:4566
logs=.local/drills
email="drills-$(date +%s)@example.com" password=correct-horse-battery-staple
results=()
failures=0
mkdir -p "$logs"

say() { echo "$(date +%T)  $*"; }

# A drill that stops halfway must not leave the platform broken.
drill='' observer=''
trap 'echo "Stopped at line $LINENO: $BASH_COMMAND. See $logs/tools.log" >&2' ERR
finish() {
  [ -z "$observer" ] || kill "$observer" 2> /dev/null || true
  [ "$(type -t "repair_$drill")" != function ] || "repair_$drill"
}
trap finish EXIT

as_administrator() { ci/run.sh local --env AWS_PROFILE=local-administrator tools "$@" 2>> "$logs/tools.log"; }
version() { curl --silent "$address/api/health" | sed -n 's/.*"version":"\([^"]*\)".*/\1/p'; }

database=$(docker ps --quiet --filter network=pos --filter label=ministack=rds)
[ -n "$database" ] && [ -n "$(version)" ] || { echo "The platform is not running, see make up" >&2; exit 1; }
psql() { docker exec "$database" psql --username pos_owner --quiet --tuples-only --no-align "$@"; }

# Two new stores of the chain sell for so many seconds, in the background.
#   sell <drill> <seconds> [options of the simulator]
sell() {
  local drill=$1 seconds=$2
  shift 2
  ci/run.sh local --env "POS_PASSWORD=$password" simulator --address "$address" --email "$email" "${invitation[@]}" \
    --name "$drill" --stores 2 --tills 2 --days 0 --live-seconds "$seconds" --pause-millis 400 "$@" \
    > "$logs/$drill.log" 2>&1 &
  shops=$!
  invitation=()
  until grep --quiet "The stores are open" "$logs/$drill.log"; do
    kill -0 "$shops" 2> /dev/null || { cat "$logs/$drill.log" >&2; exit 1; }
    sleep 0.5
  done
  say "Four tills are selling"
}

# Asks from outside, four times a second, until it is stopped. No answer is an answer too.
look_on() {
  local status
  while true; do
    status=$(curl --silent --output /dev/null --max-time 5 --write-out '%{http_code}' "$address/api/health" || true)
    echo "$EPOCHREALTIME $status"
    sleep 0.25
  done
}

# An instance dies. On AWS the load balancer would send nothing more to it after 30 seconds. The emulator has no health
# checks, so every other request fails until the application is back.
drill_instance() {
  sell instance 40
  sleep 8
  say "The kernel kills the application on one of two instances, as it does when memory runs out"
  docker run --rm --pid host pos-tools:local bash -c "kill -9 $(docker inspect --format '{{.State.Pid}}' pos-api-1-1)"
  sleep 1
  local/await-instances.sh 1 2
  say "It has started again"
}

# The database does not answer, as when it moves to the other zone.
drill_database() {
  sell database 80
  sleep 8
  say "The database freezes"
  docker pause "$database" > /dev/null
  sleep 45
  repair_database
  say "It answers again, after 45 seconds"
}

repair_database() {
  [ "$(docker inspect --format '{{.State.Paused}}' "$database")" = false ] || docker unpause "$database" > /dev/null
}

# The function that makes the receipts fails every time. The steps to mend it are those of the runbook.
drill_receipts() {
  local before waiting=-1 now
  before=$(pages)
  # Ten seconds between two attempts instead of three minutes, so that nobody has to watch for a quarter of an hour.
  as_administrator aws sqs set-queue-attributes --queue-url "$(queue)" --attributes VisibilityTimeout=10
  as_administrator aws iam put-role-policy --role-name pos-local-receipts --policy-name drill --policy-document \
    '{"Version": "2012-10-17", "Statement": {"Effect": "Deny", "Action": "s3:PutObject", "Resource": "*"}}'
  say "The function may not write its pages any more"
  sell receipts 25
  wait "$shops" || true
  # Until no more of them are given up.
  now=$(messages_given_up)
  while [ "$now" = 0 ] || [ "$now" != "$waiting" ]; do
    waiting=$now
    sleep 15
    now=$(messages_given_up)
  done
  say "$waiting messages were given up after five attempts, and $(($(pages) - before)) pages are there"

  repair_receipts
  as_administrator aws sqs start-message-move-task --source-arn \
    "$(as_administrator aws sqs get-queue-attributes --queue-url "$(queue -failed)" --attribute-names QueueArn \
      --query Attributes.QueueArn --output text)" > /dev/null
  say "The cause is mended, and the messages go back into the queue"
  until [ $(($(pages) - before)) -ge "$waiting" ]; do sleep 2; done
  say "All $waiting pages are there"
}

queue() { as_administrator aws sqs get-queue-url --queue-name "pos-local-receipts${1:-}" --query QueueUrl --output text; }
pages() { as_administrator aws s3 ls --recursive s3://pos-local-000000000000-receipts/receipts/ | wc -l; }
messages_given_up() {
  as_administrator aws sqs get-queue-attributes --queue-url "$(queue -failed)" \
    --attribute-names ApproximateNumberOfMessages --query Attributes.ApproximateNumberOfMessages --output text
}

repair_receipts() {
  local policies
  policies=$(as_administrator aws iam list-role-policies --role-name pos-local-receipts --output text)
  if [[ $policies == *drill* ]]; then
    as_administrator aws iam delete-role-policy --role-name pos-local-receipts --policy-name drill
  fi
  as_administrator aws sqs set-queue-attributes --queue-url "$(queue)" --attributes VisibilityTimeout=180
}

# A new release, and back to the one before.
drill_release() {
  local before after
  before=$(version)
  after=drill-$(date +%H%M%S)
  ci/build.sh "$after" "linux/$(docker version --format '{{.Server.Arch}}')" > "$logs/release-build.log" 2>&1
  ci/publish.sh local "$after" >> "$logs/release-build.log" 2>&1
  sell release 280
  say "Deploying the new release $after"
  ci/deploy.sh local "$after" > "$logs/release-forward.log" 2>&1
  say "$(version) is running. Now back to $before"
  ci/deploy.sh local "$before" > "$logs/release-back.log" 2>&1
  say "$(version) is running"
}

# The database is lost, and what is left is a backup from before. On AWS it would be a restore of RDS, see the runbook.
drill_restore() {
  local entries="SELECT count(*) FROM journal_entries"
  sell restore 90 --calm
  sleep 12
  docker exec "$database" pg_dump --username pos_owner --format custom --file /tmp/backup pos
  say "A backup with $(psql --dbname pos --command "$entries") journal entries"
  sleep 15
  say "The database is lost with $(psql --dbname pos --command "$entries") entries"
  # Out of the way instead of deleted: a drill deletes nothing.
  psql --dbname postgres --command "ALTER DATABASE pos WITH ALLOW_CONNECTIONS false" \
    --command "SELECT count(pg_terminate_backend(pid)) FROM pg_stat_activity WHERE datname = 'pos'" \
    --command "ALTER DATABASE pos RENAME TO lost_$(date +%s)" --command "CREATE DATABASE pos" > /dev/null
  docker exec "$database" pg_restore --username pos_owner --dbname pos /tmp/backup
  say "The backup is restored with $(psql --dbname pos --command "$entries") entries"
  ci/operator.sh local '{"action": "after-restore"}' >> "$logs/restore-operator.log" 2>&1
  say "The operator has made it fit for use. The tills hand over again what it has forgotten"
}

# Both passwords of the database change while everything is running.
drill_passwords() {
  local release old
  release=$(version)
  app_password() {
    as_administrator aws secretsmanager get-secret-value --secret-id pos-local/database-app --query SecretString \
      --output text | sed 's/.*"POS_DB_PASSWORD": *"\([^"]*\)".*/\1/'
  }
  # Over the network, because PostgreSQL asks for no password on its own machine.
  opens() {
    docker exec --env "PGPASSWORD=$1" "$database" sh -c \
      'psql --host "$(hostname -i)" --username pos_app --dbname pos --command "SELECT 1"' > /dev/null 2>&1
  }
  old=$(app_password)
  opens "$old" || { echo "The password does not even work before the drill" >&2; exit 1; }
  sell passwords 200
  say "Deploying $release with new passwords"
  echo "TF_VAR_password_version=$(date +%s)" > .local/passwords.env
  ci/deploy.sh local "$release" > "$logs/passwords-deploy.log" 2>&1
  if ! opens "$old" && opens "$(app_password)"; then
    say "The old password is refused, the new one works"
  else
    say "FAILED: the passwords are not what they should be"
    failures=$((failures + 1))
  fi
}

say "A chain of stores signs up"
link=$(ci/create-merchant.sh local "Corner Coffee" "Ada Byron" "$email" 2>> "$logs/tools.log")
invitation=(--invitation "${link##*/}")

for drill in "${drills[@]}"; do
  echo
  echo "== $drill"
  look_on > "$logs/$drill.outside" &
  observer=$!
  "drill_$drill"
  if [ "$drill" != receipts ] && ! kill -0 "$shops" 2> /dev/null; then
    say "FAILED: the shops had closed before it was over, so this proves nothing"
    failures=$((failures + 1))
  fi
  if wait "$shops"; then
    verdict="every sale is there, once"
  else
    verdict="NOT in order, see $logs/$drill.log"
    failures=$((failures + 1))
  fi
  kill "$observer"
  observer=''

  served=$(sed -n 's/^\([0-9]*\) customers served and \([0-9]*\) lost.*/\1 served, \2 left/p' "$logs/$drill.log")
  outside=$(awk '{ all++ } $2 != 200 { failed++; if (!first) first = $1; last = $1 }
    END { if (failed) printf "%d of %d failed, within %.0f s", failed, all, last - first; else printf "none of %d failed", all }' \
    "$logs/$drill.outside")
  say "Customers: $served. Requests from outside: $outside. The books: $verdict"
  results+=("$(printf '%-10s| %-24s| %-34s| %s' "$drill" "$served" "$outside" "$verdict")")
done

echo
printf '%-10s| %-24s| %-34s| %s\n' Drill Customers "Requests from outside" "The books"
printf '%s\n' "${results[@]}"
[ $failures -eq 0 ] || { echo "$failures things went wrong" >&2; exit 1; }
