#!/usr/bin/env bash
# Starts a Jenkins on this machine. It builds what is committed here and deploys it to the running platform: the
# emulator takes the place of staging and of production. See "make jenkins" and docs/jenkins.md.
set -euo pipefail
cd "$(dirname "$0")/.."

git rev-parse --quiet --verify HEAD > /dev/null || { echo "Commit something first: Jenkins builds commits" >&2; exit 1; }

export JENKINS_HOME=$PWD/.local/jenkins
export JENKINS_ADMIN_PASSWORD_FILE=$PWD/.local/jenkins-password
mkdir -p "$JENKINS_HOME"
[ -s "$JENKINS_ADMIN_PASSWORD_FILE" ] || (umask 077 && openssl rand -hex 12 | tr -d '\n' > "$JENKINS_ADMIN_PASSWORD_FILE")

JENKINS_USER=$(id -u):$(id -g)
# As it is inside a container, which is not the same everywhere.
DOCKER_GROUP=$(ci/run.sh local tools stat --format %g /var/run/docker.sock)
POS_PLATFORM=linux/$(docker version --format '{{.Server.Arch}}')
export JENKINS_USER DOCKER_GROUP POS_PLATFORM
export POS_REPOSITORY=file:///repository POS_STAGING=local POS_PRODUCTION=local POS_DEPLOY_TO=local

docker compose --file ci/jenkins/compose.yaml --file ci/jenkins/compose.local.yaml \
  --progress quiet up --build --detach --wait
echo "Jenkins is at http://localhost:8081. Sign in as admin with the password $(cat "$JENKINS_ADMIN_PASSWORD_FILE")"
