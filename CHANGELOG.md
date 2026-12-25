# Changelog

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
