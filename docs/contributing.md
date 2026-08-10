# Contributing

## Development setup

```bash
git clone https://github.com/mmrs/agent-scalable.git
cd agent-scalable
./mvnw test
```

Java 25 and Maven via the wrapper. **No broker session and no database are required** — the
suite runs against recorded fixtures and in-memory stores. If it passes on a fresh clone,
everything after this is a configuration problem rather than a build one.

## Running the server locally

From the **repository root**:

```bash
java -jar target/agent-server-0.0.1-SNAPSHOT.jar \
  --agent.broker.fixtures=tests/fixtures \
  --agent.monitor.enabled=false
```

`agent.broker.fixtures` set means no `sc` process is ever created. That is the offline mode,
and it is enforced at the client rather than by remembering to pass a flag.

The root matters because `agent.reports.output-dir` is relative. Launched from anywhere else,
reports land beside that directory instead of in the archive, and `list_reports` finds nothing —
it is not an error, just a quietly empty answer.

## The test suite cannot reach a real account

This is worth understanding before you add a test, because it was not true until recently
and the failure was expensive: a test cycle over fixture holdings once delivered seven real
Telegram alerts to a real phone.

- `src/test/resources/application.properties` sets `spring.profiles.default=test`, so the
  **dev profile never activates** during a test — and with it, the `spring.config.import`
  of `secret/dev.yaml` is never read, at any path.
- `src/test/resources/application-test.yaml` supplies blank credentials, a local database
  and a 24-hour monitor interval. The interval is deliberate: several contexts enable the
  monitor because `run_monitor_cycle` is conditional on it, and none of them wants a
  one-minute timer running over fixtures for the length of the suite.
- `TestsDoNotReadRealSecretsTest` fails the build if a bot token, market key or hosted
  database URI is ever in scope.

If you need a Spring context, **extend `BaseIT`** rather than writing `@SpringBootTest`
yourself. It defaults the monitor off, points the broker at fixtures and excludes the
database. A test that genuinely needs something different overrides it explicitly, which
makes the difference visible in review.

## Fixtures and baselines

Two directories outlive everything else in `tests/`, and both are load-bearing.

**`tests/fixtures/`** — 30 recorded broker envelopes in the exact shape `sc` returns.
Fixtures in a shape the CLI never emits are worse than none: the suite goes green while the
live path is broken.

**`tests/baselines/`** — 20 frozen outputs from the retired Python implementation: verdicts,
realized P/L, alert text, session modes, watch bands, chat formatting. Every parity test
reads one. They **cannot be regenerated** — the implementation that produced them is gone —
so they are the retired system's testimony about behaviour the port promised to preserve.

Adding a case to a baseline is therefore a one-way door. Do it only when the case is one the
old system genuinely covered.

## Writing a test that means something

The suite has several guards against tests that look like coverage and are not, because each
one caught something real:

- **`EveryTestAssertsSomethingTest`** — every test must contain something that can fail. It
  found six offenders on its first run, and all six were the detector's fault rather than
  the suite's, which is its own lesson.
- **`NothingIsBuiltAndUnreachableTest`** — a class that is constructed and never called. Four
  components had passing unit tests and did nothing; a unit verified in isolation is still
  verified when isolation is the bug.
- **`ClaimedTestsExistTest`** — a test named in the task notes must exist.

Two habits worth copying from the history here. **Mutate before you trust a guard**: break
the thing it protects and confirm it fails, because more than one guard in this repository
passed against a mutation until it was checked. And **prefer a structural assertion over a
substring**: a check that the source contains `List<WatchedInstrument> watchlist` passes
after the field is renamed to `watchlistX`, which is how one guard here manufactured
reassurance for an afternoon.

## Code style

Tabs, 100-column soft limit, standard Java conventions.

Comments explain **why**, never what. The bar is: would a reader otherwise second-guess this,
or is there a non-obvious constraint, workaround or consequence behind it? A comment
restating the code is noise; a comment recording the failure a line prevents is the most
valuable thing in the file.

## Commits

One reviewable change per commit, present tense, explaining the *why*. If a change fixes
something subtle, the commit message is where the failure mode belongs.

Never add AI attribution or co-author trailers.
