"""The alert channel seam — payloads, channel selection, and the privacy boundary."""

from __future__ import annotations

import unittest
from pathlib import Path
from unittest import mock

import helpers

from chat import alerts as alerts_mod
from engine.signals import Verdict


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


class _FakeEarningsHit:
    """Duck-typed like earnings.EarningsHit — see Alert.from_earnings."""

    def __init__(self, *, name="Apple Inc", ticker="AAPL", horizon="today",
                is_estimate=False, change_pct=2.5, held=True, reported=False,
                eps_estimate=None, eps_actual=None, price=None, prev_price=None,
                price_lookback_days=1, currency="EUR", portfolio_pnl_pct=None):
        self.name = name
        self.ticker = ticker
        self.subject = f"{name} ({ticker})"
        self.horizon = horizon
        self.is_estimate = is_estimate
        self.change_pct = change_pct
        self.held = held
        self.reported = reported
        self.eps_estimate = eps_estimate
        self.eps_actual = eps_actual
        self.price = price
        self.prev_price = prev_price
        self.price_lookback_days = price_lookback_days
        self.currency = currency
        self.portfolio_pnl_pct = portfolio_pnl_pct


def cfg_with(*, macos=None, telegram=None,
             kinds=None, tg_token="t", tg_chat="99"):
    """Default config with alert channel flags patched in the raw tree.

    Credentials go through the [secrets] accessor (Config.secret), never the
    behavioural config tree — mirroring config/secrets.toml.
    """
    cfg = helpers.config()
    alerts = cfg._raw.setdefault("alerts", {})
    if kinds is not None:
        alerts["kinds"] = kinds
    # Every channel defaults OFF here so a test that calls dispatch() without
    # mocking a channel can never fire a real notification or network request —
    # each test explicitly enables the channels it exercises.
    alerts.setdefault("macos", {})["enabled"] = bool(macos)
    alerts.setdefault("telegram", {})["enabled"] = bool(telegram) if telegram is not None else False
    cfg._secrets = {"TELEGRAM_BOT_TOKEN": tg_token, "TELEGRAM_CHAT_ID": tg_chat}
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

    def test_earnings_today_says_today_not_tomorrow(self):
        a = alerts_mod.Alert.from_earnings(_FakeEarningsHit(horizon="today"), self.cfg)
        self.assertIn("today", a.title.lower())
        self.assertIn("Reports today", a.body)
        self.assertNotIn("tomorrow", a.body.lower())

    def test_earnings_tomorrow_says_tomorrow_not_today(self):
        a = alerts_mod.Alert.from_earnings(_FakeEarningsHit(horizon="tomorrow"), self.cfg)
        self.assertIn("tomorrow", a.title.lower())
        self.assertIn("Reports tomorrow", a.body)
        self.assertNotIn("reports today", a.body.lower())

    def test_pending_report_shows_hourglass(self):
        a = alerts_mod.Alert.from_earnings(_FakeEarningsHit(reported=False), self.cfg)
        self.assertIn("⏳", a.title)
        self.assertNotIn("✅", a.title)

    def test_published_report_shows_checkmark(self):
        a = alerts_mod.Alert.from_earnings(_FakeEarningsHit(reported=True), self.cfg)
        self.assertIn("✅", a.title)
        self.assertNotIn("⏳", a.title)

    def test_pending_report_uses_present_tense(self):
        """'Reports today' reads as still-upcoming — must not be paired with
        an actual EPS figure (that's only known once it's already out)."""
        a = alerts_mod.Alert.from_earnings(_FakeEarningsHit(reported=False, horizon="today"),
                                           self.cfg)
        self.assertIn("Reports today", a.body)
        self.assertNotIn("Reported today", a.body)

    def test_published_report_uses_past_tense(self):
        a = alerts_mod.Alert.from_earnings(_FakeEarningsHit(reported=True, horizon="today"),
                                           self.cfg)
        self.assertIn("Reported today", a.body)
        self.assertNotIn("Reports today", a.body)

    def test_status_marker_is_in_the_body_not_only_the_title(self):
        """`_telegram_earnings_text` never reads `title` — a marker parked
        only there would silently never reach Telegram."""
        a = alerts_mod.Alert.from_earnings(_FakeEarningsHit(reported=True), self.cfg)
        self.assertIn("✅", a.body)

    def test_eps_estimate_only_line_omits_actual(self):
        a = alerts_mod.Alert.from_earnings(
            _FakeEarningsHit(reported=False, eps_estimate=4.0, eps_actual=None), self.cfg)
        self.assertIn("EPS estimate", a.body)
        self.assertIn("4.00", a.body)
        self.assertNotIn("actual", a.body)

    def test_eps_actual_shown_once_reported(self):
        a = alerts_mod.Alert.from_earnings(
            _FakeEarningsHit(reported=True, eps_estimate=4.0, eps_actual=4.3), self.cfg)
        self.assertIn("actual", a.body)
        self.assertIn("4.30", a.body)

    def test_eps_actual_withheld_even_if_set_when_not_reported(self):
        """Belt-and-suspenders: `reported` is the single gate for showing the
        actual figure, even if a caller somehow set eps_actual without it."""
        a = alerts_mod.Alert.from_earnings(
            _FakeEarningsHit(reported=False, eps_estimate=4.0, eps_actual=4.3), self.cfg)
        self.assertNotIn("actual", a.body)

    def test_no_eps_data_omits_the_eps_line(self):
        a = alerts_mod.Alert.from_earnings(
            _FakeEarningsHit(eps_estimate=None, eps_actual=None), self.cfg)
        self.assertNotIn("EPS", a.body)

    def test_price_line_shows_both_prices_and_lookback_offset(self):
        a = alerts_mod.Alert.from_earnings(
            _FakeEarningsHit(price=123.45, prev_price=120.10, price_lookback_days=1,
                             currency="EUR"), self.cfg)
        self.assertIn("123.45", a.body)
        self.assertIn("120.10", a.body)
        self.assertIn("-1", a.body)

    def test_missing_prev_price_omits_the_price_line(self):
        a = alerts_mod.Alert.from_earnings(
            _FakeEarningsHit(price=123.45, prev_price=None), self.cfg)
        self.assertNotIn("123.45", a.body)

    def test_portfolio_pnl_line_present_when_set(self):
        a = alerts_mod.Alert.from_earnings(
            _FakeEarningsHit(portfolio_pnl_pct=10.0), self.cfg)
        self.assertIn("Portfolio", a.body)
        self.assertIn("+10.0%", a.body)

    def test_portfolio_pnl_line_absent_when_none(self):
        a = alerts_mod.Alert.from_earnings(
            _FakeEarningsHit(portfolio_pnl_pct=None), self.cfg)
        self.assertNotIn("Portfolio", a.body)


class TestEarningsTelegramPrivacy(unittest.TestCase):
    """The richer earnings card still carries only price and percentages —
    never an absolute money amount or a share count — on the Telegram relay."""

    def setUp(self):
        self.cfg = helpers.config()

    def test_full_card_carries_no_share_count_or_bought_language(self):
        hit = _FakeEarningsHit(reported=True, eps_estimate=4.0, eps_actual=4.3,
                               price=123.45, prev_price=120.10, price_lookback_days=1,
                               currency="EUR", portfolio_pnl_pct=10.0)
        text = alerts_mod.Alert.from_earnings(hit, self.cfg).telegram_text()
        lowered = text.lower()
        for leak in ["share", "bought", "quantity"]:
            self.assertNotIn(leak, lowered, f"leaked {leak!r} into {text!r}")

    def test_status_marker_reaches_telegram_for_both_states(self):
        pending = alerts_mod.Alert.from_earnings(_FakeEarningsHit(reported=False), self.cfg)
        published = alerts_mod.Alert.from_earnings(_FakeEarningsHit(reported=True), self.cfg)
        self.assertIn("⏳", pending.telegram_text())
        self.assertNotIn("✅", pending.telegram_text())
        self.assertIn("✅", published.telegram_text())
        self.assertNotIn("⏳", published.telegram_text())

    def test_numbers_are_bold_on_telegram(self):
        hit = _FakeEarningsHit(reported=True, eps_estimate=4.0, eps_actual=4.3,
                               price=123.45, prev_price=120.10, price_lookback_days=1,
                               currency="EUR", portfolio_pnl_pct=10.0)
        text = alerts_mod.Alert.from_earnings(hit, self.cfg).telegram_text()
        for number in ["123.45", "120.10", "+4.00", "+4.30", "+10.0%"]:
            self.assertIn(f"<b>{number}</b>", text, f"{number!r} not bolded in {text!r}")

    def test_move_percentage_is_bold_on_telegram(self):
        hit = _FakeEarningsHit(change_pct=2.5)
        text = alerts_mod.Alert.from_earnings(hit, self.cfg).telegram_text()
        self.assertIn("<b>+2.5%</b>", text)

    def test_plain_macos_body_has_no_html_tags(self):
        """The macOS card is plain text — HTML markup there would show up as
        literal '<b>' in the notification instead of being rendered."""
        hit = _FakeEarningsHit(reported=True, eps_estimate=4.0, eps_actual=4.3,
                               price=123.45, prev_price=120.10, portfolio_pnl_pct=10.0)
        a = alerts_mod.Alert.from_earnings(hit, self.cfg)
        self.assertNotIn("<b>", a.body)
        self.assertNotIn("<", a.body)

    def test_price_and_pnl_percentage_are_present_not_redacted(self):
        """Unlike SELL/BUY money amounts, price and PnL% are explicitly
        allowed on the earnings card — same policy already applied to
        SELL/BUY telegram cards elsewhere in this file."""
        hit = _FakeEarningsHit(price=123.45, prev_price=120.10, portfolio_pnl_pct=10.0)
        text = alerts_mod.Alert.from_earnings(hit, self.cfg).telegram_text()
        self.assertIn("123.45", text)
        self.assertIn("+10.0%", text)


class TestPrivacy(unittest.TestCase):
    """The remote string carries the name + percent, but never money or shares."""

    def setUp(self):
        self.cfg = helpers.config()

    def _assert_clean(self, text: str):
        lowered = text.lower()
        for leak in ["eur", "2,488", "760", "share", "bought"]:
            self.assertNotIn(leak, lowered, f"leaked {leak!r} into {text!r}")

    def test_sell_carries_name_and_percent(self):
        text = alerts_mod.Alert.from_verdict(sell_verdict(), self.cfg).telegram_text()
        self.assertIn("Apple", text)       # short company name
        self.assertIn("%", text)
        self._assert_clean(text)

    def test_buy_is_clean(self):
        text = alerts_mod.Alert.from_verdict(buy_verdict(), self.cfg).telegram_text()
        self.assertIn("NVIDIA", text)
        self._assert_clean(text)

    def test_name_is_present_alongside_ticker(self):
        """The company name always appears; the ticker is public market data and
        rides along as a subtitle (never a substitute for the name)."""
        text = alerts_mod.Alert.from_verdict(sell_verdict(ticker="AAPL"),
                                             self.cfg).telegram_text()
        self.assertIn("Apple", text)
        self.assertIn("AAPL", text)


class TestChannelSelection(unittest.TestCase):
    def _dispatch(self, macos, telegram, *, offline=False):
        cfg = cfg_with(macos=macos, telegram=telegram)
        alert = alerts_mod.Alert.from_verdict(sell_verdict(), cfg)
        with mock.patch.object(alerts_mod.MacChannel, "deliver") as mac, \
             mock.patch.object(alerts_mod.TelegramChannel, "deliver") as tg:
            alerts_mod.dispatch([alert], cfg, offline=offline)
            return mac.called, tg.called

    def test_macos_only(self):
        self.assertEqual(self._dispatch(True, False), (True, False))

    def test_telegram_only(self):
        self.assertEqual(self._dispatch(False, True), (False, True))

    def test_both(self):
        self.assertEqual(self._dispatch(True, True), (True, True))

    def test_neither(self):
        self.assertEqual(self._dispatch(False, False), (False, False))

    def test_offline_skips_telegram_keeps_macos(self):
        self.assertEqual(self._dispatch(True, True, offline=True), (True, False))

    def test_kind_filter_mutes_event_class(self):
        cfg = cfg_with(macos=True, kinds=["buy"])
        cfg._raw["alerts"]["macos"].pop("kinds", None)  # inherit the global filter
        alert = alerts_mod.Alert.from_verdict(sell_verdict(), cfg)  # kind sell, not listed
        with mock.patch.object(alerts_mod.MacChannel, "deliver") as mac:
            alerts_mod.dispatch([alert], cfg)
            self.assertFalse(mac.called)

    def test_telegram_takes_sell_only_macos_takes_both(self):
        """A BUY-dip reaches macOS but not Telegram when Telegram is scoped to SELL."""
        cfg = cfg_with(macos=True, telegram=True)
        cfg._raw["alerts"]["telegram"]["kinds"] = ["sell"]
        buy = alerts_mod.Alert.from_verdict(buy_verdict(), cfg)
        sell = alerts_mod.Alert.from_verdict(sell_verdict(), cfg)
        with mock.patch.object(alerts_mod.MacChannel, "deliver") as mac, \
             mock.patch.object(alerts_mod.TelegramChannel, "deliver") as tg:
            alerts_mod.dispatch([buy, sell], cfg)
            self.assertEqual(mac.call_count, 2)                 # macOS: both
            self.assertEqual(tg.call_count, 1)                  # Telegram: the SELL only
            sent = tg.call_args[0][0]
            self.assertEqual(sent.kind, "sell")

    def test_identical_rendered_alerts_are_sent_once(self):
        """Two verdicts that redact to the same Telegram line push only one message."""
        cfg = cfg_with(telegram=True)
        a = alerts_mod.Alert.from_verdict(sell_verdict("AAPL", 11.0), cfg)
        b = alerts_mod.Alert.from_verdict(sell_verdict("AAPL", 11.0), cfg)
        self.assertEqual(a.telegram_text(), b.telegram_text())
        with mock.patch.object(alerts_mod.TelegramChannel, "deliver") as tg:
            alerts_mod.dispatch([a, b], cfg)
            self.assertEqual(tg.call_count, 1)


class TestTelegramPayload(unittest.TestCase):
    def setUp(self):
        self.cfg = helpers.config()

    def _clean(self, text):
        low = text.lower()
        for leak in ["eur", "2,488", "426", "share", "bought"]:
            self.assertNotIn(leak, low, f"leaked {leak!r} into {text!r}")

    def test_redacted_name_and_percent_only(self):
        t = alerts_mod.Alert.from_verdict(sell_verdict(), self.cfg).telegram_text()
        self.assertIn("Apple", t)
        self.assertIn("%", t)
        self.assertIn("<b>", t)          # HTML formatting present
        self._clean(t)

    def test_direction_dot(self):
        up = alerts_mod.Alert.from_verdict(sell_verdict(pnl=11.0), self.cfg).telegram_text()
        down = alerts_mod.Alert.from_verdict(buy_verdict(pnl=-16.0), self.cfg).telegram_text()
        self.assertIn("🟢", up)
        self.assertIn("🔴", down)

    def test_card_structure_first_alert(self):
        """No prior reading: line 1 is the title, line 2 the current reading, and
        the last line carries the 🎯 threshold — no move row, no 'was'/'target'."""
        t = alerts_mod.Alert.from_verdict(sell_verdict(ticker="AAPL"), self.cfg).telegram_text()
        lines = t.split("\n")
        self.assertEqual(len(lines), 3)
        self.assertIn("SELL", lines[0])
        self.assertIn("Apple", lines[0])
        self.assertIn("$AAPL", lines[0])   # ticker inline on action line
        self.assertIn("%", lines[1])        # current reading on line 2
        self.assertIn("🎯", lines[-1])       # threshold as icon, not the word
        self.assertNotIn("←", t)            # no trajectory without a prior point
        for word in ("was", "target", "dip line", "pts"):
            self.assertNotIn(word, t)

    def test_card_carries_all_four_values(self):
        """With a prior reading the card shows current ← previous (line 2) and the
        move delta + 🎯 threshold (line 3): current, change, previous, target."""
        v = sell_verdict(ticker="AAPL", pnl=18.5)
        v.prev_pct = 11.0
        lines = alerts_mod.Alert.from_verdict(v, self.cfg).telegram_text().split("\n")
        self.assertEqual(len(lines), 3)
        self.assertLess(lines[1].index("+18.5%"), lines[1].index("+11.0%"))  # current first
        self.assertIn("←", lines[1])
        self.assertIn("+11.0%", lines[1])   # previous
        self.assertIn("↑7.5", lines[2])     # change since last alert
        self.assertIn("🎯", lines[2])        # target


def _fake_tg_urlopen(body='{"ok":true,"result":{}}'):
    resp = mock.MagicMock()
    resp.read.return_value = body.encode("utf-8")
    ctx = mock.MagicMock()
    ctx.__enter__.return_value = resp
    return mock.MagicMock(return_value=ctx)


class TestTelegramChannel(unittest.TestCase):
    def test_posts_to_send_message_with_html(self):
        cfg = cfg_with(telegram=True, tg_token="TOK", tg_chat="555")
        alert = alerts_mod.Alert.from_verdict(sell_verdict(), cfg)
        with mock.patch("chat.telegram_api.urllib.request.urlopen", _fake_tg_urlopen()) as urlopen:
            alerts_mod.TelegramChannel().deliver(alert, cfg)
            req = urlopen.call_args[0][0]
            self.assertIn("/botTOK/sendMessage", req.full_url)
            sent = req.data.decode("utf-8")
            self.assertIn("chat_id=555", sent)
            self.assertIn("parse_mode=HTML", sent)

    def test_ok_true_is_silent(self):
        cfg = cfg_with(telegram=True)
        alert = alerts_mod.Alert.from_verdict(sell_verdict(), cfg)
        with mock.patch("chat.telegram_api.urllib.request.urlopen", _fake_tg_urlopen()), \
             mock.patch("builtins.print") as printed:
            alerts_mod.TelegramChannel().deliver(alert, cfg)
            self.assertFalse(printed.called)

    def test_error_body_is_reported(self):
        cfg = cfg_with(telegram=True)
        alert = alerts_mod.Alert.from_verdict(sell_verdict(), cfg)
        body = '{"ok":false,"error_code":403,"description":"bot was blocked by the user"}'
        with mock.patch("chat.telegram_api.urllib.request.urlopen", _fake_tg_urlopen(body)), \
             mock.patch("builtins.print") as printed:
            alerts_mod.TelegramChannel().deliver(alert, cfg)
            logged = " ".join(str(c.args[0]) for c in printed.call_args_list)
            self.assertIn("not delivered", logged)
            self.assertIn("blocked", logged)

    def test_skips_when_creds_missing(self):
        cfg = cfg_with(telegram=True, tg_token="")
        alert = alerts_mod.Alert.from_verdict(sell_verdict(), cfg)
        with mock.patch("chat.telegram_api.urllib.request.urlopen") as urlopen:
            alerts_mod.TelegramChannel().deliver(alert, cfg)
            self.assertFalse(urlopen.called)


class TestPerChannelKinds(unittest.TestCase):
    def test_each_channel_reads_its_own_kinds(self):
        cfg = cfg_with(macos=True, telegram=True)
        cfg._raw["alerts"]["macos"]["kinds"] = ["sell", "buy"]
        cfg._raw["alerts"]["telegram"]["kinds"] = ["buy"]
        self.assertEqual(alerts_mod.MacChannel().kinds(cfg), {"sell", "buy"})
        self.assertEqual(alerts_mod.TelegramChannel().kinds(cfg), {"buy"})

    def test_absent_channel_kinds_inherits_global(self):
        cfg = cfg_with(macos=True)
        cfg._raw["alerts"]["kinds"] = ["sell", "buy"]
        cfg._raw["alerts"]["macos"].pop("kinds", None)
        self.assertEqual(alerts_mod.MacChannel().kinds(cfg), {"sell", "buy"})


class TestResilience(unittest.TestCase):
    def test_one_channel_raising_does_not_stop_the_other(self):
        cfg = cfg_with(macos=True, telegram=True)
        alert = alerts_mod.Alert.from_verdict(sell_verdict(), cfg)
        with mock.patch.object(alerts_mod.MacChannel, "deliver",
                               side_effect=RuntimeError("boom")), \
             mock.patch.object(alerts_mod.TelegramChannel, "deliver") as tg:
            alerts_mod.dispatch([alert], cfg)  # must not raise
            self.assertTrue(tg.called)


class TestMacChannel(unittest.TestCase):
    def setUp(self):
        self.cfg = helpers.config()

    def test_falls_back_to_osascript_when_terminal_notifier_absent(self):
        alert = alerts_mod.Alert.from_verdict(sell_verdict(), self.cfg)
        with mock.patch("chat.alerts.shutil.which", return_value=None), \
             mock.patch("chat.alerts.subprocess.run") as run:
            alerts_mod.MacChannel().deliver(alert, self.cfg)
            args = run.call_args[0][0]
            self.assertEqual(args[0], "osascript")

    def test_uses_terminal_notifier_with_open_link(self):
        link = Path(self.cfg.project_root) / "output" / "alerts" / "2026-07-31.md"
        alert = alerts_mod.Alert.from_verdict(sell_verdict(), self.cfg, link=link)
        with mock.patch("chat.alerts.shutil.which", return_value="/usr/local/bin/terminal-notifier"), \
             mock.patch("chat.alerts.subprocess.run") as run:
            alerts_mod.MacChannel().deliver(alert, self.cfg)
            args = run.call_args[0][0]
            self.assertIn("-open", args)
            self.assertIn("-group", args)

    def test_terminal_notifier_passes_configured_sound(self):
        alert = alerts_mod.Alert.from_verdict(sell_verdict(), self.cfg)
        with mock.patch("chat.alerts.shutil.which", return_value="/usr/local/bin/terminal-notifier"), \
             mock.patch("chat.alerts.subprocess.run") as run:
            alerts_mod.MacChannel().deliver(alert, self.cfg)
            args = run.call_args[0][0]
            self.assertIn("-sound", args)
            self.assertEqual(args[args.index("-sound") + 1],
                             str(self.cfg.get("alerts.macos.sound")))

    def test_empty_sound_stays_silent(self):
        self.cfg._raw.setdefault("alerts", {}).setdefault("macos", {})["sound"] = ""
        alert = alerts_mod.Alert.from_verdict(sell_verdict(), self.cfg)
        with mock.patch("chat.alerts.shutil.which", return_value="/usr/local/bin/terminal-notifier"), \
             mock.patch("chat.alerts.subprocess.run") as run:
            alerts_mod.MacChannel().deliver(alert, self.cfg)
            self.assertNotIn("-sound", run.call_args[0][0])

    def test_osascript_fallback_includes_sound(self):
        alert = alerts_mod.Alert.from_verdict(sell_verdict(), self.cfg)
        with mock.patch("chat.alerts.shutil.which", return_value=None), \
             mock.patch("chat.alerts.subprocess.run") as run:
            alerts_mod.MacChannel().deliver(alert, self.cfg)
            script = run.call_args[0][0][-1]
            self.assertIn("sound name", script)


if __name__ == "__main__":
    unittest.main()
