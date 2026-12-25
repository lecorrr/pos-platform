# pos-platform

Software for a chain of stores in the US: tills that go on selling when the network is gone, a server
that takes over what they did, and a page for the people who run the stores.

A till works out every sale by itself, writes it to its own disk, and hands it over when it can. By then
the customer has left with the goods, so the server never says no. It does the sums again, and shows a
person what does not add up: a price that was changed at the till, a card payment that never reached the
bank, a drawer with money missing.

How it is put together, and why, is in [ARCHITECTURE.md](ARCHITECTURE.md).

## Try it

```bash
make up
make demo
```

AWS runs in an emulator on your machine, with the same Terraform that is meant for the real one. The demo lets
three stores sell for two weeks, checks that all books agree, and prints who can sign in. `make help` shows
what else there is, and `make down` gives the memory back. It needs Java 21, Node 22.22 or newer, and Docker
with Compose.
