#!/usr/bin/env bash
# Checks everything that is not the code of a program: the infrastructure, the scripts and the images, and whether a
# secret got in somewhere. It needs no account and leaves nothing behind. Part of ci/check.sh, in the container with the
# tools.
set -euo pipefail
cd "$(dirname "$0")/.."

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
export TF_PLUGIN_CACHE_DIR=${TERRAFORM_DATA:-$work}/providers
mkdir -p "$TF_PLUGIN_CACHE_DIR"

# Terraform writes beside the configuration, so it works on a copy.
cp -R infra "$work"

# The modules with tests, and the configurations. The modules are tried with the provider that the platform has.
modules=()
for tests in "$work"/infra/modules/*/tests; do
  modules+=("$(dirname "$tests")")
  cp infra/platform/.terraform.lock.hcl "$(dirname "$tests")"
done
configurations=("$work/infra/account" "$work/infra/platform")

# One after the other, because they share the folder that the provider is downloaded to.
for directory in "${modules[@]}" "${configurations[@]}"; do
  terraform -chdir="$directory" init -backend=false -input=false -lockfile=readonly > "$work/init.log" 2>&1 \
    || { cat "$work/init.log" >&2; exit 1; }
done

declare -A parts
start() {
  local name=$1
  shift
  "$@" > "$work/$name.log" 2>&1 &
  parts[$name]=$!
}

terraform_tests() {
  terraform -chdir="$1" validate -no-color
  local settings=()
  # The tests of a configuration are about its real settings.
  [ ! -f "$1/environments/prod.tfvars" ] || settings=(-var-file=environments/prod.tfvars)
  terraform -chdir="$1" test -no-color "${settings[@]}"
}

for directory in "${modules[@]}" "${configurations[@]}"; do
  start "terraform-$(basename "$directory")" terraform_tests "$directory"
done
start terraform-format terraform fmt -check -recursive -diff infra
start tflint tflint --chdir=infra --recursive --config="$PWD/infra/.tflint.hcl" --format=compact
# Without the folders that the other checks write to at the same time: if one is gone when Trivy gets there, it gives up.
start trivy trivy config --quiet --exit-code 1 --severity HIGH,CRITICAL --ignorefile .trivyignore.yaml \
  --skip-dirs '**/build,**/.gradle,**/.kotlin,**/node_modules,**/dist,**/test-results,**/.terraform,.local' .
start scripts shellcheck --external-sources ci/*.sh
start images hadolint api/Dockerfile ci/tools/Dockerfile
start workflows actionlint .github/workflows/*.yml
start secrets gitleaks dir --no-banner --redact --config .gitleaks.toml .

failures=0
for name in "${!parts[@]}"; do
  if wait "${parts[$name]}"; then
    echo "ok      $name"
  else
    echo "FAILED  $name"
    cat "$work/$name.log"
    failures=$((failures + 1))
  fi
done
[ $failures -eq 0 ] || { echo "$failures of the checks failed" >&2; exit 1; }
