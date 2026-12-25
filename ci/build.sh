#!/usr/bin/env bash
# Builds a release, once. What this leaves in build/release and in the image pos-api:<release> is what every
# environment gets.
#
#   ci/build.sh 1.4.0-3f2a9c1 linux/arm64
set -euo pipefail
cd "$(dirname "$0")/.."

release=${1:?Usage: ci/build.sh <release> [platform of the image]}
platform=${2:-linux/arm64}
out=build/release

./gradlew --quiet :api:bootJar lambdaZip "-PposVersion=$release"
(cd backoffice && npm ci --no-audit --no-fund --silent && npm run --silent build)

rm -rf "$out"
mkdir -p "$out"
cp functions/*/build/lambda/*.zip "$out/"
cp -R backoffice/dist "$out/office"
# Without a statement of its origin the image is one manifest and not a list, which is all that Lambda and ECR need.
docker build --quiet --platform "$platform" --provenance=false --tag "pos-api:$release" --file api/Dockerfile . > /dev/null
echo "Built $release for $platform"
