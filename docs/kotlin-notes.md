# Kotlin, for somebody who comes from Java

Notes from writing this project. Each one names the place in the code where the idea earns its keep, and
what went wrong on the way.

## The parts that change how code looks

**Null is part of the type.** `String?` may be missing and `String` may not, so most checks move to the edge
where data comes in. `SalesController` reads a sale with `oneOrNull<SaleRow>() ?: throw ApiProblem.notFound("sale")`,
and after that line the compiler knows that there is one. For Java libraries this only works if they say what
may be null. Spring does, and the compiler option `-Xjsr305=strict` in `pos.kotlin.gradle.kts` makes Kotlin
believe it. Without such marks a type from Java is written `String!`, and the compiler lets you do anything
with it, including what throws a `NullPointerException`.

**Data classes** are records with `copy()`. The register changes its state only as
`shop.value.copy(lastSeq = lastSeq)`, so what is on the disk and what is in memory change together or not at
all (`Sync.kt`). The class is not deeply immutable: a `MutableList` inside it stays mutable.

**Sealed types with `when`** do what a sealed interface with a `switch` does in Java 21. `Operator.kt` has
three commands and no `else`, so a fourth command does not compile until somebody decides what it does.

**Extension functions** add a method to a class that is not yours. `Sql.kt` gives Spring's `JdbcClient` four of
them, and the SQL in the whole API reads `db.sql("…", "sale" to id).one<Sale>()`. They are static methods
underneath: they see no private fields, and a member of the same name wins without a word.

**`reified`** is what makes `one<Sale>()` possible. The function is inlined where it is called, so `T` is a
real class there and `T::class.java` works, which no generic method in Java can do. An inline function may only
use what its callers can see too. That is why `EntryReader` has a second `read` that takes the class.

**Everything is final.** Spring wants to make subclasses for `@Transactional` and `@Configuration`, so the
compiler plugin `kotlin("plugin.spring")` opens the classes with Spring's annotations. A class without one stays
closed, and a proxy for it fails at the start and not before.

## Coroutines

The register and the simulator use them, because they wait for many things at once and have to be able to stop. The
API does not. JDBC blocks its thread anyway, and with 15 connections to the database there is work for 15 threads, so
one for each request will do. Virtual threads are the other way, and here is [why they are not in
use](performance.md#virtual-threads-made-it-hang).

**A coroutine belongs to somebody.** `coroutineScope { … }` returns when everything that was started inside is
over, and if one part fails the others are cancelled. The simulator needs that for a power cut: it cancels the
till with its background sync, and nothing goes on writing to the disk (`SimulatedTill.kt`). With threads that
is a list of futures and a promise to clean up.

**Cancelling is an exception.** `delay` and every other suspension point throw a `CancellationException`. So
`catch (e: Exception)` around a suspending call swallows the end of the coroutine, and `runCatching` does the
same. The code here names the exceptions that it can do something about. The one place that catches
everything, `JournalFile`, throws it again.

**Tests ran in another mode than a till.** Gradle runs tests with assertions, and then coroutines switch to a debug mode
in which they copy the exceptions they hand around. Without it, the exception of a cancelled job says that it cannot be
copied, and Ktor 3.6.3 takes that for "there is no exception":

```kotlin
val channel = ByteChannel()
channel.cancel(Job().apply { cancel() }.getCancellationException())
channel.readBuffer() // throws in a test, and returns nothing at all in a till
```

So when a request was cancelled just as its answer came in, the answer looked empty. Ktor missed 500 bytes and threw an
`IllegalStateException`, which is not the quiet end of one coroutine but the end of all in its scope. Half a million
requests in tests never showed it, and one of 48 runs of the simulator did. The tests of the register now run with
`kotlinx.coroutines.debug=off`, and in the HTTP client the cancellation wins (`letCancellingWin` in `HttpPosServer.kt`).

**Clean-up that has to talk to somebody** needs `withContext(NonCancellable)`. When a sale is cancelled halfway,
the till has to give back the card payment, and in a coroutine that is already cancelled the call to the
terminal would end at once (`Till.change`).

**`Mutex` is not `synchronized`.** It suspends instead of blocking the thread, which is the point, and it is not
reentrant: a function that holds it and calls another one that wants it waits for itself for ever. In `Till`
only the public functions take the lock.

**`withTimeoutOrNull(INTERVAL) { news.receive() }`** is a whole pattern in one line: sleep for 30 seconds or until
somebody sells something, whichever comes first (`Sync.run`).

**Tests own the time.** `runTest` skips every `delay`, so a test of an hour of retries takes a millisecond. The
wall clock is not part of that. The register therefore takes a `java.time.Clock` in its constructor.

## Java and Kotlin in one project

`pricing/` is Java, and everything else calls it. That goes smoothly in this direction. What a record is made of
are properties in Kotlin (`priced.netCents`), while any other method of it stays one (`priced.totalCents()`), and
`@NullMarked` on the package gives Kotlin exact types.

The other direction is where the annotations come from. Java sees a default argument only with `@JvmOverloads`,
and a companion function as `Companion.of(…)` unless it says `@JvmStatic`. No Java calls Kotlin here, so there is
not one of them.

**Kotlin has no checked exceptions.** `throw IOException()` compiles anywhere. In the register, where a disk that
fails is part of the job, the types of the results say what can go wrong instead: `Status.NeedsHelp`,
`CardTerminal.Answer`.

## The tools

- **Gradle with Kotlin** checks the build file while you write it. Versions live in `gradle/libs.versions.toml`,
  and what modules have in common in `build-logic/`. The accessor `libs.…` does not exist inside those shared
  plugins, which is why they say `libs.findLibrary("…")`.
- **ktlint** through Spotless ends every discussion about layout, `allWarningsAsErrors` the one about warnings.
- **Jackson needs its Kotlin module.** It calls the constructor of a data class, so a missing field is an error
  and not a zero. kotlinx.serialization, which the register uses, is a compiler plugin instead of reflection. It
  starts faster, and a class without `@Serializable` does not compile.
- **Mutation tests** run on the Java module only. PIT reads bytecode, and the bytecode of Kotlin has many
  branches that nobody wrote, for null checks and default arguments, so half of the surviving mutants are noise.
