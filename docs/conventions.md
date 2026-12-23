# Code conventions

The rules this codebase is written to. They are here so they do not have to be repeated in
review, and so an agent working in this repository can pick them up without being told again.

Where an existing class does not follow one of these, it is a defect to be refactored, not a
precedent. `docs/contributing.md` covers process; this file covers shape.

---

## 1. Layers are named after what they are

Every class in a layer carries that layer's suffix, and lives in that layer's package.

| Layer | Package | Suffix | Example |
| --- | --- | --- | --- |
| Entity — a stored document | `<domain>/entity/` | `*Entity` | `config/entity/InstrumentEntity` |
| Repository — data access | `<domain>/repository/` | `*Repository` | `config/repository/InstrumentRepository` |
| Service — behaviour | `<domain>/service/` | `*Service` | `config/service/InstrumentTableService` |
| Controller — a console page | `<domain>/controller/` | `*Controller` | `console/controller/ConsoleController` |

No exceptions for classes that feel like something else. A class that reads two sources and
caches the result is a service; a class that talks to a collection is a repository. If a name
reads awkwardly with the suffix, the class is probably doing two things.

MCP tool classes (`mcp/*Tools`) are the transport surface, not a layer, and keep their name.
Controllers serve the console only: the MCP port's chain refuses every path but `/mcp`, so a
controller is reachable through the console's port alone.
Configuration classes keep `*Configuration`. Mongock change units keep `M00N<Subject>`.

`security/` keeps its three classes in the package root, and this is the rule rather than an
oversight. `BearerTokenFilter` extends `OncePerRequestFilter`, where the `*Filter` suffix is
Spring's contract and not ours to restyle; `LoopbackOnlyGuard` and `ProdDatabaseGuard` run at
startup and refuse to launch, which is not what any of the three layers above describe.

They do not move to `config/` either — that package is where tunables are bound and validated,
and a filter is not a tunable. Naming them `*Service` and filing them under `security/service/`
would say they are ordinary behaviour, which is the one thing they are not: this is the safety
perimeter, and a reader who has to be told where it lives has already been misled.

## 2. Data access uses Spring Data, not hand-written queries

A collection gets a `MongoRepository` interface. Find, list, insert, delete and save come from
the framework; nothing hand-writes them.

```java
public interface InstrumentDocumentRepository extends MongoRepository<InstrumentEntity, String> {
}
```

The rest of the code depends on a narrow port (`InstrumentRepository`) with a Mongo adapter
behind it. One reason that port exists, and no others count: test doubles, since
`MongoRepository` is a twenty-method interface no hand-written fake can implement. It used to
have a second — running with no database — and that mode is gone: MongoDB is required, and no
in-memory adapter exists (§9).

Prefer **saving an entity** over composing an `Update`. An update document skips both the
`@Version` check and the auditing callback, so an entity carrying those annotations would have
them as decoration. The exception is a write whose correctness *is* server-side atomicity — a
`$inc` that two overlapping writers must not lose — which is expressed as an annotated
`@Update` method on the repository interface, never as a read-modify-write.

**A store refactor must not change what is on disk.** Whatever the code becomes, a document
written by the previous implementation has to read back unchanged, and the test that proves it
inserts one exactly as the old code wrote it — same field types, no `_class` hint — and asserts
the round trip. Where a field's *type* is the guarantee — `Decimal128` so a wrong-typed value
fails the load, a `String` so a price never round-trips through a double — the entity carries
the wire type and the adapter owns the translation to the domain's type. The entity is the
format; the adapter is the meaning.

**"This run reads fixtures" has one definition**: `FixtureRun.isFixtureRun`. Every domain gates
persistence on that same predicate — never a hand-rolled `isBlank` — because a fixture run that
persists is a safety failure, and a rule enforced in several places at once must not be able to
drift between them.

**Collections are named `snake_case`**: `alert_state`, `cycle_state`, `usage_events`. One word
needs no underscore (`instruments`). The name lives on the entity's `@Document` annotation —
in a `COLLECTION` constant when a test needs to reference it — and nowhere else. Mongock's own
`mongockChangeLog`/`mongockLock` are the library's names, not ours to restyle.

## 3. Timestamps are annotations, not machinery

`@CreatedDate` and `@LastModifiedDate` on the entity. No `AuditorAware`, no `ThreadLocal` carrying
"who is writing", no configuration class whose job is to fill in a field.

**For MongoDB the annotations do nothing on their own.** Unlike JPA, Boot does not enable Mongo
auditing by default: without `@EnableMongoAuditing` in the context no `AuditingEntityCallback` is
registered and the fields stay null forever, which looks exactly like a row nothing has written to.
`MongoAuditingConfiguration` is that annotation and nothing else. Two further traps worth knowing:
the callback fires on `save` and never on an `Update`, and a repository built by hand from
`new MongoRepositoryFactory(template)` in a test does not register the callbacks at all — so a
timestamp assertion has to run in a real context.

Where the *source* of a change matters, it is passed explicitly as a value — a `by` field on the
change record — so it travels with the write instead of being ambient.

## 4. Library calls, not hand-rolled checks

Use what the framework already ships:

| Instead of | Use |
| --- | --- |
| `s == null \|\| s.isBlank()` | `StringUtils.hasText(s)` |
| `c == null \|\| c.isEmpty()` | `CollectionUtils.isEmpty(c)` |
| `x == null` in a condition | `Objects.isNull(x)` / `Objects.nonNull(x)` |
| a hand-written null-safe compare | `ObjectUtils` |

These are `org.springframework.util.*` and `java.util.Objects`. Apache Commons
(`commons-lang3`, `commons-io`) is **not** a dependency; add it to `pom.xml` deliberately if a
specific API is wanted, rather than reimplementing it locally.

## 5. Import types; do not write packages inline

`capital.scalable.agent.engine.service.WatchBandService` in a signature is noise, and it hides the
shape of a method behind its own length. Import the type and use its simple name.

```java
// no
capital.scalable.agent.config.InstrumentSettings instruments

// yes — with `import capital.scalable.agent.config.InstrumentSettings;`
InstrumentSettings instruments
```

The one legitimate use is a genuine name clash inside one file, and then only for the loser.

Imports are grouped, blank line between groups, in this order: `java.*` / `jakarta.*`, then
third-party (Lombok, Jackson, JUnit, AssertJ, MongoDB), then `capital.scalable.*`, then
`org.springframework.*`, then `static` imports last.

## 6. Javadoc is the exception

There is too much prose in this repository per line of Java, and it is being cut.

Write Javadoc only where the code cannot say it itself:

- an invariant that is not visible from the signature,
- a rejected alternative that would look correct to the next reader,
- a safety rule, or a consequence that is expensive to rediscover.

**Three lines is the cap on a paragraph**, not on a comment. A class with two distinct reasons to
explain gets two paragraphs of three lines, not one of six — and not one reason deleted to fit. The
reason a comment exists is worth keeping; the retelling around it is not. Keep the bug that prompted
it, in the clause naming the consequence, and drop the account of how it was found:

```java
// no — the story
// Logged, not merely counted. A failed count tells the caller that nothing arrived and
// nothing about why, which is the state this very method was debugged from: the file sent
// by hand and refused by the agent, with no record of what Telegram said.

// yes — the consequence
// Logged, not merely counted: a count says nothing arrived and nothing about why.
```

Do **not** write doc that restates a method name or explains at paragraph length what one `if`
does. A comment earns its place by saying something the reader could not have worked out, and it
keeps that place by being short enough to read.

## 7. Beans declare themselves; `@Bean` is for what cannot

A class the project owns is annotated where it lives — `@Service` on the service, and
`@Profile`/`@ConditionalOnProperty` on the same class when it is conditional. Do not add a
`@Bean` method that does nothing but call a constructor: that spreads one class's wiring across
two files, and the configuration grows without saying anything. `@Value` on a constructor
parameter works in a scanned class, so needing configuration is **not** a reason to hand-wire.

Write a `@Bean` method when the container cannot express the decision:

- **the type is not ours** — `Clock`, `ConnectionDriver`, `SecurityFilterChain`,
  `ApplicationRunner`;
- **which implementation is a runtime choice** — `answerBackend`, which returns a backend or a
  lambda that explains why there is none, and the chat audit's repository, which a fixture run
  replaces with one that keeps nothing;
- **the object needs assembling after construction** — a collaborator set by a method call, as
  `FinanceClient` gets its usage recorder;
- **a constructor argument is computed from another bean** — a derived value rather than the bean
  itself, as `BackgroundStatusService` takes the clock already set to the market's zone. Injecting
  the properties instead would drag them into every test.

When a class stays hand-wired, say why on the class. `BackgroundStatusService` carries that note;
`StartupNoticeService` next to it is a plain `@Service` with `@Profile("prod")` and an
`@EventListener`, which is what the default looks like.

One trap the annotated form removes: a listener bean and the service it calls both need the same
`@Profile`, and gating only the service makes every other profile fail to start on an unresolvable
dependency. One annotated class with one `@EventListener` method cannot be half-gated.

## 8. Configuration is the source of every tunable

No threshold, window or cooldown is a literal in code — `agent.*` in the `settings` collection
(defaults in `settings-seed.yaml`) or, for protected keys, `application.yaml`, bound through
`AgentProperties`, enforced by `ThresholdsAreNeverHardcodedTest`. A `@Value` with no
default is preferred over one with a default, so a missing key fails at startup and names itself.

## 9. Tests

Concrete integration tests are named `*IntegrationTest`; the `*IT` suffix is reserved for shared
base classes (`BaseIT`, `MongoBackedIT`) and fixture-driven suites. The suffix carries no build
semantics — there is no Failsafe phase and everything runs under `./mvnw test`. Mongo-backed
tests are not segregated by name either; when Docker is absent they fail rather than skip.

Real MongoDB over in-memory repository fakes: a repository double belongs in
`MongoTestSupport`-backed tests, not a map pretending to be the store — identity and ordering
are decided by the database, and an in-memory copy of them is a second implementation to keep
honest. No `InMemory*Repository` fake exists. Mockito is permitted for what a real store
cannot express: `spy(realStore)` with `doThrow` for failure
injection, `verify` for call counting, `mock` for doubles whose *presence* is the whole point.
Rich behavioural fakes that capture sequences (`RecordingTelegram` and kin) stay hand-written —
a fake with real behaviour is clearer than a page of stubbing.

Repository tests against a real database go through `MongoTestSupport`: one handle owning the
connect/drop/close lifecycle, repositories built from the real Spring Data factory because what
is under test includes what the framework does with the entity's annotations. That factory
registers no auditing callbacks — a timestamp assertion belongs in a context test (§3), not
here.

Every guard test proves it can fail. A scan asserts it found something, a regex asserts it
matches a real example, and a rule that permits an empty result says so explicitly. A check that
passes vacuously is worse than no check, because it reads like the strongest kind.

The suite runs with no broker, but needs a Docker daemon for the database-backed tests:

```bash
./mvnw test
```

The suite assumes a POSIX host, like the server itself — macOS and Linux are the platforms
(`docs/limitations.md`); on Windows, run it under WSL.

## 10. A fact is stated in several places; change them together

A claim about behaviour is never in one file. Whether `amount` includes fees is answered in the
record's Javadoc, in the ledger that consumes it, in the MCP tool description the user reads, and
in the name of the test that pins it. Implementation work touches one of those and leaves the rest
saying the old thing.

So before writing a claim, search for it; before correcting one, search again and fix every copy.
A correction applied to one site out of four leaves three that now disagree, and the next reader
believes whichever they open first. The site that prompted the change is rarely the only one.

This is not hypothetical. `RealizedLedgerService` states that `amount` is gross of fees, and the
opposite claim has reached a user as fact. A correction that lands in one place leaves
`Trade.pricePerShare` and a test name still asserting the old one, which is why
`FeesAreGrossEverywhereTest` fails the build on the second copy.

Where a claim is load-bearing, pin it rather than trusting the next sweep. §8 does this for
thresholds and §6 for paragraph length; a claim the user can act on earns the same treatment, so
the second copy fails the build the day it appears.

## 11. A tool is named `module_feature`

The module the tool belongs to first, then what it does: `portfolio_status`, `report_pnl`,
`reminder_create`. Not `get_`/`set_`/`build_` prefixes — those sorted the surface by verb, so
the five report tools sat under four different letters and nothing grouped.

A module of more than one word is hyphenated, and the underscore stays the separator between
module and feature: `broker_session_status`, `earnings_last_report`. One character means "still the
module name", the other means "now the feature".

The module is the one the tool's class already declares — `PortfolioTools`, `ReportTools`,
`SessionTools` — so the grouping is not invented for the name.

Renaming a tool is a breaking change to a public surface. It has to move together with the chat
allow-list in `application.yaml`, the `permissions.allow` block in `.claude/settings.json`, the
skills under `.claude/skills/`, `docs/`, and `FeatureSurfaceTest`'s CLI mapping. The first two are
AGENTS.md rule 4 and are the user's to edit.

---

## 12. Commit style and AI signatures live in `AGENTS.md`

Deliberately not restated here. As a numbered convention titled "Commit messages…", the
no-signature rule reads as commit-scoped, and a PR body then carries the footer. A rule about
what the repo *emits* belongs in the file every session loads, not in one read on the way to
something else.

---

## Safety rules override all of this

`AGENTS.md` states four absolute rules — never trade, never log in or out on your own, never invent a
number, never change safety settings. Nothing in this file licenses touching what those
protect. A refactor
that would make the safety perimeter less enforceable is not a refactor worth having.


## The `ingest` package

Only `ingest` and `broker` may use `ScClient`. A new dataset gets an ingest service that stores it and
records `ingest_state`; readers take the stored copy and state its age. `OnlyIngestReadsTheBrokerTest` enforces it.
