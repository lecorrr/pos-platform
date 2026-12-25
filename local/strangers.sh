#!/usr/bin/env bash
# People who have no business here try every door of both instances, and hundreds of requests begin and never end. Part
# of local/stress.sh, and runs in the container with the tools:
#
#   local/strangers.sh <file>
#
# It goes on as long as the file exists. For every request it prints what they tried, the only right answer, the
# answer, and how many seconds it took.
set -euo pipefail

file=$1
json='Content-Type: application/json'
token=$(printf 'x%.0s' {1..43})
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
head --bytes 12000000 /dev/zero | tr '\0' x > "$work/12-mb"

# Asks both instances for the same thing, over and over. All of these together are 250 requests a second.
#   try <name> <how many at once> <the only right answer> [options of curl] <path>
try() {
  local answers
  while [ -e "$file" ]; do
    # Without local/curlrc, which leads everything to the emulator. With "Expect", curl would ask before it sends a lot.
    answers=$(curl --disable --silent --parallel --parallel-immediate --parallel-max "$2" --max-time 60 \
      --header 'Expect:' --output /dev/null --write-out "$1 $3 %{http_code} %{time_total}\n" \
      "${@:4:$#-4}" "http://api-[1-2]:8080${!#}[1-$2]" || true)
    echo "$answers"
    sleep 0.5
  done
}

# Two hundred requests begin and never go on. When they have been given up, the next ones come. So half of the threads
# of both instances are always taken.
hang() {
  local number connection
  while [ -e "$file" ]; do
    (
      for number in {1..200}; do
        exec {connection}<> "/dev/tcp/api-$((number % 2 + 1))/8080"
        printf 'POST /api/register/v1/enrolment HTTP/1.1\r\nHost: api\r\n%s\r\nContent-Length: 99\r\n\r\n{' "$json" \
          >&"$connection"
      done
      sleep 11
    ) || sleep 1
  done
}

hang &
try nobody 16 401 "/api/office/v1/sales?" &
try made-up-token 16 401 --header "$json" --header "Authorization: Bearer $token" --data '{"entries": []}' \
  "/api/register/v1/journal?" &
try guessed-invitation 8 404 "/api/office/v1/invitations/$token?" &
try guessed-code 8 404 --header "$json" --data '{"code": "AAAA-BBBB-CCCC"}' "/api/register/v1/enrolment?" &
try broken 8 400 --header "$json" --data '{"code": "' "/api/register/v1/enrolment?" &
try too-large 1 413 --header "$json" --data-binary "@$work/12-mb" "/api/register/v1/journal?" &
try from-another-page 8 403 --header "$json" --data '{"email": "a@example.com", "password": "x"}' \
  "/api/office/v1/session?" &
try wrong-method 8 401 --request DELETE "/api/register/v1/journal?" &
try no-such-door 8 401 "/api/admin/" &

# Only a few of these. After fifty, nobody from the same network can sign in for a quarter of an hour.
session=http://api-1:8080/api/office/v1/session
curl --disable --silent --output /dev/null --cookie-jar "$work/cookies" "$session"
csrf=$(awk '$6 == "XSRF-TOKEN" { print $7 }' "$work/cookies")
for number in {1..12}; do
  curl --disable --silent --output /dev/null --max-time 60 --cookie "$work/cookies" --header "X-XSRF-TOKEN: $csrf" \
    --write-out 'guessed-password 401|429 %{http_code} %{time_total}\n' --header "$json" \
    --data "{\"email\": \"guessed-${file//[^0-9]/}@example.com\", \"password\": \"wrong $number\"}" "$session" || true
done
wait
