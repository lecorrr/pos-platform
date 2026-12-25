# How fast it is

Measured on 23 December 2026 with `make load` and `make reports`, on one machine with 4 processors (Intel Xeon,
2.1 GHz) for everything: the database, the API and the tills. The containers have the limits of the machines in
production: 2 processors and 4 GB for PostgreSQL 18, 2 processors and 2 GB for one instance of the API. Nothing
of this ran on AWS, whose small machines have other processors, slower disks, and full speed only for a while.
So the numbers are for comparing one release with the next.

The database holds a year of business: 730,000 sales of 101 merchants with 2.2 million lines, 2.5 GB. Half of it
belongs to one chain with 1,000 sales a day, and that one is measured. The tests themselves had added another 290,000
sales to it before these numbers were taken.

## Tills

24 tills of one merchant sell at the same time, and each hands over every sale at once:

| Sales a second | Median, ms | 99 %, ms | Processors: API | Database |
|---:|---:|---:|---:|---:|
| 20 | 17 | 224 | 0.9 | 0.3 |
| 42 | 17 | 96 | 0.7 | 0.5 |
| 81 | 23 | 98 | 0.8 | 0.7 |
| 137 | 62 | 182 | 0.8 | 0.9 |
| 205, as fast as they can | 452 | 1,824 | 0.5 | 1.0 |

A real till has a customer every minute at best. 81 sales a second are the rush hour of almost 5,000 tills, and take
less than half of the processors. In the first line, the slowest percent is the moment when all 24 open at once.

At the end the processors are not the limit. All of these tills belong to one merchant, and a refund needs
that merchant alone for some milliseconds, see [Architecture](../ARCHITECTURE.md#how-a-sale-reaches-the-books).
Tills of different merchants do not wait for each other.

A till that was offline hands over up to 200 sales at a time, at about 8 ms for each.

## Reports

Of the large merchant, through the API, in milliseconds:

| | Median | Slowest of 11 |
|---|---:|---:|
| Sales per day, a month / a year | 27 / 369 | 33 / 453 |
| Products that sell best, a month / a year | 86 / 1,815 | 99 / 1,981 |
| Sales tax, a month / a year | 102 / 1,487 | 108 / 1,592 |
| The list of sales, first page / fifth page | 8 / 8 | 13 / 10 |
| One sale | 7 | 12 |

A year adds up more than a million lines each time. Somebody with ten times as much will want sums per day in a
table of their own. Until then there is nothing to keep in step.

## A much worse day

`make stress` asks for more than the platform can do, and then looks whether it has kept its promises: no sale is lost
or counted twice, nobody gets in who may not, and whoever cannot be served now is asked to come back. This is from
25 December 2026, on a desktop with 24 processors and Ubuntu 26.04. The tills, the strangers and a browser were on it
too.

| | The rush | A busy day |
|---|---:|---:|
| Tills | 96, as fast as they can | 24, with a customer a second |
| Time | 98 seconds | 5 minutes |
| Customers | 84,585 | 7,085 |
| Power cuts at a till | 1,660 | none |
| Requests from outside that were asked to come back later | none of 246 | none of 1,156 |
| The slowest of them | 1.5 s | 0.3 s |
| Strangers who tried to get in | 23,122, all refused | none |

On the busy day a till had handed over a sale after 10 ms (median), and after 75 ms at the slowest percent. An instance
took 696 of its 768 MB of memory at most.

On the machine from above, with 4 processors, the same rush took five minutes for 31,377 customers, because both
instances of the API together only got 1.3 of them. A till had to wait for 3 seconds (median), at the slowest percent
for 9 to 19, and 7 of 342 requests from outside were asked to come back later. Nobody at a till noticed, because it
writes a sale down before it talks to the server.

Afterwards the books of all twelve chains agreed with those of the server, on both machines, and every sale was there
once.

### The receipts take longest

On the desktop 860 sales a second came in, and about 150 pages of receipts a second were made. Five minutes after the
last customer almost a quarter of them was still missing. When the busy day was over, all 91,775 were there.

It is the emulator that is slow here. It does all its work in one thread, and for every ten messages it goes through its
whole queue. On the smaller machine that took a seventh of its time with up to 6,000 receipts waiting, and half of it
with 30,000. SQS does not get slower when its queue gets longer. On AWS the function would set the pace: up to five run
at a time, and each writes its ten pages one after the other. Nobody has measured there how many that makes.

## What made it faster

In the order in which it was found. The numbers in each part are from that moment, so compare them with each other
and not with those above.

### Refunds made everybody wait

Every statement above 4 ms was written down while the tills sold. One stood out: the payments on the receipt
of a refund. There was an index to find them by sale and none to find them by refund, so PostgreSQL read all
payments of the merchant, 56 ms each time, while no other till of the merchant could store anything.

No test had shown it, because with a day of sales in the database it takes no time. The index is `V8` of the
migrations. In the same run, the import of a settlement file turned out to read a year of payments where it needed
two months.

The same release, without the index and with it:

| Sales a second | Without: median / 99 %, ms | With |
|---|---:|---:|
| about 20 | 22 / 154 | 20 / 138 |
| about 80 | 38 / 244 | 29 / 141 |
| as fast as they can | 134 a second | 168 a second |

`make load` now ends with a list of what the database was busy with.

### One plan for a day and for a year

On each connection a report was fast nine times and slow from the tenth time on. The driver prepares a
statement that it sees again and again, and after five more times PostgreSQL stops looking at the values: one plan
for any period. It expected 26 sales where there were 365,000, and looked up the lines of each one by itself.

The reports now ask for a plan of their own each time (`plan_cache_mode`), which costs a millisecond. One after the
other, the products of a year went from 2,186 to 1,457 ms, and the sales tax from 1,829 to 1,423. The sales per day of
a year got slower, from 324 to 541 ms, because the general plan happened to be the better one there. The rule still
holds for all of them: a plan that knows the numbers is a surprise less often, above all when the data no longer fits
into memory.

`ReportsTest` opens each report 20 times and asks PostgreSQL which kind of plan it used.

### Two settings and two queries

| Change | Before | After |
|---|---:|---:|
| `random_page_cost = 1.1`, as fits an SSD. The default of 4 is for spinning disks, and made PostgreSQL read whole tables for a month. Products of a month: | 837 ms | 90 ms |
| What is taxable and what is exempt, in one query instead of two. A year: | 1,849 ms | 1,027 ms |
| The comparison with the settlement files, as two questions instead of one with an OR in it. A sale in a batch: | 11 ms | 8 ms |
| A refund takes the merchant's lock in a transaction of its own, and not for the 200 entries it came with. Tills that hand over three days at once, 99 %: | 2,550 ms | 1,000 to 2,010 ms |

The first two are times inside PostgreSQL.

### Two answers from two moments

This one is not about speed, but the load test found it. The answer to a till that asks for prices takes six
queries, and somebody changed a price between the first and the second. So the till got the new price under the old
version number, sold with it, and the server reported a wrong price: twice in 1,300 sales, with an owner who changes a
price every two seconds.

Whatever is read for one request now comes from one moment (`REPEATABLE READ` in `MerchantTransactions`), and
`PriceBookChangesTest` changes a price 150 times while a till keeps asking.

### A new instance is slow at first

The same release was three times slower in some runs, and the database had nothing to do with it. Java starts by
interpreting its code, finds out what is used often, and compiles that while it runs. A fresh API that gets 90 sales a
second from the start:

| Seconds since then | A request takes, on average | Processors in use |
|---:|---:|---:|
| 25 | 126 ms | 1.5 |
| 41 | 64 ms | 1.4 |
| 65 | 39 ms | 1.2 |
| 89 | 25 ms | 0.9 |
| 122 | 26 ms | 0.8 |

So a new instance now gets its share of the requests little by little (`slow_start` of the load balancer), and a
rollout keeps the old ones for a minute and a half. `make load` warms up for as long before it measures. In production
an instance has fewer requests, so it takes longer to get there, but it is not so busy either.

### Memory and its collector

With 640 MB the kernel killed the API under load. Java had taken too much of it for its heap, and needs almost
300 MB besides: classes, compiled code, threads. Now the heap gets half of what there is, and there is a little more:
768 MB on the local platform, and all of the machine on AWS.

The three collectors of Java, on the same release and the same load:

| | 80 sales a second: median / 99 %, ms | 130 a second | Longest pause, ms |
|---|---:|---:|---:|
| Serial | 40 / 177 | 112 / 258 | 270 |
| G1 | 46 / 137 | 133 / 319 | 49 |
| Parallel | 51 / 175 | 140 / 328 | 352 |

At its limit Serial gets a little more done, but an instance should not work there. Below it G1 has the best slowest
percent, and by far the shortest pauses. Java would take G1 here anyway, but on a machine with less than 1,800 MB it
takes Serial without a word. That is why the image names it, and to try another one you have to take it out of
`api/Dockerfile` first.

### Virtual threads made it hang

A request spends most of its time waiting for the database, so at first the API ran on virtual threads. Then a build in
Jenkins stood still in the middle of the tests. The processors were idle, the log was silent, and no request got an
answer any more.

A heap dump showed why. Seven requests were waiting for the lock of Kotlin's reflection, which Spring and Jackson need
when they meet a class for the first time. The lock was free, and the next in the queue was ready to go. But a virtual
thread needs an ordinary one that carries it. There are as many of those as processors, and all four were taken by
requests further back in the queue: until Java 24, a virtual thread that waits inside `synchronized` keeps its carrier,
and Jackson waits like that. [JEP 491](https://openjdk.org/jeps/491) has put an end to it.

It also takes one ordinary thread that wants the same lock at the same moment. In the tests that is JUnit, and in
production it is the listener of the queue. A small program did only this, with the same libraries and two processors,
and stood still after so many of its starts:

| | |
|---|---:|
| Java 21, virtual threads | 8 of 24 |
| Java 21, ordinary threads | none of 40 |
| Java 25, virtual threads | none of 24 |

[Netflix](https://www.infoq.com/news/2024/08/netflix-performance-case-study) has been through the same. So now every
request has an ordinary thread, `OperationsTest` sees to that, and it is faster as well:

| Sales a second | Virtual: median / 99 %, ms | Ordinary |
|---|---:|---:|
| about 80 | 48 / 200 | 23 / 103 |
| about 140 | 130 / 328 | 63 / 190 |
| as fast as they can | 169 a second | 207 a second |

The numbers for ordinary threads are the mean of two runs, one before and one after the virtual ones. Nothing stood
still in any of them. The likely reason for the difference is that a sale takes 36 short statements, and after each one
a virtual thread has to be woken up by another thread and find a carrier again. Virtual threads are for thousands of
requests that wait at the same time. Here 15 connections to the database are the limit.

### Receipts went out one at a time

The first `make stress` found the next five. 84 tills that sold as fast as they could brought 125 to 149 entries a
second, and 4 to 12 receipts a second went out. The outbox sent one message, deleted it, and took the next. After a few
minutes 3,624 were waiting, the oldest for 92 seconds, and it got older by a second every second.

The first answer was to take 50 at a time and to send them in requests of ten, which is as many as SQS accepts. On a
machine with little memory to spare, the oldest one still waited for 204 seconds. A thread dump every other second
showed why: most of the time the outbox waited for a connection, first to take the messages and then to delete them,
and under load each of these waits takes a second.

Now it takes 200 at a time, and deletes them in the transaction in which it takes the next ones. Under the same load the
oldest one waits for 43 seconds at worst. That is in the first minute, and then the outbox catches up while the tills go
on. If there is no connection for the deleting, it remembers what it has sent. Before, these messages went out twice,
which made more work for a database that had too much already.

### Long reports took the connections from the tills

A report over a year keeps a connection to the database for seconds, and an instance has 15 of them. Whoever gets none
in three seconds is asked to try again. 24 tills hand over their sales, while some people open such reports again and
again:

| People with reports | Before: median / 99 %, ms | Now |
|---:|---:|---:|
| 5 | 92 / 395 | 93 / 389 |
| 30 | 3,066 / 5,677 | 76 / 338 |

Now three reports run at a time on each instance. The others wait for their turn for up to ten seconds (`Bulkhead`),
and are then asked to try again. The sign-in has a bulkhead too, because checking a password takes 64 MB of memory.

### Requests that never end held two threads each

Whoever begins a request and does not go on keeps one of the 200 threads of an instance until the server gives up. It
does that after ten seconds now, and with 100 such requests at a time it was still silent for 9.5 of every 20 seconds.

A thread dump showed 100 threads that were reading and 100 that were waiting for them. Tomcat had given up, and had
answered 408. Then it read on for another ten seconds to throw the rest away, as if the connection could be used once
more. Meanwhile its watchdog had found the same connection too slow, and had given it to a second thread, which could
do nothing before the first one was done.

`BrokenRequestCustomizer.kt` ends such a connection after the answer. With the same 100 requests on each instance, the
slowest percent of all others now takes 288 ms.

### Every stranger got a session

Whoever asked for something in the back office without signing in was refused, as it should be. But Spring also kept the
request in a session, to go on with it after the sign-in, and sessions are in the database. A few minutes of strangers
left 22,864 of them. So the server needed a free connection only to say no, and without one it said 500.

Now nobody has a session before the sign-in, and refusing somebody who shows none takes no database.

### "Please try again", and it was done already

This one is not about speed either. After each request the session noted when it was last used, in a transaction of its
own. If that one got no connection, the answer was "please try again", although the work was done. Somebody who had
just opened a store did that, and then had two.

Now the session makes its note before the work (`flush-mode: immediate`), and `BusyDatabaseTest` holds on to a session
to see that nothing is done then.

### A statement of its own for each row

No measurement had shown this one, because nobody had tried a settlement file in which nothing fits. Each finding was a
statement of its own, and a file from the wrong merchant has one in every line. All tills of the merchant wait during
that time. An import of 5,000 products was 5,000 statements as well, and meanwhile nobody else can change a price.

Now all rows go to the database together, and the driver makes a few long statements of them (`sqlForAll`):

| | Before | Now |
|---|---:|---:|
| 5,000 products, each with a new price | 2.4 s | 1.2 s |
| A settlement file with 20,000 payments that nobody knows | 5.0 s | 1.8 s |

Each number is the median of three runs of each release, taken in turns on 25 December 2026: twelve imports of products
and nine files, on 4 processors with 2.3 GHz, with the database beside the API. If there is a network in between, each
statement of before also waited for its answer.

## What did not help

- **Java's simpler compiler alone** (`-XX:TieredStopAtLevel=1`). It is done after half a minute, but the first
  requests were as slow as before (100 ms after 25 seconds), and the later ones took 32 ms instead of 25.
- **`(SELECT current_merchant())` in the policies.** It is the usual advice for row-level security, because
  PostgreSQL works out the merchant once and not for each row. It made whole-table scans twice as fast, and one
  report took 9.4 seconds instead of 1.4: PostgreSQL no longer knew whose rows it was about, expected 2 where 7,275
  came, and went through 26 million rows. The policies stay as they are.
- **More memory for sorting** (`work_mem` 16 instead of 4 MB): 10 to 15 % for a report of a year, and it would be
  there for every connection.

## Row-level security and indexes

One more thing to know when writing a query here: PostgreSQL only uses an index with a condition from the query if the
comparison cannot give anything away. A plain comparison of dates cannot. `last_day - 3` can, in theory, because
subtraction may fail with an error. So arithmetic belongs into a subquery and not into the condition of a join.
`Reconciliation.kt` has an example.
