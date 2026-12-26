# Runbook

Every alarm names a section of this page. The commands are run in the repository, with credentials for
the account in the environment (see [aws.md](aws.md#credentials)), and expect this first:

```bash
export POS=prod AWS_REGION=us-east-1
```

One thing to remember whatever has happened: **the tills keep selling.** What the server misses it gets
later, by itself. So there is time to think, and no reason to delete anything in a hurry.

- **Logs** are JSON. The queries below are for CloudWatch Logs Insights, group `/pos/pos-prod/api` if
  nothing else is said. Every answer of the API has an `X-Request-Id`, which is `requestId` in the log.
- **Grafana** has the dashboard "POS API". Nobody can reach it from outside, so open a tunnel to it, which
  needs the [plugin for Session Manager](https://docs.aws.amazon.com/systems-manager/latest/userguide/session-manager-working-with-install-plugin.html),
  and then http://localhost:3000. For Prometheus it is port 9090, for Alertmanager 9093.

  ```bash
  aws ssm start-session --document-name AWS-StartPortForwardingSession \
    --parameters '{"portNumber": ["3000"], "localPortNumber": ["3000"]}' \
    --target "$(ci/terraform.sh $POS platform output -raw monitoring_instance)"
  ```

- **A shell on an instance**, with the application in the container `pos-api`:

  ```bash
  aws ssm start-session --target <instance>
  ```

## The API answers with errors

More than one request in fifty fails (CloudWatch), or the tills use up their error budget too fast
(Prometheus: `TillsFailFast`, `TillsFailSlowly`). During a rollout this alarm also turns the rollout
back.

1. Which kind is it?

   ```
   filter message = "request" and status >= 500
   | stats count(*) as requests by status, route | sort requests desc
   ```

2. **503** means that the database did not answer in time: go to [The database is
   busy](#the-database-is-busy). If it is moving to the other zone, that takes a minute or two, and nothing
   has to be done. If all of them are routes of reports, too many people wanted one at the same moment: only
   three run at a time on each instance, so that the tills always get a connection to the database.
3. **502 and 504** come from the load balancer and are not in our log: an instance died or does not
   answer. The load balancer stops sending to it after 30 seconds, and the group replaces it. Did its memory
   run out?

   ```
   filter @message like /OutOfMemoryError|Terminating due to/
   ```

4. **500** is a bug of ours.

   ```
   filter log.level = "ERROR"
   | stats count(*) as times by message, error.type | sort times desc
   ```

   If it began with a release, [go back](#going-back-to-the-release-of-before) first and look for the cause
   afterwards.

## The API cannot be reached

Route 53 asks from several places in the world, and nobody gets an answer.

1. Is it only the way in? Ask the page, which comes from S3 through the same CloudFront:

   ```bash
   curl --silent --include https://pos.example.com/ | head -5
   ```

   If the page is there and `/api/health` is not, it is the API: look for healthy instances.

   ```bash
   aws elbv2 describe-target-health --query 'TargetHealthDescriptions[].[Target.Id,TargetHealth.State]' \
     --target-group-arn "$(ci/terraform.sh $POS platform output -raw target_group)"
   ```

2. No instance is healthy: read why the last ones stopped, and the end of the log.

   ```bash
   aws autoscaling describe-scaling-activities --max-items 5 \
     --auto-scaling-group-name "$(ci/terraform.sh $POS platform output -raw autoscaling_group)"
   ```

   An instance that never got as far as the API has written the reason to
   `/var/log/cloud-init-output.log`.
3. Neither the page nor the API is there: the certificate, the DNS or CloudFront itself. The certificate
   renews itself as long as its records are in the zone.

## The API is slow

One request in a hundred takes more than two seconds, for a quarter of an hour.

1. Which route?

   ```
   filter message = "request"
   | stats count(*) as requests, pct(durationMs, 50) as median, pct(durationMs, 99) as p99 by route
   | sort p99 desc
   ```

2. `/api/register/v1/journal` with many entries is a till, or all of them, that was offline and is
   catching up. That passes. If it takes hours, more instances do not help, the database does the work:
   raise `instance_class`.
3. A report: its statement is in the log of the database, group `/aws/rds/instance/pos-prod/postgresql`,
   if it took more than half a second. CloudWatch, Database Insights, shows what it waited for.
4. All routes at once: look at the row "The instances" of the dashboard. If the processors are at their limit,
   the group adds instances by itself, up to `capacity.max`.

## The database is busy

It has been at its limit for a quarter of an hour (CloudWatch), or requests wait for a connection
(Prometheus: `DatabaseConnectionsUsedUp`).

1. What is it doing? CloudWatch, Database Insights, has the statements by load. From a statement to the code:
   they are written out in `api/src/main/kotlin`, so search for a piece of it.
2. **`Lock:advisory`** means that tills wait for something that needs a merchant alone: a refund, a
   settlement file, an entry that is tried again. It should last milliseconds. If one merchant's file takes
   minutes, say so to them and wait. The import is one transaction and either happens or does not. If it is
   something else, the statement that holds everybody up may lack an index: it happened with
   [refunds](performance.md#refunds-made-everybody-wait).
3. **The processor** is at its limit without anything odd: more shops than before. Raise
   `instance_class`. That restarts the database, so do it at night; the tills go on offline.
4. A `t4g` that has used up its credits is slow, whatever it does. `CPUCreditBalance` says so.

## The database is full

Less than 3 GB are left. RDS gives it more by itself, up to 200 GB, but at most once in six hours.

1. Has it reached the 200 GB? Raise `max_allocated_storage` in `infra/modules/database`.
2. What is so large?

   ```sql
   SELECT relname, pg_size_pretty(pg_total_relation_size(oid)) FROM pg_class
   WHERE relkind = 'r' ORDER BY pg_total_relation_size(oid) DESC LIMIT 10;
   ```

   `journal_entries` grows for ever by design. If it is `outbox`, go to
   [Messages are waiting](#messages-are-waiting).

## Messages were given up

A message failed five times and is now in a second queue, where it stays for 14 days. Nothing is lost.

| Queue | What has not happened |
|---|---|
| `pos-prod-receipts-failed` | A customer opens a receipt and sees "not there yet" |
| `pos-prod-settlements-failed` | An uploaded settlement file stays at "waiting" |

1. Why? For receipts the log of the function, `/aws/lambda/pos-prod-receipts`, for settlements that of
   the API:

   ```
   filter @message like /No page for message/ or log.level = "ERROR" | sort @timestamp desc | limit 20
   ```

2. Mend the cause. Without that they only fail again.
3. Put them back. It does no harm if some of them have been done already.

   ```bash
   aws sqs start-message-move-task --source-arn "$(aws sqs get-queue-attributes --attribute-names QueueArn \
     --queue-url "$(aws sqs get-queue-url --queue-name pos-$POS-receipts-failed --query QueueUrl --output text)" \
     --query Attributes.QueueArn --output text)"
   ```

## Messages are waiting

They have been waiting for a quarter of an hour in a queue (CloudWatch), or for five minutes in the outbox
of the database (Prometheus: `ReceiptsAreStuck`).

1. **In the outbox**, the API cannot send. The log says why:

   ```
   filter message like /Could not send outbox message/ | sort @timestamp desc | limit 5
   ```

   Without a way out of the network (the NAT gateway, or its zone) nothing gets to SQS. The messages go out
   by themselves afterwards.
2. **In the queue of the receipts**, the function does not run. Is its trigger on, and is it at its limit?

   ```bash
   aws lambda list-event-source-mappings --function-name pos-$POS-receipts:live \
     --query 'EventSourceMappings[].[State,LastProcessingResult]'
   ```

   If it runs and the queue gets shorter, there was just a lot to do. If it does not get shorter, allow more of them at
   a time: `maximum_concurrency` in `infra/modules/receipts`.
3. **In the queue of the settlements**, the API reads it itself. Usually it is the database.

## Entries in quarantine

The server could not use an entry of a till. It is stored, and until it is applied, a sale, a refund or a
shift is missing in the reports. The office sees it under "Discrepancies".

1. What is wrong with them?

   ```
   filter message like /^Entry/ | sort @timestamp desc | limit 20
   ```

   Without a line in the log it is the content, and the page says what.
2. **"This version of the server does not know this kind"**: a till has a newer program than the server.
   Release the server.
3. **"The server failed on it"**: a bug of ours. Write a test with the content of the entry, mend it,
   release it.
4. **"It contradicts what is stored"** or something about sums: a bug in the till, or somebody has changed
   its files. The content of the entry shows what the till believed.
5. After the release, the button "Try again" in the office applies it. Not before.

## An instance is silent

Prometheus has not reached an instance for five minutes, although it exists. The load balancer asks the
same port, so if the instance were broken, the group would have replaced it by now.

1. Is it a new one that does not get ready? Its log is in `/var/log/cloud-init-output.log`.
2. Is it all of them? Then it is the way from the monitoring host: the security groups in
   `infra/modules/monitoring`.
3. If one instance stays odd, take it out. The group makes a new one.

   ```bash
   aws autoscaling terminate-instance-in-auto-scaling-group --no-should-decrement-desired-capacity \
     --instance-id <instance>
   ```

## Monitoring is down

Prometheus and Grafana are gone. No shop notices, but the alarms about quarantine and the error budget
are gone too. Those of CloudWatch still work.

1. AWS restarts an instance whose hardware fails. If that did not help, make a new one. The numbers are
   on a volume of their own and stay.

   ```bash
   ci/terraform.sh $POS platform apply -replace=module.monitoring.aws_instance.this \
     -var "release=$(ci/terraform.sh $POS platform output -raw release)"
   ```

2. If the new one does not come up either: `/var/log/cloud-init-output.log` on it, and
   `docker compose ps` in `/opt/monitoring`.

If only Grafana does not answer, start it again with `docker compose restart grafana` in `/opt/monitoring`
on the instance. It can lock itself out of its own database when it starts, and there is nothing in it to
lose.

## Going back to the release of before

Start the job "Deploy a release" in Jenkins with the release of before, or do the same by hand:

```bash
ci/plan.sh $POS <release>
```

```bash
ci/deploy.sh $POS <release> --as-planned
```

It takes about ten minutes. The schema is not turned back, and it does not have to be: every migration suits
the release before it. Two releases back is another matter, so look at the migrations in between.

## Restoring the database

For when it is lost, or when something has destroyed data. It takes about half an hour. The shops sell
meanwhile.

1. **Note the time** up to which it was right, in UTC, a minute before the damage. RDS can go back to any
   second of the last 14 days.
2. **Stop the API**, so that no till talks to the wrong database.

   ```bash
   aws autoscaling update-auto-scaling-group --min-size 0 --max-size 0 --desired-capacity 0 \
     --auto-scaling-group-name "$(ci/terraform.sh $POS platform output -raw autoscaling_group)"
   ```

3. **Keep the old one**, under another name. It is the only one with what happened since.

   ```bash
   aws rds modify-db-instance --db-instance-identifier pos-$POS --new-db-instance-identifier pos-$POS-old \
     --apply-immediately
   ```

4. **Restore** beside it, with everything that Terraform expects of it. The names of the groups are those
   of the old one:

   ```bash
   aws rds describe-db-instances --db-instance-identifier pos-$POS-old --query 'DBInstances[0].[DBSubnetGroup.DBSubnetGroupName,VpcSecurityGroups[0].VpcSecurityGroupId,DBParameterGroups[0].DBParameterGroupName]'
   ```

   ```bash
   aws rds restore-db-instance-to-point-in-time --source-db-instance-identifier pos-$POS-old \
     --target-db-instance-identifier pos-$POS --restore-time <time, such as 2026-12-23T14:02:00Z> \
     --db-subnet-group-name <subnet group> --vpc-security-group-ids <security group> \
     --db-parameter-group-name <parameter group> --multi-az --deletion-protection
   ```

   ```bash
   aws rds wait db-instance-available --db-instance-identifier pos-$POS
   ```

5. **Make it fit for use.** The tills know prices that it has forgotten, and people were signed out that it
   believes to be signed in:

   ```bash
   ci/operator.sh $POS '{"action": "after-restore"}'
   ```

   If it answers `password authentication failed`, the passwords were changed after the time that you went back to,
   and the backup has the old ones. Give it the present ones, the owner's first, which takes a minute. Then do this step
   again:

   ```bash
   aws rds modify-db-instance --db-instance-identifier pos-$POS --apply-immediately --master-user-password \
     "$(aws secretsmanager get-secret-value --secret-id pos-$POS/database-owner --query SecretString --output text | jq --raw-output .POS_OWNER_PASSWORD)"
   ```

   ```bash
   ci/operator.sh $POS '{"action": "migrate"}'
   ```

6. **Tell Terraform** that this one is the database now. It knows the old one by its number and would go on
   looking after that.

   ```bash
   ci/terraform.sh $POS platform state rm module.database.aws_db_instance.this
   ```

   ```bash
   ci/terraform.sh $POS platform import -var release=<release> module.database.aws_db_instance.this pos-$POS
   ```

7. **Start the API** by deploying the release that ran before. It puts back the size of the group and
   whatever else step 4 has not brought along. Read the plan first: nothing in it may replace the database.

   ```bash
   ci/plan.sh $POS <release>
   ```

   ```bash
   ci/deploy.sh $POS <release> --as-planned
   ```

8. **The tills hand over again** what the database has forgotten. They keep their journals for 90 days, so
   that works for every backup there is. Watch "Journal entries" on the dashboard until it is back to normal.
9. **What people did since then is forgotten**: who was locked out, who was removed, which passwords were
   changed. The log still has it. Do again what matters, first of all the lost tills and the people who
   have left:

   ```
   filter message = "audit" and @timestamp > <the time of step 1>
   | display @timestamp, auditMerchant, auditUser, auditAction, auditSubject | sort @timestamp
   ```

10. **Also gone**, and visible to the offices: settlement files since then have to be uploaded again. A
   till that got its code since then needs a new one. Points that were spent since then show up as
   `REWARD_WITHOUT_POINTS`.
11. A till that says "The server has entry … and this till only …" replaced a broken one after the time of
    step 1. Add it as a new till; its number belongs to the old one.
12. After a week without surprises, delete `pos-prod-old`.

## New passwords for the database

Once a year, and when somebody who has seen them leaves. The tills go on offline for some minutes.

1. Raise `password_version` in `infra/platform/environments/prod.tfvars`, commit, and let the pipeline
   build it.
2. Deploy that release. Terraform gives both users of the database new passwords and replaces the
   instances, because they read theirs when they start.

Between the two, the old instances have the wrong password for new connections, so this shows up as errors
for a few minutes. For the same reason the rollout must not be cut off: if it is, deploy again.

## A till that was lost or stolen

An owner locks it out in the office, under "Stores". Its token stops working at once. What is on
its disk: the prices, its sales with the receipts, and no card numbers or passwords.

If it only broke, get a new code for the same till there. The replacement goes on with the numbers that
the server has. Sales that only the broken disk has are missing; if the disk can still be read, copy its
folder to the new device instead, and nothing is.

## A thread dump

If an instance hangs and nothing above explains it, before you restart it:

```bash
sudo docker kill --signal QUIT pos-api
```

Java then writes what every thread is doing to the log and goes on.

## Terraform says that the state is locked

Somebody else is deploying, or the machine died that did. Whoever only stops a deploy gives the lock back. Look at
the time and the name in the message and ask them. If nobody is there any more:

```bash
ci/terraform.sh $POS platform force-unlock <id from the message>
```
