#!/usr/bin/env bash
# Prints what a build of this commit is called: the newest version in CHANGELOG.md and the commit, such as
# 1.4.0-3f2a9c1. The commit is what counts, because a release is its code and its infrastructure together.
set -euo pipefail
cd "$(dirname "$0")/.."

version=$(sed -n 's/^## \([0-9][0-9.]*\).*/\1/p' CHANGELOG.md | head -n 1)
echo "${version:?CHANGELOG.md has no version}-$(git rev-parse --short=7 HEAD)"
