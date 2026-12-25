# pos-platform

[![check](https://github.com/lecorrr/pos-platform/actions/workflows/check.yml/badge.svg)](https://github.com/lecorrr/pos-platform/actions/workflows/check.yml)

Software for a chain of stores in the US: tills that go on selling when the network is gone, a server
that takes over what they did, and a page for the people who run the stores.

A till works out every sale by itself, writes it to its own disk, and hands it over when it can. By then
the customer has left with the goods, so the server never says no. It does the sums again, and shows a
person what does not add up: a price that was changed at the till, a card payment that never reached the
bank, a drawer with money missing.

- **Selling:** promotions, loyalty points, sales tax by state and city, cash and card, refunds at any till
- **After the sale:** receipts on the customer's phone, shifts and drawers, the files of the card
  processor compared with the sales, reports
- **Around it:** AWS with Terraform, a Jenkins that sets itself up, monitoring with alarms that name their
  page in the runbook

![The back office, open at the discrepancies: a card payment that was not paid out, one that was paid out without a sale, one with another amount, and drawers in which money is missing](docs/images/discrepancies.png)

The backend is Kotlin and Java on Spring Boot, the page is React. One command runs all of it on a laptop,
with the same Terraform that is meant for AWS, on an emulator.

```mermaid
flowchart LR
    till([Tills]) -->|journals| cdn[CloudFront<br>and firewall]
    office([Back office]) --> cdn
    customer([Customer's phone]) -->|receipt| cdn
    cdn --> api[API<br>two instances, EC2]
    cdn --> s3[(S3)]
    api --> db[(PostgreSQL<br>RDS)]
    api --> receipts[[receipts]] --> page[Receipts<br>Lambda] --> s3
    office -->|settlement file| s3
    s3 --> settlements[[settlements]] --> api
    jenkins([Jenkins]) -->|Terraform| operator[Operator<br>Lambda] -->|migrates| db
```

Boxes with double edges are SQS queues, each with a dead-letter queue.

## What it has been through

On 25 December 2026, on a desktop with 24 processors, with release 0.1.3:

| | |
|---|---|
| Far too much load | 96 tills sold as fast as they could. Their power failed 1,660 times, strangers tried every door, and hundreds of requests never ended. They served 84,585 customers in 98 seconds. The last receipts were ready within eleven minutes, because the emulator makes about 150 of them a second |
| Six failures while tills sell | An instance is killed, the database freezes, the function for the receipts loses its rights, a release goes out and back, the database is lost and restored, its passwords change. The shops went on selling every time |
| A busy day | 24 tills with a customer a second. A sale was handed over after 10 ms (median), and after 75 ms at the slowest percent |

After each of them the books of every chain agreed with those of the server: every sale was there, once.
[docs/drills.md](docs/drills.md) and [docs/performance.md](docs/performance.md) have the details, and what went wrong
before it held.

## Run it

Needs Linux, Docker 25 or newer with Compose, 8 GB of memory and 20 GB of disk for it, Java 21, and Node 22.22 or
newer. The ports 3000, 4566, 9090 and 9093 have to be free. It has been tried on Ubuntu 24.04 and 26.04. Nobody has
tried it on macOS or Windows, and the scripts use options of GNU tools.

```bash
make up        # builds everything and starts it: about five minutes
make demo      # three stores sell for two weeks, with power cuts and mistakes, and everything has to add up
make e2e       # clicks through the back office in a real browser
make drills    # breaks it in six ways while the tills sell: about a quarter of an hour
make stress    # far too much load, then the drills, and a list of what held at the end: half an hour
```

`make demo` prints an address, a name and a password to sign in with. `make` lists the other commands.
Two of them give your machine back:

```bash
make down      # stops everything and forgets its data: the memory is free again
make purge     # also deletes the images, volumes and builds: the disk is free again
```

After a restart of your machine, `make down` comes before the next `make up`, because the emulator does not
remember what it had built.

### A till by hand

Under *Stores* in the back office, "Add a register" shows a code that works once. The till asks your machine where
`pos.localhost` is, and most Linux desktops know. If `getent hosts pos.localhost` prints nothing, `/etc/hosts` needs
the line `127.0.0.1 pos.localhost`.

```bash
./gradlew -q :register:installDist
```

```bash
alias till="register/build/install/pos-till/bin/pos-till"
```

```bash
till enrol http://pos.localhost:4566 CODE
```

```bash
till open Ada 100.00
```

```bash
till prices
```

`till sell MUG-BLUE=2 --cash 40` sells two mugs, `till refund` with the code on the receipt takes them back, and
`till close 100.00` counts the drawer. Pull the plug with `docker compose pause aws`, and it goes on selling.

## What is inside

| | |
|---|---|
| `pricing` | What a cart costs, in Java without a framework. The till and the server run the same package. Mutation tests: every one of 105 planted mistakes is noticed |
| `register`, `simulator` | The till, and a chain of stores that trades with real tills while their power fails. It keeps books of its own and compares them with the server's |
| `api` | Spring Boot 4 on Java 21, 43 operations from two OpenAPI files, PostgreSQL with row-level security between merchants |
| `functions` | Two Lambda functions: one makes the pages of the receipts, the other is the only program that may change the schema |
| `backoffice` | React and TypeScript, its types generated from the same contract |
| `infra` | Terraform for three kinds of AWS account: network, Auto Scaling group, RDS, SQS, Lambda, CloudFront, Route 53, firewall, alarms. With tests |
| `ci` | Jenkins as code: a pipeline that checks, builds once and deploys, and a job that a person starts for production |
| `monitoring` | Prometheus, Alertmanager and Grafana, with one objective for the tills and alerts on how fast it is being missed |

No shop uses it. The merchants, their sales and the files of the card processor come from the simulator, and it has only
run in Docker, with an emulator in the place of AWS. Not done yet:

- **It has never run on the real AWS.** [docs/aws.md](docs/aws.md) says how to set it up, and what the emulator
  could not show.
- The till is a command line. There is no screen for it, no scanner, and the card terminal is simulated.
- Goods sold by weight, promotions with a start date, accounts for cashiers, a day that ends after midnight.
- Importing products from a file in the back office. The API takes 5,000 at a time.

## More

- [ARCHITECTURE.md](ARCHITECTURE.md): the idea, modules, threat model, decisions
- [docs/drills.md](docs/drills.md): what happened when it was broken on purpose
- [docs/performance.md](docs/performance.md): how fast it is, and what made it faster
- [docs/costs.md](docs/costs.md): what it would cost a month, and what keeps that low
- [docs/aws.md](docs/aws.md): setting it up on AWS, step by step
- [docs/jenkins.md](docs/jenkins.md): the two pipelines
- [docs/runbook.md](docs/runbook.md): what to do when an alarm rings
- [docs/kotlin-notes.md](docs/kotlin-notes.md): Kotlin, for somebody who comes from Java
- [CONTRIBUTING.md](CONTRIBUTING.md): one command that checks everything, and the rules of the code

MIT license.
