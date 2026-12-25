#!/usr/bin/env bash
# Checks everything that is not the code of a program: the infrastructure, the alerts, the scripts and the images, and
# whether a secret got in somewhere. It needs no account and leaves nothing behind. Part of ci/check.sh, in the container
# with the tools.
set -euo pipefail
cd "$(dirname "$0")/.."

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
export TF_PLUGIN_CACHE_DIR=${TERRAFORM_DATA:-$work}/providers
mkdir -p "$TF_PLUGIN_CACHE_DIR"

# Terraform writes beside the configuration, so it works on a copy.
cp -R infra monitoring "$work"

# The modules with tests, and the configurations. The modules are tried with the provider that the platform has.
modules=()
for tests in "$work"/infra/modules/*/tests; do
  modules+=("$(dirname "$tests")")
  cp infra/platform/.terraform.lock.hcl "$(dirname "$tests")"
done
configurations=("$work/infra/account" "$work/infra/jenkins" "$work/infra/platform")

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
  local settings=() environment
  # The tests of a configuration are about its real settings: production, or the account with the tools.
  for environment in prod tools; do
    [ ! -f "$1/environments/$environment.tfvars" ] || settings=("-var-file=environments/$environment.tfvars")
  done
  terraform -chdir="$1" test -no-color "${settings[@]}"
}

alerts() {
  local file
  for file in local aws; do
    promtool check config --syntax-only "monitoring/prometheus/$file.yaml"
  done
  promtool check rules monitoring/prometheus/rules/*.yaml
  promtool test rules monitoring/prometheus/tests/*.yaml
  amtool check-config monitoring/alertmanager/alertmanager.yaml
}

# Whoever is woken up by an alarm is sent to a section of the runbook, so it has to be there.
runbook() {
  local section missing=0
  while read -r section; do
    grep --quiet --line-regexp --fixed-strings "## $section" docs/runbook.md \
      || { echo "docs/runbook.md has no section \"$section\""; missing=1; }
  done < <(
    grep --recursive --no-filename --only-matching --perl-regexp 'Runbook: \K[^"]+' infra/modules
    grep --recursive --no-filename --only-matching --perl-regexp '^ +runbook: \K.+' monitoring/prometheus/rules
  )
  return $missing
}

# Docker gives every network a range of addresses that is free on the machine. One that is fixed here is taken on
# somebody's machine, by another project or a VPN, and nothing starts there. In your own compose.override.yaml it may be.
networks() {
  ! grep --recursive --line-number --include='*compose*.yaml' --exclude=compose.override.yaml \
    --exclude-dir={node_modules,build,.local} --extended-regexp 'subnet:|ip_range:|ipv[46]_address:' .
}

for directory in "${modules[@]}" "${configurations[@]}"; do
  start "terraform-$(basename "$directory")" terraform_tests "$directory"
done
start terraform-format terraform fmt -check -recursive -diff infra
start tflint tflint --chdir=infra --recursive --config="$PWD/infra/.tflint.hcl" --format=compact
# Without the folders that the other checks write to at the same time: if one is gone when Trivy gets there, it gives up.
start trivy trivy config --quiet --exit-code 1 --severity HIGH,CRITICAL --ignorefile .trivyignore.yaml \
  --skip-dirs '**/build,**/.gradle,**/.kotlin,**/node_modules,**/dist,**/test-results,**/.terraform,.local' .
start alerts alerts
start scripts shellcheck --external-sources ci/*.sh local/*.sh
start images hadolint api/Dockerfile ci/tools/Dockerfile ci/jenkins/Dockerfile local/aws/Dockerfile
start runbook runbook
start networks networks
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
