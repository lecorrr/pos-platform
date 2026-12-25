# Drills

`make drills` breaks the running platform in six ways while four tills sell. A till counts as fine if it gets rid of
everything it sold, and at the end the chain compares its own books with those of the server: every sale has to be
there, once. The numbers below are from one run on 25 December 2026, on a desktop with 24 processors and with 92,000
sales already in the books. It was the local platform: the real API, database, queues and functions, with AWS on an
emulator. They are not from AWS.

| Drill | What the shops notice | What brings it back | Time |
|---|---|---|---|
| An instance dies | Nothing. Every other request fails until it is back, and the tills try again | Nothing to do: it starts again | 6 s |
| The database freezes for 45 seconds | Points cannot be spent, and what another till sold cannot be returned. Everything else goes on | Nothing to do: the tills come back later and later, and hand over everything | at once when it answers again |
| The receipts function may not write any more | A customer who opens the receipt sees "not there yet" | Somebody mends the cause and puts the messages back into the queue | all 235 pages were there after 2 s |
| A new release, and back to the one before | Nothing | Nothing to do | about a minute each way |
| The database is lost, and restored from a backup | Nothing. The office misses the last entries for a moment | The restore and one command. The tills notice what the server has forgotten and hand it over again | 8 s, with 98,000 entries |
| Both passwords of the database change | Nothing | Nothing to do: the instances are replaced | 2 min 13 s |

![The dashboard during another run, on a machine with 4 processors. While the database is frozen, about a tenth of the tills' requests fail and the slowest answers take five seconds. For the rest of the quarter of an hour nothing stands out, although every instance is replaced several times](images/dashboard.png)

The picture is from another run, on a machine with 4 processors. The peak at 00:55 is the frozen database, and each grey
mark is an instance that has started.

In the output, "left" are customers who went away without buying: their card was declined, or they wanted to spend
points or return something while the server could not be reached. "Requests from outside" ask the API four times a
second whether it is well, and never try again.

<details>
<summary>Output of the run</summary>

```
02:34:54  A chain of stores signs up

== instance
02:35:02  Four tills are selling
02:35:10  The kernel kills the application on one of two instances, as it does when memory runs out
02:35:16  It has started again
02:35:43  Customers: 382 served, 7 left. Requests from outside: 7 of 158 failed, within 2 s. The books: every sale is there, once

== database
02:35:45  Four tills are selling
02:35:53  The database freezes
02:36:38  It answers again, after 45 seconds
02:37:06  Customers: 482 served, 22 left. Requests from outside: 11 of 155 failed, within 39 s. The books: every sale is there, once

== receipts
02:37:09  The function may not write its pages any more
02:37:11  Four tills are selling
02:38:32  235 messages were given up after five attempts, and 0 pages are there
02:38:38  The cause is mended, and the messages go back into the queue
02:38:40  All 235 pages are there
02:38:40  Customers: 235 served, 1 left. Requests from outside: none of 351 failed. The books: every sale is there, once

== release
02:38:59  Four tills are selling
02:38:59  Deploying the new release drill-023840
02:39:53  drill-023840 is running. Now back to local-1225-021625
02:41:00  local-1225-021625 is running
02:43:41  Customers: 2731 served, 28 left. Requests from outside: none of 1111 failed. The books: every sale is there, once

== restore
02:43:43  Four tills are selling
02:43:58  A backup with 98224 journal entries
02:44:13  The database is lost with 98372 entries
02:44:18  The backup is restored with 98195 entries
02:44:21  The operator has made it fit for use. The tills hand over again what it has forgotten
02:45:14  Customers: 885 served, 11 left. Requests from outside: 2 of 352 failed, within 0 s. The books: every sale is there, once

== passwords
02:45:17  Four tills are selling
02:45:17  Deploying local-1225-021625 with new passwords
02:47:30  The old password is refused, the new one works
02:48:38  Customers: 1979 served, 22 left. Requests from outside: none of 764 failed. The books: every sale is there, once

Drill     | Customers               | Requests from outside             | The books
instance  | 382 served, 7 left      | 7 of 158 failed, within 2 s       | every sale is there, once
database  | 482 served, 22 left     | 11 of 155 failed, within 39 s     | every sale is there, once
receipts  | 235 served, 1 left      | none of 351 failed                | every sale is there, once
release   | 2731 served, 28 left    | none of 1111 failed               | every sale is there, once
restore   | 885 served, 11 left     | 2 of 352 failed, within 0 s       | every sale is there, once
passwords | 1979 served, 22 left    | none of 764 failed                | every sale is there, once
```

</details>

## What went wrong on the way, and what changed

**The instance did not come back.** In the first runs the API was killed and started again after 12 seconds. Then its
image became smaller, with nothing in it but Java, and the next time it stayed down. The image had lost the folder
`/tmp`. Docker makes one for the first start of a container, and at the second it takes over the permissions of the
one it made, which only root may write to. On AWS it would not have happened, because every start there is a new
container. The folder is now in the image.

**The restore ran out of disk.** The emulator keeps a database in 256 MB of memory, and the lost one and the restored
one did not fit in there together. `compose.yaml` now gives it a volume.

**The new passwords were set, and did not work.** The emulator had answered "done", but it needs a driver for
PostgreSQL to change one, and that is not in its image. `local/aws/Dockerfile` adds it. RDS does this itself.

**After a restore the tills know more than the server.** They have prices that it has forgotten, and the next change
would get a number under which they already know another price. So the operator raises all version numbers by a
thousand. It also ends all sessions, because the backup may believe that somebody is signed in who has been thrown out
since.

**The alarms slept through the frozen database.** They look at how many requests of the tills fail, and find those by
their route. Without a database a till already fails when it shows its token, and at that moment nobody knows the route
yet. So these requests were counted as `UNKNOWN`, and the objective for the tills was met. Now they count for the part
of the API that they were sent to (`RequestMetrics.kt`).

## What they do not show

- The load balancer of AWS stops sending to a dead instance after 30 seconds. The emulator goes on with it, so an
  instance that never came back would cost every second request for ever here.
- An upload that disturbs nobody. The emulator does all its work in one thread, and while it takes in the image of a new
  release, its front door does not answer for up to eight seconds. On a slower machine, one request fails during
  "release" at that moment, before the deploy has begun. On AWS the registry has nothing to do with the load balancer.
- A database that moves to its other zone. Freezing it is the nearest thing that Docker can do.
- A restore of RDS, which takes half an hour and not a second. The steps are in the
  [runbook](runbook.md#restoring-the-database).
- A release that is bad. The rollout goes back by itself when requests fail, but only on AWS: the emulator has no
  instances to replace.
