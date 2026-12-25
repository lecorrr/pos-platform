#!/usr/bin/env bash
# Runs a command in one of the pipeline's containers, so that Docker is all that a machine needs for it:
#
#   ci/run.sh staging tools terraform version
#
# The scripts in here that need the tools come to this one by themselves. The environment decides what is behind the
# containers: "local" is the emulator on this machine, see compose.yaml. All others are accounts of AWS, see
# ci/compose.yaml.
set -euo pipefail
cd "$(dirname "$0")/.."

[ $# -ge 2 ] || { echo "Usage: ci/run.sh <environment> [options] tools|simulator|browser [command]" >&2; exit 2; }
export POS_ENVIRONMENT=$1
compose=(docker compose --progress quiet)
[ "$1" = local ] || compose+=(--file ci/compose.yaml)
options=(--rm --no-deps)
# Only somebody at a terminal can be asked whether a plan is right, and wants colours.
[ -t 0 ] && [ -t 1 ] || options+=(--no-TTY --env TF_CLI_ARGS=-no-color)
exec "${compose[@]}" run "${options[@]}" "${@:2}"
