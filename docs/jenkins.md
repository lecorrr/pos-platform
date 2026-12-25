# Jenkins

Two jobs, and both only call scripts in `ci/` that also run on your machine. A broken Jenkins keeps nobody from
deploying.

| Job | Starts | Does |
|---|---|---|
| "Check every branch, release main" ([Jenkinsfile](../Jenkinsfile)) | for every commit, which it looks for once a minute | Checks code, page and configuration side by side. On `main` it goes on: builds once, looks for known holes, deploys to staging, lets a chain of stores sell there, clicks through the back office, and puts the release into the account of production |
| "Deploy a release" ([deploy.Jenkinsfile](../ci/jenkins/deploy.Jenkinsfile)) | when a person starts it, with an environment and the name of a release | Shows what Terraform would change, waits up to two hours for a yes, and then does exactly that. If anything has changed in between, Terraform refuses |

So production only ever gets something that has passed on staging, and never without a person. Going back is the second
job with the release of before.

## On your machine

```bash
make jenkins
```

It builds what you have committed on `main`, and the emulator takes the place of staging and production. So `make up`
comes first. Without a commit there is nothing to build, and it says so.

It prints the address and the password. Everything it keeps is in `.local/jenkins`, and `make down` stops it.

Builds, tests and databases of a run all happen on your machine at the same time, beside the platform. At its peak all
of it together takes about 10 GB of memory. On four processors a run is through after ten minutes, or after five if no
code has changed.

## On AWS

`ci/prepare-account.sh tools` makes the machine, see [aws.md](aws.md#2-jenkins). Nobody can connect to it from outside,
not even you. Session Manager makes a tunnel, with credentials for its account:

```bash
aws ssm start-session --document-name AWS-StartPortForwardingSession \
  --parameters '{"portNumber": ["8081"], "localPortNumber": ["8081"]}' \
  --target "$(ci/terraform.sh tools jenkins output -raw instance)"
```

Then it is at http://localhost:8081. The name is `admin`, the password:

```bash
aws secretsmanager get-secret-value --secret-id jenkins/admin --query SecretString --output text
```

It has no keys of AWS either. The machine has a role, and that role may take on the one of the pipeline in the accounts
of staging and production, which can do what `infra/platform` needs and not more.

## Changing it

Everything is in [ci/jenkins](../ci/jenkins): settings and jobs in `jenkins.yaml`, plugins with their versions in
`plugins.txt`, programs in the `Dockerfile`. What somebody clicks together in the browser is gone after the next
start.

On your machine `make jenkins` takes over the change. On AWS, in a session on the machine:

```bash
cd /opt/pos-platform/ci/jenkins && sudo git pull && sudo docker compose up --build --detach
```

A new machine gets there by itself. It is the same as the old one, except for the builds of the past.

## When a build is red

| Stage | On your machine |
|---|---|
| Code, Page, Configuration | `ci/check.sh code`, `ci/check.sh page`, `ci/check.sh configuration` |
| Build | `ci/build.sh <release>`, and `ci/scan.sh <release>` for a library with a known hole. Take the new version of it, or an exception with a reason and a date in `.trivyignore.yaml` |
| Staging | The end of the log has the reason. The release of before is still there or has come back by itself |
| End-to-end test | What the browser saw is attached to the build as `trace.zip`. Open it at [trace.playwright.dev](https://trace.playwright.dev) |
| "Deploy a release" says that the plan is stale, or gone | Something else was deployed since. Start it again |
