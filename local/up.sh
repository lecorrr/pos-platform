#!/usr/bin/env bash
# Starts everything on this machine from nothing: the emulator, an account in it that is prepared like a real one, the
# platform with a release that ci/build.sh has built, and its monitoring. See "make up".
set -euo pipefail
cd "$(dirname "$0")/.."

release=${1:?Usage: local/up.sh <release>}
mkdir -p .local

# The emulator forgets everything when it stops, for instance with the machine. The functions and the database that it
# had started before would only be in the way of the new ones.
if [ -n "$(docker ps --all --quiet --filter network=pos --filter label=ministack)" ] \
  || [ -n "$(docker volume ls --quiet --filter name=instance-pos-local-data)" ]; then
  echo "Something of an earlier start is still there. \"make deploy\" brings a new release to a running platform," >&2
  echo "and \"make down\" clears the way for a new start." >&2
  exit 1
fi

echo "== The emulator of AWS"
docker compose --progress quiet build tools aws
docker compose --progress quiet up --detach --wait aws

echo "== The account, see infra/account"
ci/prepare-account.sh local -auto-approve > .local/account.log 2>&1 || { tail -n 40 .local/account.log >&2; exit 1; }

echo "== The platform, see infra/platform (about three minutes)"
ci/publish.sh local "$release"
ci/deploy.sh local "$release" > .local/deploy.log 2>&1 || { tail -n 40 .local/deploy.log >&2; exit 1; }

echo "== The monitoring"
monitoring=(prometheus alertmanager grafana)
start_monitoring() {
  docker compose --progress quiet up --detach --wait --force-recreate "${monitoring[@]}" && return
  for service in "${monitoring[@]}"; do
    case $(docker compose ps --all --format '{{.State}} {{.Health}}' "$service") in
      "running healthy" | "running starting") ;;
      *) docker compose logs --tail 20 "$service" ;;
    esac
  done >&2
  return 1
}
# Grafana does not always survive its first start. Many of its parts write to the new database at once, and when that is
# locked for too long it gives up, or never answers: https://github.com/grafana/grafana/issues/126013. The next start is
# as good as any.
start_monitoring || {
  echo "The monitoring did not get ready. Once more." >&2
  start_monitoring
} || {
  echo "The platform is up and can be used, only its monitoring is not ready. To try that again:"
  echo "  docker compose up --detach --wait --force-recreate ${monitoring[*]}"
  exit 1
} >&2

cat << 'EOF'

The platform is up:
  http://pos.localhost:4566   the back office. "make demo" makes somebody who can sign in
  http://localhost:3000       Grafana
  http://localhost:9090       Prometheus
  http://localhost:9093       Alertmanager
"make down" stops it and frees the memory.
EOF
