#!/usr/bin/env bash
# Stops the local stack, what measures it, and Jenkins, and forgets their data, see "make down". What only takes up disk
# stays, so the next start is fast.
#
#   local/down.sh --dry-run    only says what it would do
set -euo pipefail
cd "$(dirname "$0")/.."

mode=${1:-}
[[ $mode == "" || $mode == --dry-run ]] || { echo "Usage: local/down.sh [--dry-run]" >&2; exit 2; }
run() { if [[ $mode == --dry-run ]]; then echo "$*"; else "$@"; fi; }

# What Compose has made for one of the three. By its label, because half of it may be gone already.
ours() {
  local project
  for project in pos pos-measure pos-jenkins; do
    docker "$@" --filter "label=com.docker.compose.project=$project"
  done
}

# The emulator first, or it starts its functions and its database again. They are containers that Compose does not know.
run docker compose stop aws
mapfile -t containers < <(
  ours ps --all --format '{{.Names}}'
  docker ps --all --format '{{.Names}}' --filter network=pos --filter label=ministack
)

# With those that have no name, which "docker rm --volumes" leaves behind once Compose has replaced their container: a
# year of sales in local/measure is almost 5 GB. But not what the tools have downloaded: Terraform's provider for AWS
# alone is 700 MB.
mapfile -t volumes < <(
  {
    ours volume ls --quiet
    docker volume ls --quiet --filter name=instance-pos-local-data
    [ ${#containers[@]} -eq 0 ] || docker inspect "${containers[@]}" \
      --format '{{range .Mounts}}{{if eq .Type "volume"}}{{println .Name}}{{end}}{{end}}'
  } | sort --unique | grep --invert-match --line-regexp --extended-regexp 'pos_terraform|'
)
mapfile -t networks < <(ours network ls --format '{{.Name}}')

[ ${#containers[@]} -eq 0 ] || run docker rm --force "${containers[@]}"
[ ${#networks[@]} -eq 0 ] || run docker network rm "${networks[@]}"
[ ${#volumes[@]} -eq 0 ] || run docker volume rm "${volumes[@]}"
run rm -rf .local

# Gradle keeps up to a gigabyte ready for the next build.
run ./gradlew --quiet --stop
