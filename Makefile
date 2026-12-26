# What can be done with this repository. Everything runs on your own machine and needs Docker with Compose, Java 21 and
# Node 22.22 or newer. Nothing in here talks to the real AWS: that is what Jenkins and ci/ are for.

.DEFAULT_GOAL := help
.PHONY: help up demo deploy e2e drills stress jenkins reports load check check-code check-page check-configuration format down purge

# Every build is a release of its own, because one that is out never changes.
RELEASE ?= local-$(shell date +%m%d-%H%M%S)
RELEASE := $(RELEASE)
PLATFORM ?= linux/$(shell docker version --format '{{.Server.Arch}}')

help: ## Show this
	@awk 'BEGIN { FS = ":.*## " } /^[a-z0-9-]+:.*## / { printf "%-20s %s\n", $$1, $$2 }' $(MAKEFILE_LIST)

up: ## Start the whole platform here: AWS in an emulator, two instances of the API, monitoring
	ci/build.sh $(RELEASE) $(PLATFORM)
	local/up.sh $(RELEASE)

demo: ## Let a chain of stores sell for two weeks, and check that everybody's numbers agree
	local/demo.sh

deploy: ## Build what is here now and roll it out to the running platform
	ci/build.sh $(RELEASE) $(PLATFORM)
	ci/publish.sh local $(RELEASE)
	ci/deploy.sh local $(RELEASE)

e2e: ## Let a new merchant sell on the running platform, and click through the back office in a real browser
	docker compose pull --policy missing browser
	ci/e2e.sh local

drills: ## Break the running platform in several ways and watch it recover
	local/drills.sh

stress: ## Far too much load for the running platform, then the drills, then a list of what held: half an hour
	local/stress.sh

jenkins: ## Start a Jenkins that builds your commits and deploys them to the running platform
	local/jenkins.sh

reports: ## Measure how fast the reports are on a year of sales
	ci/build.sh $(RELEASE) $(PLATFORM)
	local/reports.sh $(RELEASE)

load: ## Measure how many tills one instance of the API can take
	ci/build.sh $(RELEASE) $(PLATFORM)
	local/load.sh $(RELEASE)

check: check-code check-page check-configuration ## Everything the pipeline checks, faster with "make -j3 check"
	@echo "Everything is in order"

check-code: ## The code: format, warnings, tests against a real PostgreSQL, coverage, mutations
	ci/check.sh code

check-page: ## The back office: contract, format, types, tests
	ci/check.sh page

check-configuration: ## Terraform, alerts, scripts, images, and a search for secrets
	ci/check.sh configuration

format: ## Format everything
	./gradlew --quiet spotlessApply
	cd backoffice && npm run --silent format
	docker run --rm --user "$$(id -u):$$(id -g)" --volume "$(CURDIR):/work" pos-tools:local terraform fmt -recursive infra

down: ## Stop everything and forget its data. The memory is free again
	local/down.sh

purge: ## The same, and delete images, volumes and everything that was built. The disk is free again
	local/purge.sh
