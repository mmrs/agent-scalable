"""The alert channel seam — payloads, channel selection, and the privacy boundary."""

from __future__ import annotations

import unittest
from pathlib import Path
from unittest import mock

import helpers

import alerts as alerts_mod
from signals import Verdict


def sell_verdict(ticker="AAPL", pnl=11.0):
    return Verdict(
        isin="US0378331005", name="Apple Inc", ticker=ticker, action="SELL",
        quantity=12, price=292.40, avg_cost=259.0, value=3508.8,
        pnl_abs=2488.0, pnl_pct=pnl, sell_pct=10.0, buy_pct=-15.0,
        sell_at=284.9, buy_at=220.15, distance_pct=-(pnl - 10.0),
        toward="past the sell line",
        headline="12 shares, up €2,488 (+11%) since you bought.",
    )


def buy_verdict(ticker="NVDA", pnl=-16.0):
    return Verdict(
        isin="US67066G1040", name="NVIDIA Corp", ticker=ticker, action="BUY",
        quantity=40, price=99.0, avg_cost=118.0, value=3960.0,
        pnl_abs=-760.0, pnl_pct=pnl, sell_pct=10.0, buy_pct=-15.0,
        sell_at=129.8, buy_at=100.3, distance_pct=-(abs(pnl) - 15.0),
        toward="past the buy line",
        headline="40 shares, down €760 (-16%) — could average down.",
    )


def cfg_with(*, macos=None, whatsapp=None, phone="+49123", apikey="k",
             kinds=None, wa_enabled=None):
    """Default config with alert channel flags patched in the raw tree.

    Credentials go through the [secrets] accessor (Config.secret), never the
    behavioural config tree — mirroring config/secrets.toml.
    """
    cfg = helpers.config()
    alerts = cfg._raw.setdefault("alerts", {})
    if kinds is not None:
        alerts["kinds"] = kinds
    if macos is not None:
        alerts.setdefault("macos", {})["enabled"] = macos
    wa = alerts.setdefault("whatsapp", {})
    if whatsapp is not None:
        wa["enabled"] = whatsapp
    if wa_enabled is not None:
        wa["enabled"] = wa_enabled
    cfg._secrets = {"CALLMEBOT_WHATSAPP_NO": phone, "CALLMEBOT_API_KEY": apikey}
    return cfg


class TestPayload(unittest.TestCase):
    def setUp(self):
        self.cfg = helpers.config()

    def test_sell_title_names_the_action(self):
        a = alerts_mod.Alert.from_verdict(sell_verdict(), self.cfg)
        self.assertEqual(a.kind, "sell")
        self.assertIn("SELL", a.title)
        self.assertIn("AAPL", a.title)

    def test_buy_title_names_the_action(self):
        a = alerts_mod.Alert.from_verdict(buy_verdict(), self.cfg)
        self.assertEqual(a.kind, "buy")
        self.assertIn("BUY", a.title)
        self.assertIn("NVDA", a.title)


class TestPrivacy(unittest.TestCase):
    """The WhatsApp string carries the name + percent, but never money or shares."""

    def setUp(self):
        self.cfg = helpers.config()

    def _assert_clean(self, text: str):
        lowered = text.lower()
        for leak in ["€", "eur", "2,488", "760", "share", "bought"]:
            self.assertNotIn(leak, lowered, f"leaked {leak!r} into {text!r}")

    def test_sell_whatsapp_carries_name_and_percent(self):
        text = alerts_mod.Alert.from_verdict(sell_verdict(), self.cfg).whatsapp_text()
        self.assertIn("Apple", text)       # short company name
        self.assertIn("%", text)
        self._assert_clean(text)

    def test_buy_whatsapp_is_clean(self):
        text = alerts_mod.Alert.from_verdict(buy_verdict(), self.cfg).whatsapp_text()
        self.assertIn("NVIDIA", text)
        self._assert_clean(text)

    def test_name_is_used_not_the_ticker(self):
        text = alerts_mod.Alert.from_verdict(sell_verdict(ticker="AAPL"),
                                             self.cfg).whatsapp_text()
        self.assertIn("Apple", text)
        self.assertNotIn("AAPL", text)


class TestChannelSelection(unittest.TestCase):
    def _dispatch(self, macos, whatsapp, *, offline=False):
        cfg = cfg_with(macos=macos, whatsapp=whatsapp)
        alert = alerts_mod.Alert.from_verdict(sell_verdict(), cfg)
        with mock.patch.object(alerts_mod.MacChannel, "deliver") as mac, \
             mock.patch.object(alerts_mod.WhatsAppChannel, "deliver") as wa:
            alerts_mod.dispatch([alert], cfg, offline=offline)
            return mac.called, wa.called

    def test_macos_only(self):
        self.assertEqual(self._dispatch(True, False), (True, False))

    def test_whatsapp_only(self):
        self.assertEqual(self._dispatch(False, True), (False, True))

    def test_both(self):
        self.assertEqual(self._dispatch(True, True), (True, True))

    def test_neither(self):
        self.assertEqual(self._dispatch(False, False), (False, False))

    def test_offline_skips_whatsapp_keeps_macos(self):
        self.assertEqual(self._dispatch(True, True, offline=True), (True, False))

    def test_kind_filter_mutes_event_class(self):
        cfg = cfg_with(macos=True, kinds=["buy"])
        alert = alerts_mod.Alert.from_verdict(sell_verdict(), cfg)  # kind sell, not listed
        with mock.patch.object(alerts_mod.MacChannel, "deliver") as mac:
            alerts_mod.dispatch([alert], cfg)
            self.assertFalse(mac.called)

    def test_identical_rendered_alerts_are_sent_once(self):
        """Two verdicts that redact to the same WhatsApp line push only one message."""
        cfg = cfg_with(whatsapp=True)
        a = alerts_mod.Alert.from_verdict(sell_verdict("AAPL", 11.0), cfg)
        b = alerts_mod.Alert.from_verdict(sell_verdict("AAPL", 11.0), cfg)
        self.assertEqual(a.whatsapp_text(), b.whatsapp_text())
        with mock.patch.object(alerts_mod.WhatsAppChannel, "deliver") as wa:
            alerts_mod.dispatch([a, b], cfg)
            self.assertEqual(wa.call_count, 1)


class TestResilience(unittest.TestCase):
    def test_one_channel_raising_does_not_stop_the_other(self):
        cfg = cfg_with(macos=True, whatsapp=True)
        alert = alerts_mod.Alert.from_verdict(sell_verdict(), cfg)
        with mock.patch.object(alerts_mod.MacChannel, "deliver",
                               side_effect=RuntimeError("boom")), \
             mock.patch.object(alerts_mod.WhatsAppChannel, "deliver") as wa:
            alerts_mod.dispatch([alert], cfg)  # must not raise
            self.assertTrue(wa.called)


class TestMacChannel(unittest.TestCase):
    def setUp(self):
        self.cfg = helpers.config()

    def test_falls_back_to_osascript_when_terminal_notifier_absent(self):
        alert = alerts_mod.Alert.from_verdict(sell_verdict(), self.cfg)
        with mock.patch("alerts.shutil.which", return_value=None), \
             mock.patch("alerts.subprocess.run") as run:
            alerts_mod.MacChannel().deliver(alert, self.cfg)
            args = run.call_args[0][0]
            self.assertEqual(args[0], "osascript")

    def test_uses_terminal_notifier_with_open_link(self):
        link = Path(self.cfg.project_root) / "output" / "alerts" / "2026-07-31.md"
        alert = alerts_mod.Alert.from_verdict(sell_verdict(), self.cfg, link=link)
        with mock.patch("alerts.shutil.which", return_value="/usr/local/bin/terminal-notifier"), \
             mock.patch("alerts.subprocess.run") as run:
            alerts_mod.MacChannel().deliver(alert, self.cfg)
            args = run.call_args[0][0]
            self.assertIn("-open", args)
            self.assertIn("-group", args)


class TestWhatsAppChannel(unittest.TestCase):
    def test_builds_url_encoded_get(self):
        cfg = cfg_with(whatsapp=True)
        alert = alerts_mod.Alert.from_verdict(sell_verdict(), cfg)
        with mock.patch("alerts.urllib.request.urlopen") as urlopen:
            alerts_mod.WhatsAppChannel().deliver(alert, cfg)
            url = urlopen.call_args[0][0]
            self.assertTrue(url.startswith("https://api.callmebot.com/whatsapp.php?"))
            self.assertIn("phone=%2B49123", url)
            self.assertIn("apikey=k", url)
            self.assertIn("Apple", url)

    def test_skips_when_creds_missing(self):
        cfg = cfg_with(whatsapp=True, apikey="")
        alert = alerts_mod.Alert.from_verdict(sell_verdict(), cfg)
        with mock.patch("alerts.urllib.request.urlopen") as urlopen:
            alerts_mod.WhatsAppChannel().deliver(alert, cfg)
            self.assertFalse(urlopen.called)


if __name__ == "__main__":
    unittest.main()
