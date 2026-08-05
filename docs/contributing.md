# Contributing

## Development setup

No virtual environment or package install needed. The project uses only the Python
standard library.

```bash
git clone https://github.com/mmrs/agent-scalable.git
cd agent-scalable
chmod +x sc-agent
```

Run the test suite:

```bash
cd tests && python3 -m unittest discover .
```

All 98+ tests must pass. The suite runs entirely against fixture data and never
touches a real broker or network (apart from tests explicitly mocking HTTP).

## Offline development

The `--offline` flag routes every broker call to `tests/fixtures/` instead of `sc`:

```bash
./sc-agent --offline status
./sc-agent --offline report
```

You can develop and test the full UI without a Scalable Capital account.

## Regenerating fixtures

Fixtures are deterministic synthetic JSON files that mimic `sc` output. If you add
a new broker call, add a corresponding fixture:

```bash
python3 tests/make_fixtures.py
```

Fixtures contain no real portfolio data — ISINs, names and amounts are fabricated.

## The config invariant

No numeric threshold may be hardcoded in `scripts/`. A test enforces this:

```bash
python3 -m unittest tests.test_config.TestSingleSourceOfTruth.test_no_threshold_literals_in_the_engine
```

If you add a new rule that uses a percentage or a monetary amount, read it from
`config/agent.toml` via `cfg.get("your.key")` and add the key to `agent.toml`.

## Adding a new alert channel

1. Add a `Channel` subclass in `scripts/chat/alerts.py`:
   - Set `name = "yourname"` (also the key under `[alerts.yourname]` in toml)
   - Implement `enabled()`, `dedup_key()`, and `deliver()`
2. Register it in `CHANNELS = {..., "yourname": YourChannel}`
3. Add a `[alerts.yourname]` table to `config/agent.toml`
4. Add tests in `tests/test_alerts.py` following the existing patterns (mock all
   network calls; ensure the test `cfg_with()` disables your channel by default)

`monitor.py` and `dispatch()` never need to change.

## Where a new module goes

`scripts/` is grouped by domain — `core`, `broker`, `engine`, `market`, `chat`,
`reports`, `runners` — one package per concern, each with an `__init__.py` that
says in a line what belongs in it. Read that line before adding a file; if the
new module doesn't fit any of them, it probably wants its own package rather than
a home in the closest one.

Imports cross packages explicitly (`from broker import sc_client`,
`from engine.signals import …`). `scripts/` itself is on `sys.path` — set once in
`sc-agent` and once in `tests/helpers.py` — so packages are imported as
top-level names, not as `scripts.broker`.

## Code style

- Python 3.10+, standard library only
- No external dependencies — keep it that way
- No comments unless the *why* is non-obvious
- Type hints on public function signatures
- Dataclasses for structured data

## Commit conventions

- Imperative subject line, no period, ≤ 72 characters
- Body explains *why*, not *what* (the diff shows what)
- No AI tool attribution trailers

## Pull requests

- One logical change per PR
- Tests must pass (`cd tests && python3 -m unittest discover .`)
- If you change a threshold default in `agent.toml`, update the relevant table in
  `docs/configuration.md`
- If you change the verdict model, update `docs/architecture.md`

## Filing issues

Please include:
- The `sc` CLI version (`sc --version`)
- Python version (`python3 --version`)
- The command you ran and the full output
- Whether `--offline` reproduces the issue
