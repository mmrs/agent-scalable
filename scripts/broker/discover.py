"""Print the real shape of `sc --json` responses, to reconcile normalize.py.

The candidate paths in normalize.py were written before broker access existed.
This runs each read command once and reports the key paths that actually come
back, plus which of the expected fields resolved and which did not.

Values are redacted by default — reconciling field *names* never requires
printing portfolio figures to a terminal. Pass --raw if you need samples.

    python3 scripts/discover.py                 # structure only
    python3 scripts/discover.py --raw           # include sample values
    python3 scripts/discover.py --command "broker holdings"
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))   # scripts/, the package root

from broker import normalize as nz                                     # noqa: E402
from core.config import load as load_config                     # noqa: E402
from broker.sc_client import ScClient, ScError                    # noqa: E402

PROBES = [
    ("whoami", {}),
    ("broker overview", {}),
    ("broker holdings", {}),
    ("broker watchlist", {}),
    ("broker cash-breakdown", {}),
    ("broker transactions", {"page_size": 3}),
]

# What each command must yield for the agent to work, and the candidates tried.
EXPECTATIONS = {
    "broker holdings": [
        ("isin", nz.ISIN_PATHS), ("name", nz.NAME_PATHS), ("ticker", nz.TICKER_PATHS),
        ("quantity", nz.QUANTITY_PATHS), ("price", nz.PRICE_PATHS),
        ("avg_cost", nz.AVG_COST_PATHS), ("prev_close", nz.PREV_CLOSE_PATHS),
        ("value", nz.VALUE_PATHS), ("currency", nz.CURRENCY_PATHS),
    ],
    "broker watchlist": [
        ("isin", nz.ISIN_PATHS), ("name", nz.NAME_PATHS),
        ("price", nz.PRICE_PATHS), ("prev_close", nz.PREV_CLOSE_PATHS),
    ],
    "broker transactions": [
        ("tx_id", nz.TX_ID_PATHS), ("type", nz.TX_TYPE_PATHS),
        ("date", nz.TX_DATE_PATHS), ("isin", nz.ISIN_PATHS),
        ("quantity", nz.TX_QTY_PATHS), ("price", nz.TX_PRICE_PATHS),
        ("fees", nz.TX_FEE_PATHS), ("total", nz.TX_TOTAL_PATHS),
    ],
}

LIST_KEYS = {
    "broker holdings": ("holdings", "positions", "items", "data", "results"),
    "broker watchlist": ("watchlist", "items", "instruments", "data", "results"),
    "broker transactions": ("transactions", "items", "data", "results"),
}


def redact(value):
    if isinstance(value, bool):
        return "<bool>"
    if isinstance(value, (int, float)):
        return "<number>"
    if isinstance(value, str):
        return f"<str len={len(value)}>"
    return f"<{type(value).__name__}>"


def walk(node, prefix="", depth=0, raw=False, out=None):
    out = out if out is not None else []
    if depth > 5:
        return out
    if isinstance(node, dict):
        for key, value in node.items():
            path = f"{prefix}.{key}" if prefix else key
            if isinstance(value, (dict, list)):
                walk(value, path, depth + 1, raw, out)
            else:
                sample = repr(value)[:60] if raw else redact(value)
                out.append((path, sample))
    elif isinstance(node, list):
        out.append((f"{prefix}[]", f"list of {len(node)}"))
        if node:
            walk(node[0], f"{prefix}[0]", depth + 1, raw, out)
    return out


def check(command, records, raw):
    """Report which expected fields resolved against the first record."""
    expectations = EXPECTATIONS.get(command)
    if not expectations or not records:
        return
    sample = records[0]
    print("\n  expected field → resolved path")
    missing = []
    for label, candidates in expectations:
        hit = None
        for path in candidates:
            if nz.dig(sample, path) is not nz._MISSING:
                hit = path
                break
        if hit:
            value = nz.dig(sample, hit)
            shown = repr(value)[:40] if raw else redact(value)
            print(f"    ✓ {label:<12} {hit:<28} {shown}")
        else:
            missing.append((label, candidates))
            print(f"    ✗ {label:<12} {'— none matched':<28}")
    if missing:
        print("\n  UNRESOLVED — add the real path to the matching tuple in normalize.py:")
        for label, candidates in missing:
            print(f"    {label}: tried {', '.join(candidates)}")


def probe(client, command, flags, raw):
    print("\n" + "═" * 76)
    print(f"  sc {command} --json")
    print("═" * 76)
    try:
        payload = client.run(command, **flags)
    except ScError as exc:
        print(f"  FAILED: {exc}")
        return

    print(f"  envelope unwrapped → {type(payload).__name__}")
    if isinstance(payload, dict):
        print(f"  top-level keys: {', '.join(payload)}")

    for path, sample in walk(payload, raw=raw):
        print(f"    {path:<46} {sample}")

    records = nz.unwrap(payload, *LIST_KEYS.get(command, ()))
    if command in LIST_KEYS:
        print(f"\n  records found by unwrap(): {len(records)}")
        if not records:
            print("    ⚠️  unwrap() found no record list — this is why the agent sees "
                  "nothing.\n        Add the real container key to LIST_KEYS/normalize.py.")
    check(command, records, raw)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--raw", action="store_true",
                        help="show sample values (prints real portfolio data)")
    parser.add_argument("--command", help="probe a single command")
    parser.add_argument("--save", help="write the raw payloads to this directory")
    args = parser.parse_args()

    cfg = load_config()
    client = ScClient(cfg)

    print(f"  binary: {cfg.get('cli.binary')} · values "
          f"{'SHOWN (--raw)' if args.raw else 'redacted'}")

    probes = ([(args.command, {})] if args.command else PROBES)
    for command, flags in probes:
        probe(client, command, flags, args.raw)

        if args.save:
            try:
                payload = client.run(command, **flags)
            except ScError:
                continue
            out = Path(args.save)
            out.mkdir(parents=True, exist_ok=True)
            name = command.replace(" ", "-") + ".json"
            (out / name).write_text(
                json.dumps({"ok": True, "command": command.replace(" ", "."),
                            "data": payload}, indent=1), encoding="utf-8")
            print(f"\n  saved → {out / name}")

    print("\n" + "═" * 76)
    print("  Reconcile any ✗ above by adding the real path to the corresponding")
    print("  *_PATHS tuple in scripts/normalize.py, then re-run this.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
