"""Shared test scaffolding."""

from __future__ import annotations

import atexit
import os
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

AS_OF = date(2026, 7, 30)

AAPL = "US0378331005"
MU = "US5951121038"
CRWD = "US22788C1053"
ASML = "NL0010273215"
VWCE = "IE00BK5BQT80"
NVDA = "US67066G1040"
SNDK = "US80004C1018"


def config(tmp: Path | None = None, extra: str = ""):
    """Load the real agent.toml, optionally with extra TOML appended.

    Tests run against the shipped config on purpose: if someone changes a
    default in agent.toml, the tests that assert on behaviour should be the
    thing that notices.
    """
    from config import Config

    source = (PROJECT_ROOT / "config" / "agent.toml").read_text(encoding="utf-8")
    if not extra:
        return Config.load(PROJECT_ROOT / "config" / "agent.toml")
    assert tmp is not None, "appending config requires a tmp dir"
    path = tmp / "agent.toml"
    path.write_text(source + "\n" + extra, encoding="utf-8")
    return Config.load(path)


def client(cfg=None):
    from sc_client import ScClient

    return ScClient(cfg or config(), fixture_dir=FIXTURES)


def snapshot(cfg=None, *, with_charts: bool = True):
    import snapshot as snap_mod

    cfg = cfg or config()
    return snap_mod.take(cfg, client(cfg), with_charts=with_charts, as_of=AS_OF)


def signals_for(snap, cfg):
    import signals as sig_mod

    return sig_mod.evaluate(snap.context)


def find(signals, rule: str, isin: str, lot_id: str | None = None):
    for s in signals:
        if s.rule == rule and s.isin == isin and (lot_id is None or s.lot_id == lot_id):
            return s
    return None
