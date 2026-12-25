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
