# Changelog

## 0.2.2

- **`make up` starts the monitoring a second time if it did not get ready.** A slow disk was one reason for `container
  pos-grafana-1 is unhealthy`, and 0.2.1 took it away. It was not the only one: now and then Grafana gives up at its
  first start, when many of its parts write to a new database at once, or it stays alive and never answers. The next
  start is as good as any.
- Spring Boot 4.2.1 and the Kotlin that goes with it, 2.4.21. The other libraries and packages are those of this week.
- A request that is refused before it reaches a route, for a semicolon in its address for instance, gets the same kind
  of answer as every other one. The code was missing there, and a browser saw an error page of Spring. The setting
  against that page had done nothing since Spring Boot 4.0 gave it another name, so a test now compares every setting
  with the names that Spring knows.

There is no migration. `make deploy` brings this release to a platform that is running, and whoever is signed in stays
so.

## 0.2.1

A `make up` that stopped at the monitoring, and the first hour on GitHub.

- **Grafana no longer depends on how fast the disk is.** `make up` could end with `container pos-grafana-1 is
  unhealthy`. At its first start Grafana makes a database, and waited almost 4,000 times until the disk had written
  something. On a slow or busy one that took longer than the three minutes it is given. There is nothing in it to keep,
  so it is in memory now, and ready after three seconds.
- Grafana starts one program to ask for numbers instead of 15. It reads a quarter as much from the disk, and never
  reaches its limit of memory.
- If the monitoring does not get ready, `make up` shows what it said last, that the platform can be used all the same,
  and how to try again.
- `make check` ends with "Everything is in order", and most of the noise before that is gone.
- Dependabot leaves out what cannot be raised alone: Kotlin, which goes with Spring Boot, the browser of the tests, the
  types of Node, and TypeScript 7, which the generator of the page's types does not know yet.

There is no migration, and no program has changed. On a platform of 0.2.0 that is running,
`docker compose up --detach --wait grafana` is enough.

## 0.2.0

Everything was read once more from the beginning, the way somebody reads who has to take it over. This is what turned
up:

- **Guesses that arrived at the same moment all counted as the first.** Failed sign-ins were counted after the password
  had been looked at. Now an attempt counts before that, and is taken back if the password was right.
- **A new password did not always end the old sessions.** That was a second step, and an instance that died in between
  left them alive. Now it is one step, and a session is tied to the password it began with. Those from before the update
  go on.
- **A settlement file from the future is rejected.** The latest day of all files says which payments are missing, so a
  single one with a wrong year would have ended the search for them.
- **The list of products could end too early.** Where the next page starts is said with the name of the last product,
  and after a long one that was more than the contract allows.
- If the database went away in the middle of a sign-in, half a session could be left, and every request of that browser
  failed with it. Now half a session is none.
- An enrolment code is used up in the transaction that issues the token. If that failed, the till was asked to try again
  with a code that was gone.
- A receipt with 500 lines and long names in Chinese was too long for its queue, and its page would never have come. Now
  the queues take messages as long as SQS does.
- A made-up cursor for the next page is a mistake of the caller, 400, and no longer an error of the server. So is a time
  in the year 300,000.
- Two deployments that migrate at the same moment wait for each other. One of them used to stop.
- An import of 5,000 products takes 1.2 seconds instead of 2.4, and a settlement file with 20,000 findings 1.8 instead
  of 5.0. Nobody else can change a price during the first, and all tills of the merchant wait during the second.
- Every check of the schema, and whatever it allows only once, has a test that tries to break it. The newest migration
  runs against tables that have rows.
- Two tests that could fail on a busy machine wait for the right thing now.
- Updates of what the project uses are proposed once a week, when they are at least a week old.
- [ARCHITECTURE.md](ARCHITECTURE.md) begins with what must never happen. It says when each call to something else gives
  up, and what each decision costs.

There is no migration. A platform of 0.1.4 that is running can stay, and `make deploy` brings it up to date.

## 0.1.4

What the first `make stress` on a fast computer brought up. Its rush made 860 sales a second, eight times as many as on
the machine where it was written, and one of 15 lines at the end said `FAILED`.

- `make stress` waits for the receipts as long as they get fewer. It used to give up after five minutes. The emulator
  makes about 150 a second, so 20,153 of 84,690 were still on their way then. None was lost. Now it says how many are
  left, and gives up when nothing has moved for three minutes.
- The browser that works in the back office during the rush opens a receipt too, and may wait for it for 15 minutes
  instead of three.
- The drill with the receipts begins when those from before are made. Otherwise it gives them up as well, and counts
  them as its own.
- Scripts that wait in vain say what for.
- The numbers in `docs/drills.md` and those of the stress test in `docs/performance.md` are from that computer.

The programs are those of 0.1.3, so a platform that is running can stay.

## 0.1.3

`make stress` is new. For half an hour it gives the platform a much worse day than any shop would: chains of stores sell
as fast as they can, with bad networks and power cuts, strangers try every door, hundreds of requests never end, and
somebody works in the back office all the while. Then come an ordinary busy day and the six drills, and at the end a
list of what held and what did not. Its first runs did not hold, and this release is what they brought up:

- **Strangers could fill the database.** Whoever asked for something in the back office without signing in got a session
  all the same, and sessions are in the database: 23,000 of them after a few minutes. If no connection was free at that
  moment, the answer was 500 instead of 401. Now only who signs in has a session.
- **A hundred requests that begin and never end silenced an instance.** The server waited a minute for the rest and,
  after its answer, another minute. In the second one each of them held two of the 200 threads. Now it waits ten
  seconds, once.
- **Long reports took the connections from the tills.** Beside 30 reports over a year, a hand-over took three seconds
  instead of 15 milliseconds. Now three reports run at a time on each instance, and the others wait for their turn.
- **Receipts fell behind.** They went to their queue one at a time, about ten a second under load, while more than a
  hundred came in. Now 200 go together, and the oldest one waits for less than a minute at worst.
- **"Please try again" could mean that it was done.** A session noted when it was last used after the work. If the
  database was too busy for that, whoever had just opened a store was asked to try again, and then had two. Now the
  session does that first, and who is asked to try again can be sure that nothing has happened.
- What breaks inside the server no longer looks like a missing sign-in. A till that hears 401 asks for a new code.
- The database gives up on a statement after 25 seconds, before the server does. It used to go on for nobody.
- If the queue of the receipts is away, that is one line in the log for each request, and no longer two stack traces.
  With thousands of receipts waiting, they came to 180 MB in five minutes.
- The load balancer closes connections that nobody uses before the server does. The other way round, a request now and
  then met one that was just being closed, and the answer was 502.
- Whoever is quicker than the list of tax categories can no longer send off a product without one, and be told to
  choose from an empty list.
- Several people can sign up a merchant at the same moment. One of them used to hear that the state is locked.
- Whoever stops a deploy no longer leaves the state locked. Terraform finishes what it has begun, and unlocks it.
- A drill that is stopped halfway puts everything back, also if its window is closed. After "the database is lost" there
  used to be an empty one.
- On a computer with many processors an instance came close to its limit of memory. Now it sees two of them, as on AWS.
- The scripts calculate correctly where people write a decimal comma.
- `make e2e` shows how far it is with the browser, which it fetches the first time. That is 1 GB, and it looked as if
  nothing happened.

A platform of an older version that is still running has to stop first, with `make down`.

## 0.1.2

What the first run on another machine brought up, and two more mistakes that came to light on the way.

- The platform no longer claims the addresses 172.30.7.x. Another project had them there already, so Docker could not
  create the network, and neither `make check` nor `make up` got anywhere. Now Docker picks a range that is free.
- `make check` fails if somebody fixes a range again.
- A request that is too large now always gets its answer, 413. The server used to hang up while the rest was still
  arriving, and the sender only saw a broken connection. A till never sends that much. The test for it failed about once
  in a hundred runs, which is how it came to light.
- `make demo` works as often as you like. The second time it used to stop at a settlement file: it named a made-up
  payment after the time of day, and the server rightly takes no reference with a colon.

A platform of an older version that is still running has to stop first, with `make down`.

## 0.1.1

What the first real `make down` brought up. Until then it had only been a dry run.

- `make down` no longer stops halfway when part of what it removes is gone already.
- It leaves no volume without a name behind. That of the database for `make load` and `make reports` has almost 5 GB.
- After a restart of your machine, the two containers of the API give up after two minutes. Before that they tried for
  ever to reach an emulator that was gone.
- `make purge` also deletes three small files that the build generates.

## 0.1.0

The first version. It has run on the emulator of AWS and in the drills of `docs/drills.md`, and never on the real AWS.

- Tills that sell without a network, and hand over their journals afterwards.
- A server that takes over every sale, works it out again and shows what does not add up.
- A back office for prices, taxes, stores, people, settlement files and reports.
- Receipts on the customer's phone.
- Infrastructure for one AWS account per environment, a Jenkins that sets itself up, monitoring with alarms and a
  runbook.
