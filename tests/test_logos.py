"""Logo cache: real logos are fetched once and reused; anything unresolved falls
back to a locally-drawn tile. All hermetic — no test here touches the network."""

from __future__ import annotations

import unittest

import helpers
from helpers import AAPL, config

from market import logos


class TestFallback(unittest.TestCase):
    def setUp(self):
        self.cfg = config()
        # These tests share one cache dir and reuse the AAPL slug, so a real
        # logo left by one test must not leak into the fallback assertions of
        # another. Start each from a clean slate.
        directory = logos.cache_dir(self.cfg)
        if directory.exists():
            for f in directory.glob(f"{logos._slug(AAPL)}.*"):
                f.unlink()

    def test_monogram_when_fetch_is_not_allowed(self):
        # allow_fetch=False guarantees no network — the offline path.
        path = logos.resolve(self.cfg, AAPL, "Apple Inc", "AAPL", allow_fetch=False)
        self.assertTrue(path.exists())
        self.assertTrue(path.name.endswith(".mono.svg"))
        self.assertIn(b"<svg", path.read_bytes())

    def test_cached_real_logo_is_preferred_and_not_refetched(self):
        directory = logos.cache_dir(self.cfg)
        directory.mkdir(parents=True, exist_ok=True)
        real = directory / f"{logos._slug(AAPL)}.svg"
        real.write_bytes(b"<svg>real</svg>")
        # allow_fetch=True, but the cached file must short-circuit any network call.
        path = logos.resolve(self.cfg, AAPL, "Apple Inc", "AAPL", allow_fetch=True)
        self.assertEqual(path, real)
        self.assertEqual(path.read_bytes(), b"<svg>real</svg>")

    def test_initials_drop_corporate_noise(self):
        self.assertEqual(logos._initials("Vanguard FTSE All-World"), "VF")
        self.assertEqual(logos._initials("Apple Inc"), "A")
        self.assertEqual(logos._initials("Micron Technology"), "M")

    def test_monogram_is_deterministic(self):
        a = logos._monogram_svg("Some Company")
        b = logos._monogram_svg("Some Company")
        self.assertEqual(a, b)

    def test_data_uri_is_self_contained(self):
        path = logos.resolve(self.cfg, AAPL, "Apple Inc", "AAPL", allow_fetch=False)
        uri = logos.data_uri(path)
        self.assertTrue(uri.startswith("data:image/svg+xml;base64,"))


if __name__ == "__main__":
    unittest.main()
