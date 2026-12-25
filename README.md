# pos-platform

Software for a chain of stores in the US: tills that go on selling when the network is gone, a server
that takes over what they did, and a page for the people who run the stores.

A till works out every sale by itself, writes it to its own disk, and hands it over when it can. By then
the customer has left with the goods, so the server never says no. It does the sums again, and shows a
person what does not add up: a price that was changed at the till, a card payment that never reached the
bank, a drawer with money missing.

How it is put together, and why, is in [ARCHITECTURE.md](ARCHITECTURE.md).

## Check it

```bash
ci/check.sh
```

It needs Java 21, Node 22.22 or newer, and Docker: the tests start their own PostgreSQL. GitHub runs the same script for every commit.
