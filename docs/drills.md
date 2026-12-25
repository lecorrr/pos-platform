# Drills

`make drills` breaks the running platform in six ways while four tills sell. A till counts as fine if it gets rid of
everything it sold, and at the end the chain compares its own books with those of the server: every sale has to be
there, once. The numbers below are from one run on 24 December 2026, on the local platform: the real API, database,
queues and functions, with AWS on an emulator. They are not from AWS.

| Drill | What the shops notice | What brings it back | Time |
|---|---|---|---|
| An instance dies | Nothing. Every other request fails until it is back, and the tills try again | Nothing to do: it starts again | 8 s |
| The database freezes for 45 seconds | Points cannot be spent, and what another till sold cannot be returned. Everything else goes on | Nothing to do: the tills come back later and later, and hand over everything | at once when it answers again |
| The receipts function may not write any more | A customer who opens the receipt sees "not there yet" | Somebody mends the cause and puts the messages back into the queue | all 233 pages were there after 4 s |
| A new release, and back to the one before | Nothing | Nothing to do | under 2 min each way |
| The database is lost, and restored from a backup | Nothing. The office misses the last entries for a moment | The restore and one command. The tills notice what the server has forgotten and hand it over again | 6 s, for a small database |
| Both passwords of the database change | Nothing | Nothing to do: the instances are replaced | under 3 min |

![The dashboard during the run. While the database is frozen, about a tenth of the tills' requests fail and the slowest answers take five seconds. For the rest of the quarter of an hour nothing stands out, although every instance is replaced several times](images/dashboard.png)

The peak at 00:55 is the frozen database, and each grey mark is an instance that has started.

In the output, "left" are customers who went away without buying: their card was declined, or they wanted to spend
points or return something while the server could not be reached. "Requests from outside" ask the API four times a
second whether it is well, and never try again.

<details>
<summary>Output of the run</summary>

```
00:53:38  A chain of stores signs up

== instance
00:53:50  Four tills are selling
00:53:58  The kernel kills the application on one of two instances, as it does when memory runs out
00:54:06  It has started again
00:54:32  Customers: 376 served, 9 left. Requests from outside: 12 of 169 failed, within 6 s. The books: every sale is there, once

== database
00:54:35  Four tills are selling
00:54:43  The database freezes
00:55:28  It answers again, after 45 seconds
00:55:56  Customers: 479 served, 22 left. Requests from outside: 10 of 156 failed, within 37 s. The books: every sale is there, once

== receipts
00:56:01  The function may not write its pages any more
00:56:03  Four tills are selling
00:57:42  233 messages were given up after five attempts, and 0 pages are there
00:57:49  The cause is mended, and the messages go back into the queue
00:57:53  All 233 pages are there
00:57:53  Customers: 233 served, 1 left. Requests from outside: none of 436 failed. The books: every sale is there, once

== release
00:58:18  Four tills are selling
00:58:18  Deploying the new release drill-005753
00:59:39  drill-005753 is running. Now back to local-1224-004847
01:01:09  local-1224-004847 is running
01:03:00  Customers: 2727 served, 28 left. Requests from outside: 1 of 1097 failed, within 0 s. The books: every sale is there, once

== restore
01:03:02  Four tills are selling
01:03:15  A backup with 3965 journal entries
01:03:30  The database is lost with 4106 entries
01:03:31  The backup is restored with 3962 entries
01:03:36  The operator has made it fit for use. The tills hand over again what it has forgotten
01:04:35  Customers: 889 served, 8 left. Requests from outside: 1 of 352 failed, within 0 s. The books: every sale is there, once

== passwords
01:04:38  Four tills are selling
01:04:38  Deploying local-1224-004847 with new passwords
01:07:22  The old password is refused, the new one works
01:08:00  Customers: 1969 served, 22 left. Requests from outside: none of 764 failed. The books: every sale is there, once

Drill     | Customers               | Requests from outside             | The books
instance  | 376 served, 9 left      | 12 of 169 failed, within 6 s      | every sale is there, once
database  | 479 served, 22 left     | 10 of 156 failed, within 37 s     | every sale is there, once
receipts  | 233 served, 1 left      | none of 436 failed                | every sale is there, once
release   | 2727 served, 28 left    | 1 of 1097 failed, within 0 s      | every sale is there, once
restore   | 889 served, 8 left      | 1 of 352 failed, within 0 s       | every sale is there, once
passwords | 1969 served, 22 left    | none of 764 failed                | every sale is there, once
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
  release, its front door does not answer for up to eight seconds. The one request that fails during "release" is from
  that moment, before the deploy has begun. On AWS the registry has nothing to do with the load balancer.
- A database that moves to its other zone. Freezing it is the nearest thing that Docker can do.
- A restore of RDS, which takes half an hour and not a second. The steps are in the
  [runbook](runbook.md#restoring-the-database).
- A release that is bad. The rollout goes back by itself when requests fail, but only on AWS: the emulator has no
  instances to replace.
