# Architecture

One idea carries the rest: **the till's journal is the truth about what happened in the shop.** By the
time the server hears of a sale, the customer has left with the goods. So the server never refuses one.
It records it, and if something about it is wrong, a person gets to see that.

Five things must never happen, whatever breaks:

1. A sale that a customer has a receipt for is lost, or counted twice.
2. A shop cannot sell because the network, the server or the card terminal is away.
3. A card is charged for a sale that is in no journal, and nobody hears of it.
4. One merchant sees or changes anything of another.
5. Something that does not add up is corrected or dropped without a person seeing it.

What it is built for:

| | |
|---|---|
| How much | The rush hour of almost 5,000 tills is 81 sales a second. One instance and the database, with two processors each, take that with less than half of them ([measured](docs/performance.md)) |
| How big | A chain with 1,000 sales a day fills 1.2 GB a year. A till sends up to 200 entries or 2 MB at a time, any request has at most 4 MB, a settlement file 10 MB |
| How fast | A sale reaches the books 23 ms after the till has sent it (median). The customer does not wait for that |
| How reliable | 999 of 1,000 requests of the tills succeed, over 30 days. The one that fails is a sale that shows up later |
| How long without the server | A shop sells until the disk of its till is full. Only what concerns points, and returning what another till sold, have to wait |
| After the loss of the database | It is restored to any minute of the last 14 days. The tills keep 90 days of their journals, and hand over again what is missing |

## Modules

| Module | Owns | May use |
|---|---|---|
| `pricing` (Java) | What a cart costs: promotions, points, sales tax, cash rounding, the share of a refund. No files, network, database or clock | nothing here |
| `shared` | What the API and a function both need: the message that becomes a receipt, secret tokens | nothing here |
| `schema` | The tables, as Flyway migrations, and what only their owner may do: migrate, sign up a merchant, clean up after a restore | `shared` |
| `contracts` | The two APIs in OpenAPI: `register.yaml` for tills, `office.yaml` for the page. Server, till and page generate their types from them | nothing here |
| `api` (Spring Boot) | The server | `pricing`, `shared`, `contracts`; `schema` in tests only |
| `functions/receipts` | Lambda: makes a page of each receipt | `shared` |
| `functions/operator` | Lambda: the only program with the password of the database owner | `schema` |
| `register` | The till: journal, prices, card terminal, handing over. A command line stands in for the screen | `pricing`, `contracts` |
| `simulator` | A chain of stores that trades through the real tills, and compares its own books with the server's | `register`, `contracts` |
| `backoffice` (React) | The page for owners and managers | `contracts` |
| `infra` | Terraform: `account` (once per AWS account), `platform` (one environment), `jenkins` (the build machine) | the built artifacts |

`pricing` is in Java and the rest in Kotlin on purpose: the same package runs in the till and on the
server, and it has to stay readable for whoever knows only one of the two languages.

Inside the API each package owns its tables. `ArchitectureTest` fails the build if one uses another that
is not in this table, or if there is a cycle.

| Package | Owns | May use |
|---|---|---|
| `platform` | Database access, transactions bound to a merchant, error format, outbox, audit log | nothing here |
| `access` | Who is calling: users, sessions, tills and their tokens | `platform`, as all below |
| `stores` | Stores and tills | `access` |
| `catalog` | Products, promotions, taxes, and the price book in versions | `access` |
| `discrepancies` | What a person has to look at | `access` |
| `journal` | Takes over the journals of the tills, in order and each entry once | `access`, `discrepancies` |
| `sales` | Sales and refunds | the above without `stores` |
| `shifts`, `loyalty`, `settlements` | Drawers, points, files of the card processors | `access`, `discrepancies`, `journal`, `sales` |
| `receipts` | Hands each receipt to the queue | `journal`, `sales` |
| `reports` | Reads, and owns nothing | `access` |

`sales` does not know who is interested in a sale. It publishes an event inside the transaction, and
`shifts`, `loyalty`, `settlements` and `receipts` listen.

## How a sale reaches the books

1. The till works out the price itself, with its copy of the price book. It writes the sale to its
   journal, a file, and forces it to the disk. Only then does the customer get a receipt. If the power
   fails before that, there was no sale, and a card payment that had begun is cancelled at the next start.
2. When there is a network, the till hands over what is new, up to 200 entries at a time, numbered
   without gaps. A gap is refused with the number that is expected, so the till starts from there.
3. An entry that the server has already is compared by its hash. The same one again is fine, because an
   answer can get lost. A different one under the same number means that two tills use one identity. The
   one that comes second is stopped until a person has looked.
4. Each new entry gets a savepoint of its own. The server works out the price again with the same
   package and the price book of that version. If the two differ, the sale counts as the till made it and
   `PRICE_DIFFERS` is reported.
5. If an entry makes no sense, or the server has a bug, only that entry goes into **quarantine**: it is
   kept, shown to a person, and can be tried again after the next release. The ones behind it go on. Only
   trouble with the database itself fails the batch, and then the till sends it again.

A refund may arrive before its sale, when another till made that one and is still offline. Then it waits
as `REFUND_WITHOUT_SALE`, which closes itself as soon as the sale arrives.

Two such halves can also arrive in the same moment, and neither transaction would see the other. So what
looks for its other half (a refund, a settlement file, an entry that is tried again) takes a lock on the
merchant alone, and everything else shares it. Such an entry gets a transaction of its own, so the other
tills wait for one entry and not for two hundred.

## How prices reach a till

Every change of products, promotions or taxes raises the merchant's version by one, and every row says
for which versions it is valid (`int8range`, kept from overlapping by a temporal key of PostgreSQL 18). A
till asks for what has changed since its version. The answer takes six queries, and all of them see the
same moment (`REPEATABLE READ`), so a till never gets a new price under an old number. The server can
still price a sale from last month, because old versions stay.

## How a settlement is compared

1. The page asks the API for an address to upload the processor's file to. It is signed for five
   minutes, one key, one length and one type. The file never passes through the API.
2. S3 announces the object in a queue, and the API reads the file, in one transaction.
3. Payments and sales are matched by the processor's reference. Three things can be wrong: paid out
   without a sale (`PAID_WITHOUT_SALE`), another amount (`CARD_AMOUNT_DIFFERS`), or a sale that was not
   paid out after three days (`NOT_SETTLED`).

A till may be offline for longer than the processor takes, so either side can be first. Both ask the same
questions when they arrive, and what is answered later closes itself.

## How a receipt reaches the customer

The receipt is saved as a message in the transaction of the sale (`outbox`). Every instance sends what is
there to SQS; if it dies half way, another one does it again after 30 seconds. A function makes a page of
each message and puts it into S3, and CloudFront serves it at an address with 130 random bits. Sending a
message twice makes the same page twice.

## How a release goes out

1. Jenkins builds one image, two functions and one page per commit, and checks them.
2. The same bytes go into the account of the environment. A release is never changed afterwards.
3. Terraform puts the new code into the functions, asks the operator to migrate the schema, and gives the
   instances a new template. The Auto Scaling group replaces them one after the other. If requests fail
   meanwhile, it goes back by itself.
4. The page comes last, so it never asks for something that the API does not know yet.

For some minutes the old release and the new one answer side by side, and each request of a browser may reach
the other one. So each has to read what the other leaves behind for the next request. A session may get
something new in it, but nothing that is there changes. A cursor, which says where the next page of a list
starts, stays exactly as it is.

Going back is deploying the release of before. That works because every migration has to suit it too.
Production only gets releases that have passed on staging, and a person says yes to the plan.

## Where data lives

| Store | What | Why there |
|---|---|---|
| The till's disk | Its journal (90 days), its prices, what is unfinished | The shop has to sell without a network |
| PostgreSQL | Journals as they came, and everything derived from them; users, sessions, outbox, audit log | Transactions across all of it, and the separation of merchants by the database itself |
| S3, `receipts` | The pages (two years) | Read by strangers with a link, and never by the API |
| S3, `settlements` | The processors' files as uploaded | The proof of what was imported |
| S3, `releases` | Functions, pages of the back office, files for monitoring | Built once, deployed from there |
| Secrets Manager | Two passwords of the database | Written by Terraform without being in its state |
| CloudWatch Logs | One line per request, and a copy of the audit log (90 days) | Outlives the database, which matters after a restore |

## When something fails

| Failure | What happens |
|---|---|
| The shop has no network | It sells as before. Finding a member, spending points and refunding the sale of another till need the server. Everything is handed over later |
| The till loses power | Every sale with a receipt is there. A half-written last line is cut off. Anything else that is damaged stops the till, because guessing would lose sales |
| The card terminal does not answer | The payment is cancelled, now or when it answers again. Cash still works |
| An instance dies | The other one goes on. A few requests fail and are tried again |
| The database freezes or moves to the other zone | Requests fail after a few seconds. The tills come back later and later, each at its own moment, so nothing is run over when it returns |
| The function cannot write | Messages are given up after five attempts, and an alarm rings. After it is mended, they go back into the queue |
| Everybody wants a long report at once | Three at a time on each instance, the others wait for up to ten seconds. The tills notice nothing |
| A release fails | The rollout goes back by itself when requests fail. Otherwise the job "Deploy a release" with the release of before |
| The database is lost | It is restored to a point in time. The tills notice that the server knows less than they do, and hand over the rest again |
| A till breaks | A new one takes over its number and goes on from what the server has. What only the broken disk had is lost, unless somebody can read it. Points that it had set aside for a sale stay set aside |

`docs/drills.md` shows six of these happening while the tills sell.

Every call that leaves a program gives up at some point, and only one side tries again:

| Call | Gives up after | What then |
|---|---|---|
| Till to API | 5 seconds without a connection, 30 without an answer | The till tries again, each time a little later and at most a minute apart, and never in step with other tills. An entry that arrives twice counts once |
| Till to card terminal | whatever its driver sets | The payment is cancelled. Until the terminal has said yes to that, the till asks for it again before it does anything else |
| API to PostgreSQL | 3 seconds without a connection, 25 for a statement | The caller hears "try again", and nothing has happened. Only if the connection breaks at the very end of a change, it may be there all the same. The API does not try again itself |
| API to SQS | what the client of AWS sets | The message is in the outbox still. After 30 seconds the next instance sends it |
| Queue to API, for a settlement file | 5 minutes | It is read again, five times at most. Then it is in the dead-letter queue, and an alarm rings |
| Queue to function, for receipts | 30 seconds for ten messages | What has no page yet comes again, five times at most. If the time runs out, that is all ten, and a second page is the same as the first. Then as above |
| Page to API | what the browser sets | What is only read is asked for twice more. A change is never sent again by itself |

## Threat model

Who sends what: tills hand over journals; owners and managers use the page; processors write the
settlement files, and managers upload them; customers open receipts; Jenkins deploys.

| Threat | Decision |
|---|---|
| A merchant reaches another's data through an id | Each transaction is bound to the merchant of the caller, and PostgreSQL shows only those rows. The application's role does not own the tables and cannot get around this. Tests ask for every kind of object across merchants, and the answer is 404 |
| A new route without a rule | Whatever is not in `SecurityConfig` is closed. Tests walk through every operation in the contracts: without a caller, with the wrong role and with the ids of another merchant |
| A manager does what only an owner may | People, stores, taxes and deleting a customer are checked in the code that does the work. Tests expect 403 |
| Guessing passwords | Argon2id, 15 characters or more, limits per network and per address from one network, the same answer for an unknown address. An address alone is never locked, or anybody could keep an owner out |
| A stolen session | The cookie is `HttpOnly`, `Secure` and `SameSite`; sessions are in the database and end when the user is removed or gets a new password; changes need a CSRF token |
| A stolen till | Its token opens the journal of one till and the prices, and an owner locks it out with one click. Tokens are stored as hashes |
| A cashier gives discounts by changing the till | The server works out every price again and reports the difference |
| A cashier refunds more than was sold | `REFUND_TOO_LARGE`, whichever tills the refunds came from |
| Money is missing in the drawer | The server adds up each shift from its entries and compares it with what was counted |
| A settlement file with rubbish in it | At most 10 MB, and exactly as long as announced. Every line has to fit the format, and one bad line rejects the file, with the reason. So does a day that is yet to come, because the latest day of all files decides which payments are missing |
| A product name with a script in it, on a receipt | Escaped, and the receipts have a host of their own with a policy that allows no scripts |
| Guessing the address of a receipt | 130 random bits. They are in no log of ours: requests are logged by route, not by address |
| Phone numbers in logs | They are only ever in the body of a request. The log has ids |
| Somebody floods the API | The firewall at CloudFront limits each address. The load balancer has no address on the internet. Whoever begins a request and does not go on is given up after ten seconds, and CloudFront closes connections that are slow on purpose. Strangers leave no more in the database than a count of their wrong passwords, for a day |
| Somebody breaks into the API | The image has no shell and no tools, a file system that cannot be written to, and no rights beyond an ordinary user. The role of the instance opens one secret, two queues, one bucket and the image. A request that somebody makes the API send does not get its credentials (IMDSv2) |
| Somebody changes the pipeline | It can only make roles that stay within a limit it cannot touch, and it cannot change its own. Jenkins has no stored keys, and only its machine may take on the pipeline's role |
| A poisoned package, or one with a known hole | Versions are locked, npm releases wait seven days and run no install scripts, downloaded tools have to match a checksum. The pipeline looks up every library and the image in Trivy's database and stops at a serious hole that has a fix |

Accepted: whoever has the link to a receipt can read it, as with paper. A till with a manipulated program
can leave a cash sale out; only counting the goods finds that. Jenkins' machine is as powerful as the
pipeline, so whoever may push to `main` may change staging, but not production without a person.

## Decisions

| Decision | Why | What it costs |
|---|---|---|
| The till prices, the server checks | The other way round, a shop without a network could not sell | One package has to run in both, and the server keeps every version of the prices |
| One journal for each till, and nobody else writes to it | Its entries have an order without a clock that everybody would have to agree on, and there is never anything to merge | What concerns two tills, such as a refund, can arrive in the wrong order, and has to wait for its other half |
| Row-level security in PostgreSQL, forced for the owner too | A query that forgets the merchant finds nothing, instead of everybody's data | Each request needs a transaction that says whose it is |
| Whatever looks for its other half has the merchant for itself | Two halves that arrive in the same moment would not see each other | Refunds of one merchant go one after the other. At full speed, that is the limit |
| No Kafka | The journal is already a log, and it is in the till. One queue per purpose does the rest | Whoever wants to read all of it again reads the database |
| JdbcClient and SQL, no JPA | The interesting parts are single statements that lock or compare, and the rows are never changed as objects | A column that is missing shows in a test and not in the compiler |
| An ordinary thread for each request | On Java 21 virtual ones have stopped the API for good ([what happened](docs/performance.md#virtual-threads-made-it-hang)), and they were no faster: the limit is the database | 200 requests at a time on an instance. That is why none may pause for longer than ten seconds while it arrives |
| Taxes are rounded once per category and sale, and once per jurisdiction and period in the report, with the rates of each sale's version | A tax return is worked out from the taxable total, not from thousands of rounded amounts | The report can be some cents away from the sum of the receipts |
| Points that were spent on a sale do not come back with a refund | The customer gets the money they paid. Points that the sale earned are taken back in proportion | Whoever paid a part with points loses that part |
| EC2 with an Auto Scaling group, not ECS or Kubernetes | One container per instance and one small team. There is nothing to schedule, and a cluster would have to be paid for and kept up to date | A release replaces machines, which takes minutes and not seconds |
| No public load balancer | CloudFront reaches it inside the network through a VPC origin. There is one way in, and the firewall is on it | Nobody can ask an instance directly, not even to find a mistake |
| One NAT gateway in production, although there are two zones | The second one would cost 37 dollars a month | If its zone fails, nothing new starts and receipts wait. Tills keep selling |
| CloudWatch for what AWS sees, Prometheus for what only the application knows. Both report to the same topic | The managed Prometheus and Grafana cost more than the small instance that runs them here | One more machine that needs updates |
| Jenkins as code, with nothing clicked together | Its settings, jobs and plugins are files in `ci/jenkins`. A new machine is the same machine | The smallest change of a setting is a commit and a restart |
| An image with nothing in it but Java, the C library and the API | In December 2026 the usual base image had 19 serious known holes in programs that the API never starts. Without those programs there are none, and the image is a fifth smaller | No shell to look around with. Logs, metrics and thread dumps ([runbook](docs/runbook.md)) have to do |
| MiniStack as the emulator | It checks signatures and policies, and it runs functions and databases as real containers | It has instances only on paper, so two containers stand in for them |

## Adding to it

- A new kind of entry: its shape in `contracts/register.yaml`, a `JournalHandler` in the package that owns
  the data, and the till writes it. Release the server first; an older one puts it into quarantine.
- A new column: add it as nullable, release, fill it, and only then rely on it. The release before has to
  work with the new schema, or going back is no longer possible.
- A new kind of promotion: `Promotion.java` and `Pricing.java`, with a property test. `make check-code`
  runs PIT, and every mutant in that package has to die.
- A new kind of discrepancy: the contract, a migration that allows it, and the package that finds it.
- A new environment: an AWS account and two files in `environments/`, see `docs/aws.md`.
- A new alarm: Terraform or `monitoring/prometheus/rules`, with the name of its section in
  `docs/runbook.md`. A check fails if that section is missing.
