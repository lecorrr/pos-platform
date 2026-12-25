# What it costs

Worked out from the price lists that AWS publishes for each service, such as
[this one](https://pricing.us-east-1.amazonaws.com/offers/v1.0/aws/AmazonRDS/current/us-east-1/index.csv) for
RDS, as they were on 23 December 2026: in dollars a month, for `us-east-1`, with 730 hours. No bill has
confirmed it yet, because nobody has run this on AWS.

## Before the first customer

| | Production | Staging |
|---|---:|---:|
| Database: `db.t4g.medium` in two zones, `db.t4g.micro` in one | 99 | 7 |
| API: two `t4g.small`, one | 28 | 5 |
| NAT gateway and its address | 37 | 37 |
| Load balancer | 16 | 16 |
| Monitoring: a `t4g.small` with Prometheus and Grafana | 15 | 15 |
| Firewall: the list and two rules | 7 | 7 |
| Secrets, alarms, DNS, health check, images | 3 | 3 |
| **Together** | **205** | **90** |

Staging's database and API only run from 8 to 20 o'clock on weekdays. That is a third of the time. What is left
has no switch: the network costs the same for one request as for a million. For a first look, staging costs
about 3 dollars a day.

Jenkins is another 111: a `t4g.xlarge` for 98, its disks, and its address.

## With customers

For 400 tills that are open twelve hours a day and sell a hundred times:

| What grows | How much of it | Dollars |
|---|---|---:|
| Requests through the firewall | 18.5 million: 17.3 million times "anything new?", 1.2 million times "here is a sale" | 11 |
| Requests through CloudFront | the same, the first 10 million are free | 8 |
| Logs | 10 GB, a line for every request | 5 |
| Receipts | 1.2 million pages written to S3, and as many runs of the function | 7 |
| Load balancer, traffic through the NAT gateway | | 3 |
| Database | 3.6 GB more every month, 3 KB for a sale | 1 more every month |

So 400 tills cost about 240 dollars a month, or 60 cents for each of them.

Two thirds of what grows comes from tills that ask every 30 seconds whether something is new. Every 60
seconds would save 16 dollars, and prices would reach the tills half a minute later. That is one constant,
`INTERVAL` in the register's `Sync.kt`.

## What keeps it low

| Decision | Instead of | Saves |
|---|---|---:|
| Prometheus and Grafana on a machine of our own | Amazon Managed Prometheus and Grafana: 44 for 200 samples a second, and 9 for each person who edits | 38 |
| One NAT gateway | one in each zone. Tills sell on while the zone is gone, see [the architecture](../ARCHITECTURE.md) | 37 |
| The API on two small instances | Fargate with one processor and 2 GB, twice: 58 | 30 |
| A NAT gateway at all | private endpoints for the services that the machines talk to. There are at least eight, at 7.30 each in every zone: 58. And Amazon Linux could not get its packages | 22 |
| Staging sleeps at night and on weekends | always on: 14 for the database, 14 for the API | 16 |
| Graviton (`t4g.small`) | Intel (`t3.small`), for three instances | 9 |
| S3 through its free gateway endpoint | the layers of every image through the NAT gateway, 4.5 cents a GB | little |
| Encryption with the keys of AWS | keys of our own, a dollar each | 5 |

Logs go after 90 days in production and 14 in staging, images after 30 releases, and files of the page and
receipts have rules of their own in `infra/modules/`.

## What to do when the bill is real

1. **Look at it by tag.** Everything carries the tags `Project` and `Environment`. Switch them on under
   Billing, Cost allocation tags. A budget sends a mail at 80 % of the limit, and when the month is on its way
   to go over it, see `infra/account`.
2. **Buy what runs all the time.** After two or three months with the same machines, a reservation for a year
   without paying in advance takes 28 % off the database and 37 % off the instances. That is 40 dollars a month
   for production.
3. **Then look at the database.** It is half of the bill. [performance.md](performance.md) says what a machine
   of its size takes. As long as the alarm for a busy database stays quiet, there is no reason for a larger one.
