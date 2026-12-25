# Changelog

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
