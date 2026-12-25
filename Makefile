# What can be done with this repository. It needs Docker with Compose, Java 21 and Node 22.22 or newer.

.DEFAULT_GOAL := help
.PHONY: help check check-code check-page check-configuration format

help: ## Show this
	@awk 'BEGIN { FS = ":.*## " } /^[a-z0-9-]+:.*## / { printf "%-20s %s\n", $$1, $$2 }' $(MAKEFILE_LIST)

check: check-code check-page check-configuration ## Everything the pipeline checks, faster with "make -j3 check"

check-code: ## The code: format, warnings, tests against a real PostgreSQL, coverage, mutations
	ci/check.sh code

check-page: ## The back office: contract, format, types, tests
	ci/check.sh page

check-configuration: ## Terraform, scripts, images, and a search for secrets
	ci/check.sh configuration

format: ## Format everything
	./gradlew --quiet spotlessApply
	cd backoffice && npm run --silent format
	docker run --rm --user "$$(id -u):$$(id -g)" --volume "$(CURDIR):/work" pos-tools:local terraform fmt -recursive infra
