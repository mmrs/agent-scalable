# Contributing

## Development setup

```bash
git clone https://github.com/mmrs/agent-scalable.git
cd agent-scalable
./mvnw test
```

Java 25 and Maven via the wrapper. **No broker session is required**, but a running Docker
daemon is: the suite reads recorded fixtures for the broker and starts MongoDB in a container
for the database-backed tests, which fail rather than skip when it is absent. If it passes on
a fresh clone, everything after this is a configuration problem rather than a build one.

## Running the server locally

From the **repository root**:

```bash
java -jar target/agent-server-0.0.1-SNAPSHOT.jar \
  --spring.profiles.active=dev \
  --agent.broker.fixtures=tests/fixtures \
  --agent.monitor.enabled=false \
  --agent.security.token=any-token-of-at-least-32-characters
```

The profile is not optional — a launch naming none resolves no `MONGO_URI` and stops at
startup — and `dev` expects the local MongoDB container the README starts.

`agent.broker.fixtures` set means no `sc` process is ever created. That is the offline mode,
and it is enforced at the client rather than by remembering to pass a flag.

The root matters because `secret/`, `playbooks/`, `mcp/chat/` and `output/` are looked up from the
working directory.

The console's front end lives in `frontend/` (Angular). `./mvnw` neither builds nor needs it, so
its pages answer 404 in such a run; `npm ci && npm run build` there, copied to
`target/classes/static/console/app`, brings them back. `bin/deploy.sh` builds it into the jar.

## The test suite cannot reach a real account

This is worth understanding before you add a test, because it was not true until recently
and the failure was expensive: a test cycle over fixture holdings once delivered seven real
Telegram alerts to a real phone.

- `src/test/resources/application.properties` sets `spring.profiles.default=test`, so the
  **dev profile never activates** during a test — and with it, the `spring.config.import`
  of `secret/dev.yaml` is never read, at any path.
- `src/test/resources/application-test.yaml` supplies blank credentials, a local database
  and a once-a-year monitor cron. The cron is deliberate: several contexts enable the
  monitor because `monitor_run_cycle` is conditional on it, and none of them wants a
  one-minute timer running over fixtures for the length of the suite.
- `TestsDoNotReadRealSecretsTest` fails the build if a bot token, market key or hosted
  database URI is ever in scope.

If you need a Spring context, **extend `BaseIT`** rather than writing `@SpringBootTest`
yourself. It defaults the monitor off, points the broker at fixtures and excludes the
database. A test that genuinely needs something different overrides it explicitly, which
makes the difference visible in review.

## Fixtures and baselines

Two directories outlive everything else in `tests/`, and both are load-bearing.

**`tests/fixtures/`** — 40 recorded broker envelopes in the exact shape `sc` returns, plus
three market-data ones under `finance/`. Fixtures in a shape the CLI never emits are worse
than none: the suite goes green while the live path is broken.

**`tests/baselines/`** — 20 frozen reference outputs: verdicts, realized P/L, alert
text, session modes, watch bands, chat formatting. Every parity test reads one. They **cannot be
regenerated**: they came from a separate implementation, which is what makes them an
independent check. Do not add cases to them; write an ordinary test instead.

## Writing a test that means something

The suite has several guards against tests that look like coverage and are not, because each
one caught something real:

- **`EveryTestAssertsSomethingTest`** — every test must contain something that can fail. It
  found six offenders on its first run, and all six were the detector's fault rather than
  the suite's, which is its own lesson.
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

## Pull requests

`main` changes only through a pull request, and these checks have to pass before the merge:

| Check | What it does |
|---|---|
| `verify` | Secrets scan, shell and workflow lint, front-end build, the full test suite |
| `dependencies` | Refuses a new dependency with a known vulnerability |
| `codeql` | Security and quality analysis of the Java, TypeScript, Python and workflow code |

Dependabot opens one update pull request a week for each of Maven, npm and the actions.

Turn on the push hook once per clone. It needs [gitleaks](https://github.com/gitleaks/gitleaks):

```bash
git config core.hooksPath hooks
```

`hooks/pre-push` refuses a push to `main`, a branch that does not start from `origin/main`, a
commit carrying a personal email, and any secret gitleaks finds. Put your own private words, one
extended regex per line, in `.git/private-patterns` and it refuses those too. It reads text, not
pictures.

## Commits

One reviewable change per commit, present tense, explaining the *why*. If a change fixes
something subtle, the commit message is where the failure mode belongs.

Never add AI attribution or co-author trailers.
