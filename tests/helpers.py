"""Shared test scaffolding."""

from __future__ import annotations

import atexit
import os
import re
import shutil
import sys
import tempfile
from datetime import date
from pathlib import Path

PROJECT_ROOT = Path(__file__).resolve().parent.parent
FIXTURES = PROJECT_ROOT / "tests" / "fixtures"
sys.path.insert(0, str(PROJECT_ROOT / "scripts"))

# Redirect all local state to a throwaway directory, before any module reads it.
# Without this the suite writes fixture transactions and lots straight into the
# real data/ directory, producing a ledger that mixes sample instruments with
# genuinely-held ones — wrong, and wrong in a way that looks plausible.
_SANDBOX = tempfile.mkdtemp(prefix="sc-agent-tests-")
os.environ["SC_AGENT_DATA_DIR"] = _SANDBOX
atexit.register(lambda: shutil.rmtree(_SANDBOX, ignore_errors=True))

_CACHE_SANDBOX = tempfile.mkdtemp(prefix="sc-agent-tests-cache-")
os.environ["SC_AGENT_CACHE_DIR"] = _CACHE_SANDBOX
atexit.register(lambda: shutil.rmtree(_CACHE_SANDBOX, ignore_errors=True))

AS_OF = date(2026, 7, 30)

AAPL = "US0378331005"
MU = "US5951121038"
CRWD = "US22788C1053"
ASML = "NL0010273215"
VWCE = "IE00BK5BQT80"
NVDA = "US67066G1040"
SNDK = "US80004C1018"


_ISIN_RE = re.compile(r'\s*isin\s*=\s*["\']([^"\']+)["\']')


def _strip_instrument_blocks(source: str, isins: set[str]) -> str:
    """Drop any shipped `[[instrument]]` block whose isin is in `isins`.

    Some test-fixture ISINs (AAPL, MU, CRWD, ASML, NVDA, ...) are also real
    holdings/watchlist names in the shipped config now that it carries
    finance_symbol overrides — so a test appending its own `[[instrument]]`
    block for the same isin would otherwise collide with config.py's
    duplicate-block validation. The test's block always wins.
    """
    if not isins:
        return source
    lines = source.splitlines(keepends=True)
    out: list[str] = []
    i = 0
    while i < len(lines):
        if lines[i].strip() == "[[instrument]]":
            j = i + 1
            block_isin = None
            while j < len(lines) and not lines[j].strip().startswith("[[instrument]]") \
                    and not lines[j].startswith("#"):
                m = _ISIN_RE.match(lines[j])
                if m:
                    block_isin = m.group(1)
                j += 1
            if block_isin not in isins:
                out.extend(lines[i:j])
            i = j
            continue
        out.append(lines[i])
        i += 1
    return "".join(out)


def config(tmp: Path | None = None, extra: str = ""):
    """Load the real agent.toml, optionally with extra TOML appended.

    Tests run against the shipped config on purpose: if someone changes a
    default in agent.toml, the tests that assert on behaviour should be the
    thing that notices.
    """
    from core.config import Config

    source = (PROJECT_ROOT / "config" / "agent.toml").read_text(encoding="utf-8")
    if not extra:
        return Config.load(PROJECT_ROOT / "config" / "agent.toml")
    assert tmp is not None, "appending config requires a tmp dir"
    extra_isins = set(_ISIN_RE.findall(extra))
    source = _strip_instrument_blocks(source, extra_isins)
    path = tmp / "agent.toml"
    path.write_text(source + "\n" + extra, encoding="utf-8")
    return Config.load(path)


def client(cfg=None):
    from broker.sc_client import ScClient

    return ScClient(cfg or config(), fixture_dir=FIXTURES)


def snapshot(cfg=None):
    from broker import snapshot as snap_mod

    cfg = cfg or config()
    return snap_mod.take(cfg, client(cfg), as_of=AS_OF)


def verdicts_for(snap, cfg=None):
    from engine import signals as sig_mod

    return sig_mod.evaluate(snap.context)


def find(verdicts, isin: str):
    return next((v for v in verdicts if v.isin == isin), None)
