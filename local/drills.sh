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

logs=.local/drills
mkdir -p "$logs"
# shellcheck source=local/platform.sh
. local/platform.sh
email="drills-$(date +%s)@example.com" password=correct-horse-battery-staple
results=()
failures=0

# A drill that stops halfway must not leave the platform broken.
underway='' observer=''
trap 'echo "Stopped at line $LINENO: $BASH_COMMAND. See $logs/tools.log" >&2' ERR
finish() {
  # Whoever presses Ctrl-C a second time or closes the window still wants the platform to work.
  trap '' INT TERM HUP PIPE
  [ -z "$underway" ] || say "Stopping. What the drill has broken is put right first"
  [ -z "$observer" ] || kill "$observer" 2> /dev/null || true
  end_run
  [ "$(type -t "repair_$underway")" != function ] || "repair_$underway"
}
trap finish EXIT
trap 'exit 130' INT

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
  local before given_up
  # Whatever is still waiting from before would be given up too.
  await_receipts
  before=$(receipts_there | wc -l)
  # Ten seconds between two attempts instead of three minutes, so that nobody has to watch for a quarter of an hour.
  as_administrator aws sqs set-queue-attributes --queue-url "$(queue receipts)" --attributes VisibilityTimeout=10
  as_administrator aws iam put-role-policy --role-name pos-local-receipts --policy-name drill --policy-document \
    '{"Version": "2012-10-17", "Statement": {"Effect": "Deny", "Action": "s3:PutObject", "Resource": "*"}}'
  say "The function may not write its pages any more"
  sell receipts 25
  wait "$shops" || true
  await no_receipt_waits
  given_up=$(messages receipts-failed)
  say "$given_up messages were given up after five attempts, and $(($(receipts_there | wc -l) - before)) pages are there"

  repair_receipts
  say "The cause is mended, and the messages go back into the queue"
  await every_receipt_is_there
  say "All $(($(receipts_there | wc -l) - before)) pages are there"
}

no_receipt_waits() { [ "$(receipts_waiting)" = 0 ]; }

every_receipt_is_there() {
  local wanted
  wanted=$(receipts_wanted) && [ -n "$wanted" ] && [ -z "$(comm -23 <(echo "$wanted") <(receipts_there))" ]
}

repair_receipts() {
  local policies
  policies=$(as_administrator aws iam list-role-policies --role-name pos-local-receipts --output text)
  if [[ $policies == *drill* ]]; then
    as_administrator aws iam delete-role-policy --role-name pos-local-receipts --policy-name drill
  fi
  as_administrator aws sqs set-queue-attributes --queue-url "$(queue receipts)" --attributes VisibilityTimeout=180
  as_administrator aws sqs start-message-move-task --source-arn \
    "$(as_administrator aws sqs get-queue-attributes --queue-url "$(queue receipts-failed)" --attribute-names QueueArn \
      --query Attributes.QueueArn --output text)" > /dev/null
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

repair_release() { say "If that was in the middle of a deploy, \"make deploy\" puts it right"; }
repair_passwords() { repair_release; }

# Nobody can be connected to a database while it gets another name.
#   rename_database <from> <to> <whether anybody can afterwards: true or false>
rename_database() {
  psql --dbname postgres --command "ALTER DATABASE $1 WITH ALLOW_CONNECTIONS false" \
    --command "SELECT count(pg_terminate_backend(pid)) FROM pg_stat_activity WHERE datname = '$1'" \
    --command "ALTER DATABASE $1 RENAME TO $2" --command "ALTER DATABASE $2 WITH ALLOW_CONNECTIONS $3" > /dev/null
}

# The database is lost, and what is left is a backup from before. On AWS it would be a restore of RDS, see the runbook.
lost=''
drill_restore() {
  local entries="SELECT count(*) FROM journal_entries"
  sell restore 90 --calm
  sleep 12
  docker exec "$database" pg_dump --username pos_owner --format custom --file /tmp/backup pos
  say "A backup with $(psql --dbname pos --command "$entries") journal entries"
  sleep 15
  say "The database is lost with $(psql --dbname pos --command "$entries") entries"
  # Out of the way instead of deleted: a drill deletes nothing.
  lost=lost_$(date +%s)
  rename_database pos "$lost" false
  psql --dbname postgres --command "CREATE DATABASE pos"
  docker exec "$database" pg_restore --username pos_owner --dbname pos /tmp/backup
  say "The backup is restored with $(psql --dbname pos --command "$entries") entries"
  ci/operator.sh local '{"action": "after-restore"}' >> "$logs/restore-operator.log" 2>&1
  say "The operator has made it fit for use. The tills hand over again what it has forgotten"
}

# Half a backup is worse than the database from before.
repair_restore() {
  local there
  there=$(psql --dbname postgres --command "SELECT datname FROM pg_database WHERE datname IN ('pos', '$lost')")
  [[ $there == *lost* ]] || return 0
  [[ $there != *pos* ]] || rename_database pos "half_${lost#lost_}" false
  rename_database "$lost" pos true
  say "The database from before is back"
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
  underway=$drill
  "drill_$drill"
  underway=''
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
