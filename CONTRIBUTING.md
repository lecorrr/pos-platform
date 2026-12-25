# Working in this repository

Read [ARCHITECTURE.md](ARCHITECTURE.md) first: what the modules own, what they may use, and why.

## Commands

| What | Command |
|---|---|
| Everything the pipeline checks | `make -j3 check` |
| One module | `./gradlew :register:check` |
| One test | `./gradlew :api:test --tests '*JournalTest'` |
| The page | `cd backoffice && npm run check` |
| Terraform, scripts, alerts, images, secrets | `make check-configuration` |
| Layout of everything | `make format` |
| Try a change | `make up` once, then `make deploy` after each change |
| Try a change of the page | `cd backoffice && npm run dev`, while the platform runs |
| Whether it still adds up | `make e2e`, `make drills` for anything about failures, `local/stress.sh rush` for anything about load |

Tests start their own PostgreSQL and AWS emulator in Docker. Nothing needs to run before.

## Rules

1. **The contract comes first.** Change `contracts/*.yaml`, then the code. Types of the server, the till and the
   page are generated from it on every build. Nobody edits or commits them.
2. **The server never refuses a sale.** What is wrong with one becomes a discrepancy, or puts the entry into
   quarantine. Only trouble with the database fails a batch, and then the till sends it again.
3. **The till writes first and talks later.** Nothing counts before `JournalFile.append` has returned.
4. **Money is a `Long` in cents.** Rates are whole millionths. Only `pricing` rounds.
5. **Data of a merchant is only reached through `MerchantTransactions`,** with the merchant of the caller. An id
   in an address or a body is a claim. A new table needs a policy in its migration, and `schema`'s tests fail
   without one.
6. **A migration that is out is never edited.** The release before has to work with the new schema: add a
   column in one release, rely on it in the next. Sessions and cursors are read by both releases too while one
   takes over from the other, so nothing in them changes.
7. **A new route is closed** until `SecurityConfig` opens it. `AccessRulesTest` tries every operation of the contracts
   without a caller, with the wrong role and as another merchant.
8. **Time comes from the `Clock` that was passed in,** never from `Instant.now()`.
9. **Catch what you can do something about.** Everything else may travel up. No `runCatching`, and no `catch` that
   hides something without saying why.
10. **Warnings are errors.** Suppress one only with a comment that says why.
11. **A comment says why, not what.** Plain words, no history. That belongs in the commit.
12. **A fix starts with a test that fails without it.** For a rule that matters, break it on purpose and see that
    a test notices.

## Be careful with

- Anything with `staging` or `prod` as the environment. `local` is the emulator, and the only one to try things on.
- `make down` and `make purge`, which delete data and images.
- New dependencies. If one is really needed: a version that has been out for a week, in `gradle/libs.versions.toml` or
  `package.json`, and new lock files:

```bash
./gradlew :api:dependencies --write-locks
```

## Where things go wrong

- `ci/run.sh local tools …` sends every request of `curl` to the emulator. For anything else, `curl --disable`.
- PostgreSQL's policies call `current_setting` for each row. Do not "fix" that with a subquery, see
  [docs/performance.md](docs/performance.md).
- `*.localhost` always means the browser's own machine to Chromium.
- The emulator keeps its account in memory. After it has stopped, `make down` and `make up`.
- The emulator makes about 150 receipts a second, and fewer the longer its queue is. Right after a stress test that was
  stopped halfway, `make e2e` waits for its receipt in vain.
