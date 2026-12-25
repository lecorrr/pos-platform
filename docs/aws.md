# Setting it up on AWS

**Nobody has done this yet.** The same Terraform configuration has built everything in an emulator that
checks every role's rights, and its tests cover the settings of production. At the end is a list of what
the emulator could not show. What it costs is in [costs.md](costs.md): about 400 dollars a month for
everything, or 90 for staging alone, which is 3 dollars a day.

It takes about two hours, most of them waiting. You need:

- three AWS accounts on the paid plan, best as members of one organization: one for Jenkins, one for
  staging, one for production. For a first look staging is enough, see [Without
  Jenkins](#without-jenkins);
- a domain;
- this repository on GitHub, or somewhere else where Jenkins can read it without a password;
- Docker, the AWS CLI and Java 21 on your machine.

A new account may only run a few processors at once. Ask for at least 16 in the console, under Service
Quotas, EC2, "Running On-Demand Standard instances". It is free, and usually granted within a day.

## Credentials

The scripts in `ci/` work in containers. Whoever is not Jenkins brings credentials along in the
environment, and they expire after some hours. Sign in as an administrator of the account in question,
for example with IAM Identity Center:

```bash
aws sso login --profile staging-admin
```

```bash
eval "$(aws configure export-credentials --profile staging-admin --format env)"
```

Terraform stops if these are for another account than the one you name: every environment knows its number.

## 1. Your own names

These are placeholders in the repository:

| What | Where |
|---|---|
| The account numbers `111111111111` (Jenkins), `222222222222` (staging), `333333333333` (production) | `ci/aws-config`, `infra/*/environments/*.tfvars` |
| `example.com` and the hosts in it | `infra/account/environments`, `infra/platform/environments` |
| `oncall@example.com`, who gets the alarms and the news about the bill | the same |
| `https://github.com/example/pos-platform.git` | `infra/jenkins/environments/tools.tfvars` |

```bash
grep -rnE '1{12}|2{12}|3{12}|example\.com|example/pos' ci/aws-config infra/*/environments
```

Commit that. The files hold no secrets, only names.

## 2. Jenkins

With credentials for its account. It comes first, because the other two trust its role by name, and AWS
refuses to trust somebody who does not exist.

```bash
ci/prepare-account.sh tools
```

It makes a bucket for Terraform's state, shows a plan and asks for a yes. After that the machine starts by
itself and is ready in about ten minutes. How to get to it is in [jenkins.md](jenkins.md).

## 3. The accounts

Once with credentials for staging, and once with those for production:

```bash
ci/prepare-account.sh staging
```

```bash
ci/prepare-account.sh prod
```

Each prints four name servers. Those of production go to the registrar of your domain. Those of staging go
into `delegated_zones` in `infra/account/environments/prod.tfvars`; then run the last command again. Before
you go on, both have to answer, which can take an hour:

```bash
dig +short NS example.com staging.example.com
```

Otherwise the next step waits for a certificate that cannot come.

## 4. The first release

Push to `main`. Jenkins checks it, builds it, deploys it to staging, sells there for three days of simulated
time and puts it into the account of production. The first time takes about half an hour, because the
database and CloudFront are made from nothing.

AWS then sends a letter to `alarm_email`. Without a click on its link nobody hears of an alarm.

Production starts the same way as every release after it: the job "Deploy a release", with `prod` and the name of
the release. It shows the plan and waits for a yes.

## 5. The first merchant

```bash
ci/create-merchant.sh prod "Corner Coffee" "Ada Byron" ada@example.com
```

It prints an address where the owner chooses a password. After that everything happens in the office: a
store, taxes, products, a till. The code for the till goes to whoever sets it up:

```bash
./gradlew :register:installDist
```

```bash
register/build/install/pos-till/bin/pos-till enrol https://pos.example.com <code>
```

## Without Jenkins

Everything it does are scripts that run on your machine too. With credentials for staging, after step 3
(put your own role into `pipeline_principals`, since there is no `jenkins` to trust):

```bash
RELEASE=$(ci/release-name.sh); echo "$RELEASE"
```

```bash
ci/build.sh "$RELEASE" linux/arm64 && ci/publish.sh staging "$RELEASE"
```

```bash
ci/deploy.sh staging "$RELEASE"
```

## What only the real AWS can show

The emulator has these on paper only, or not at all. After the first deployment to staging, look at each:

- **Instances.** The local containers get their settings from Terraform, but nothing has run
  `infra/modules/api/start.sh.tftpl` on a real Amazon Linux with a real role.
- **CloudFront's way to the load balancer** (VPC origin). It needs a certificate on the load balancer for
  a name that is in no DNS. The configuration follows AWS's
  [documentation](https://docs.aws.amazon.com/AmazonCloudFront/latest/DeveloperGuide/private-content-vpc-origins.html).
- **The rollout** that turns back by itself. `ci/await-rollout.sh` has seen only one that succeeded at once.
- **The rights of the pipeline.** The emulator checks them, but less strictly than AWS: conditions such as
  the boundary for roles may behave differently. A refusal names the action that is missing.
- **TLS to the database**, and that its certificate matches.
- **The start of the receipts function from a snapshot** (SnapStart).
- **The managed rules of the firewall.** They may take an honest request for an attack. Look at what they
  have counted, in the console under WAF, before you rely on them.
- **The restore** in [runbook.md](runbook.md#restoring-the-database). The drill does it with PostgreSQL's
  own tools.
- **The bill.**

## Taking it down

Staging can go with one command. In production Terraform refuses to delete the database while
`is_protected` is on, which is its purpose.

```bash
ci/terraform.sh staging platform destroy -var release=none
```

Buckets with something in them have to be emptied by hand first.
