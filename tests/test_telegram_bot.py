"""The inbound Telegram bot — sender lock, offset, redaction, backend selection."""

from __future__ import annotations

import json
import unittest
from unittest import mock

import helpers

from chat import chat_backends
from broker import mode
from chat import telegram_api
from chat import telegram_bot
from chat import telegram_format


def bot_cfg(*, redact=True, backend="claude", token="TOK", chat="555"):
    """Real agent.toml with the [chat] block + secrets patched in, mirroring the
    alert tests' cfg_with — credentials go through Config.secret, never the tree."""
    cfg = helpers.config()
    chat_tbl = cfg._raw.setdefault("chat", {})
    chat_tbl["redact"] = redact
    chat_tbl["backend"] = backend
    cfg._secrets = {"TELEGRAM_BOT_TOKEN": token, "TELEGRAM_CHAT_ID": chat}
    return cfg


def fake_status(session=mode.SessionMode.READ_ONLY, *, offline=False, warning=None):
    """A mode.Status without touching `sc` — the header must be testable offline."""
    return mode.Status(session=session, agent=mode.AgentMode.MONITOR, subject=None,
                       detail="test", offline=offline, ok=warning is None,
                       warning=warning)


def make_bot(cfg, *, backend=None, status=None, **kw):
    """Bot with the session check stubbed out; pass `status` to vary the badge."""
    return telegram_bot.Bot(cfg, backend=backend,
                            status=status or (lambda: fake_status()), **kw)


class FakeBackend:
    def __init__(self, reply="all good", error=None):
        self.reply = reply
        self.error = error
        self.asked = []

    def answer(self, question):
        self.asked.append(question)
        if self.error:
            raise self.error
        return self.reply


INBOUND_ID = 9001          # the id of the *user's* message; the bot must never touch it


def message(chat_id="555", text="how am I doing?", update_id=1, message_id=INBOUND_ID):
    return {"update_id": update_id,
            "message": {"chat": {"id": chat_id}, "text": text, "message_id": message_id}}


# ── telegram_api transport ───────────────────────────────────────────────────

class TestChunk(unittest.TestCase):
    def test_short_text_is_one_piece(self):
        self.assertEqual(telegram_api.chunk("hello"), ["hello"])

    def test_long_text_splits_under_limit(self):
        text = "\n".join(f"line {i}" for i in range(4000))
        parts = telegram_api.chunk(text)
        self.assertGreater(len(parts), 1)
        self.assertTrue(all(len(p) <= telegram_api.MAX_LEN for p in parts))
        # nothing is lost or duplicated across the split
        self.assertEqual("\n".join(parts).replace("\n", ""), text.replace("\n", ""))


class TestSendMessage(unittest.TestCase):
    def test_html_includes_parse_mode(self):
        with mock.patch("chat.telegram_api._post", return_value='{"ok":true}') as post:
            telegram_api.send_message("T", "9", "hi", timeout=1)
            params = post.call_args.args[2]
            self.assertEqual(params["parse_mode"], "HTML")

    def test_plain_text_omits_parse_mode(self):
        with mock.patch("chat.telegram_api._post", return_value='{"ok":true}') as post:
            telegram_api.send_message("T", "9", "hi", timeout=1, parse_mode="")
            params = post.call_args.args[2]
            self.assertNotIn("parse_mode", params)

    def test_not_ok_raises(self):
        body = '{"ok":false,"description":"bot was blocked by the user"}'
        with mock.patch("chat.telegram_api._post", return_value=body):
            with self.assertRaises(telegram_api.TelegramError) as ctx:
                telegram_api.send_message("T", "9", "hi", timeout=1)
            self.assertIn("blocked", str(ctx.exception))


class TestDeleteMessage(unittest.TestCase):
    def test_send_returns_the_message_ids(self):
        body = '{"ok":true,"result":{"message_id":4242}}'
        with mock.patch("chat.telegram_api._post", return_value=body):
            self.assertEqual(telegram_api.send_message("T", "9", "hi", timeout=1), [4242])

    def test_missing_message_id_is_not_fatal(self):
        with mock.patch("chat.telegram_api._post", return_value='{"ok":true}'):
            self.assertEqual(telegram_api.send_message("T", "9", "hi", timeout=1), [])

    def test_delete_posts_chat_and_message_id(self):
        with mock.patch("chat.telegram_api._post", return_value='{"ok":true}') as post:
            telegram_api.delete_message("T", "9", 4242, timeout=1)
        self.assertEqual(post.call_args.args[1], "deleteMessage")
        self.assertEqual(post.call_args.args[2]["message_id"], 4242)

    def test_refused_delete_raises(self):
        body = '{"ok":false,"description":"message to delete not found"}'
        with mock.patch("chat.telegram_api._post", return_value=body):
            with self.assertRaises(telegram_api.TelegramError):
                telegram_api.delete_message("T", "9", 1, timeout=1)


class TestHtmlChunking(unittest.TestCase):
    """A reply past 4096 chars is split by us, not by Telegram — and each part
    has to be valid HTML on its own or Telegram rejects it outright."""

    def test_a_span_crossing_the_boundary_is_closed_and_reopened(self):
        text = "x" * 4090 + "\n<b>" + "y" * 40 + "</b>"
        parts = telegram_api.chunk_html(text)
        self.assertGreater(len(parts), 1)
        self.assertTrue(all(len(p) <= telegram_api.MAX_LEN for p in parts))
        for part in parts:                       # every part balances on its own
            self.assertEqual(part.count("<b>"), part.count("</b>"))

    def test_link_reopens_with_its_href(self):
        """A bare <a> is not a link Telegram accepts — attributes must survive."""
        long_label = "z" * 4100
        text = f'<a href="https://x.com/a">{long_label}</a>'
        parts = telegram_api.chunk_html(text)
        self.assertGreater(len(parts), 1)
        self.assertTrue(parts[1].startswith('<a href="https://x.com/a">'))

    def test_never_cuts_inside_a_tag(self):
        text = "w" * 4094 + "<b>bold</b>" + "v" * 200
        for part in telegram_api.chunk_html(text):
            self.assertNotRegex(part, r"<[a-zA-Z/][^>]*$")   # no half-written tag

    def test_short_html_is_untouched(self):
        self.assertEqual(telegram_api.chunk_html("<b>hi</b>"), ["<b>hi</b>"])


class TestPartialSend(unittest.TestCase):
    def test_failure_after_a_delivered_part_reports_both_halves(self):
        bodies = ['{"ok":true,"result":{"message_id":5}}',
                  '{"ok":false,"description":"can\'t parse entities"}']
        with mock.patch("chat.telegram_api._post", side_effect=bodies):
            with self.assertRaises(telegram_api.PartialSend) as ctx:
                telegram_api.send_message("T", "9", "a\n" + "b" * 5000,
                                          timeout=1, parse_mode="")
        self.assertEqual(ctx.exception.sent_ids, [5])       # what landed
        self.assertTrue(ctx.exception.unsent)               # what did not
        self.assertIsInstance(ctx.exception, telegram_api.TelegramError)  # old callers


class TestGetUpdates(unittest.TestCase):
    def test_returns_result_list(self):
        body = json.dumps({"ok": True, "result": [message(update_id=7)]})
        with mock.patch("chat.telegram_api._post", return_value=body) as post:
            updates = telegram_api.get_updates("T", 5, timeout=1)
            self.assertEqual(updates[0]["update_id"], 7)
            self.assertEqual(post.call_args.args[2]["offset"], 5)  # offset forwarded

    def test_not_ok_raises(self):
        with mock.patch("chat.telegram_api._post", return_value='{"ok":false,"description":"x"}'):
            with self.assertRaises(telegram_api.TelegramError):
                telegram_api.get_updates("T", 0, timeout=1)


# ── the sender allow-list (the primary lock) ─────────────────────────────────

class TestSenderAllowList(unittest.TestCase):
    def test_authorised_chat_is_answered(self):
        cfg = bot_cfg(chat="555")
        bot = make_bot(cfg, backend=FakeBackend("hi there"))
        with mock.patch("chat.telegram_bot.telegram_api.send_message") as send:
            answered = bot.handle(message(chat_id="555"))
        self.assertTrue(answered)
        self.assertEqual(send.call_args.args[1], "555")
        self.assertIn("hi there", send.call_args.args[2])

    def test_foreign_chat_is_ignored(self):
        cfg = bot_cfg(chat="555")
        backend = FakeBackend()
        bot = make_bot(cfg, backend=backend)
        with mock.patch("chat.telegram_bot.telegram_api.send_message") as send:
            answered = bot.handle(message(chat_id="999"))
        self.assertFalse(answered)
        self.assertFalse(send.called)          # never even reaches Telegram
        self.assertEqual(backend.asked, [])    # never even reaches the model

    def test_empty_text_is_ignored(self):
        cfg = bot_cfg()
        bot = make_bot(cfg, backend=FakeBackend())
        with mock.patch("chat.telegram_bot.telegram_api.send_message") as send:
            self.assertFalse(bot.handle(message(text="   ")))
            self.assertFalse(send.called)


# ── answering ────────────────────────────────────────────────────────────────

class TestAnswering(unittest.TestCase):
    def test_reply_is_sent_as_html(self):
        cfg = bot_cfg()
        bot = make_bot(cfg, backend=FakeBackend("plain answer"))
        with mock.patch("chat.telegram_bot.telegram_api.send_message") as send:
            bot.handle(message())
        self.assertEqual(send.call_args.kwargs["parse_mode"], "HTML")

    def test_model_markup_is_escaped_not_passed_through(self):
        cfg = bot_cfg()
        bot = make_bot(cfg, backend=FakeBackend("<script>x</script> & co"))
        with mock.patch("chat.telegram_bot.telegram_api.send_message") as send:
            bot.handle(message())
        sent = send.call_args.args[2]
        self.assertIn("&lt;script&gt;", sent)
        self.assertNotIn("<script>", sent)

    def test_markdown_becomes_telegram_html(self):
        cfg = bot_cfg()
        raw = "**Up 12.8%** — past your `sell` line.\n- watch _closely_"
        bot = make_bot(cfg, backend=FakeBackend(raw))
        with mock.patch("chat.telegram_bot.telegram_api.send_message") as send:
            bot.handle(message())
        sent = send.call_args.args[2]
        self.assertNotIn("**", sent)
        self.assertIn("<b>Up 12.8%</b>", sent)
        self.assertIn("<code>sell</code>", sent)
        self.assertIn("• watch <i>closely</i>", sent)

    def test_refused_html_is_retried_as_plain_text(self):
        cfg = bot_cfg()
        bot = make_bot(cfg, backend=FakeBackend("**bold** answer"))
        calls = []

        def send(token, chat, text, *, timeout, parse_mode="HTML", **kw):
            calls.append((text, parse_mode))
            if parse_mode == "HTML":
                raise telegram_api.TelegramError("can't parse entities")

        with mock.patch("chat.telegram_bot.telegram_api.send_message", side_effect=send):
            answered = bot.handle(message())
        self.assertTrue(answered)                       # the answer still arrives
        self.assertEqual([mode_ for _, mode_ in calls], ["HTML", ""])
        self.assertNotIn("<b>", calls[1][0])
        self.assertIn("bold answer", calls[1][0])

    def test_retry_resends_only_the_undelivered_part(self):
        """Parts Telegram already accepted must not arrive twice."""
        cfg = bot_cfg()
        bot = make_bot(cfg, backend=FakeBackend("answer"))
        sent = []

        def send(token, chat, text, *, timeout, parse_mode="HTML", **kw):
            sent.append((text, parse_mode))
            if parse_mode == "HTML":
                raise telegram_api.PartialSend("can't parse entities",
                                               sent_ids=[11], unsent="tail only")
            return [12]

        with mock.patch("chat.telegram_bot.telegram_api.send_message", side_effect=send):
            self.assertTrue(bot.handle(message()))
        self.assertEqual(len(sent), 2)
        self.assertEqual(sent[1][0], "tail only")     # the rest, not the whole answer
        self.assertNotIn("answer", sent[1][0])

    def test_a_failing_update_does_not_stall_the_offset(self):
        """One bad message must not make Telegram redeliver it forever."""
        cfg = bot_cfg()
        bot = make_bot(cfg, backend=FakeBackend("hi"))
        with mock.patch.object(telegram_bot.Bot, "handle", side_effect=RuntimeError("boom")), \
             mock.patch("chat.telegram_bot.telegram_api.get_updates",
                        return_value=[message(update_id=42)]):
            self.assertEqual(bot.poll_once(0), 43)     # advanced past the poison message

    def test_plain_format_sends_without_parse_mode(self):
        cfg = bot_cfg()
        cfg._raw["chat"]["format"] = "plain"
        bot = make_bot(cfg, backend=FakeBackend("**bold** answer"))
        with mock.patch("chat.telegram_bot.telegram_api.send_message") as send:
            bot.handle(message())
        self.assertEqual(send.call_args.kwargs["parse_mode"], "")

    def test_backend_error_becomes_a_reply_not_a_crash(self):
        cfg = bot_cfg()
        backend = FakeBackend(error=chat_backends.BackendError("model offline"))
        bot = make_bot(cfg, backend=backend)
        with mock.patch("chat.telegram_bot.telegram_api.send_message") as send:
            answered = bot.handle(message())
        self.assertTrue(answered)
        self.assertIn("model offline", send.call_args.args[2])


# ── offset / polling ─────────────────────────────────────────────────────────

class TestOffset(unittest.TestCase):
    def test_round_trips_through_disk(self):
        cfg = bot_cfg()
        telegram_bot.write_offset(cfg, 42)
        self.assertEqual(telegram_bot.read_offset(cfg), 42)

    def test_a_corrupt_offset_is_not_read_as_zero(self):
        """Offset 0 asks Telegram for its whole backlog — a day of old questions,
        each one a real model call. Unknown must not read as 'start over'."""
        cfg = bot_cfg()
        telegram_bot._offset_path(cfg).write_text("{not json", encoding="utf-8")
        self.assertIsNone(telegram_bot.read_offset(cfg))

    def test_resync_skips_the_backlog_instead_of_answering_it(self):
        cfg = bot_cfg()
        bot = make_bot(cfg, backend=FakeBackend("hi"))
        with mock.patch("chat.telegram_bot.telegram_api.get_updates",
                        return_value=[message(update_id=880)]) as updates:
            self.assertEqual(bot._resync_offset(), 881)
        self.assertEqual(updates.call_args.args[1], -1)   # only the most recent
        self.assertEqual(telegram_bot.read_offset(cfg), 881)   # and it is persisted

    def test_missing_offset_starts_at_zero(self):
        cfg = bot_cfg()
        path = telegram_bot._offset_path(cfg)
        if path.exists():
            path.unlink()
        self.assertEqual(telegram_bot.read_offset(cfg), 0)

    def test_poll_advances_past_processed_updates(self):
        cfg = bot_cfg(chat="555")
        bot = make_bot(cfg, backend=FakeBackend())
        updates = [message(chat_id="555", update_id=10),
                   message(chat_id="555", update_id=11)]
        with mock.patch("chat.telegram_bot.telegram_api.get_updates", return_value=updates) as gu, \
             mock.patch("chat.telegram_bot.telegram_api.send_message"):
            new_offset = bot.poll_once(0)
        self.assertEqual(gu.call_args.args[1], 0)   # requested from the current offset
        self.assertEqual(new_offset, 12)            # highest update_id + 1


# ── backend selection & prompt ───────────────────────────────────────────────

class TestExpiringReplies(unittest.TestCase):
    """chat.expire_replies_after_seconds: the bot deletes its own reply later."""

    def _bot(self, ttl, reply="ok"):
        cfg = bot_cfg()
        cfg._raw["chat"]["expire_replies_after_seconds"] = ttl
        return make_bot(cfg, backend=FakeBackend(reply))

    def test_nothing_is_queued_when_the_ttl_is_zero(self):
        bot = self._bot(0)
        with mock.patch("chat.telegram_bot.telegram_api.send_message", return_value=[7]):
            bot.handle(message())
        self.assertEqual(bot._expiring, [])

    def test_sent_reply_is_queued_and_deleted_when_due(self):
        bot = self._bot(60)
        with mock.patch("chat.telegram_bot.telegram_api.send_message", return_value=[7, 8]):
            bot.handle(message())
        self.assertEqual([mid for _, _, mid in bot._expiring], [7, 8])

        with mock.patch("chat.telegram_bot.telegram_api.delete_message") as delete:
            self.assertEqual(bot.sweep_expired(), 0)      # not due yet — nothing goes
            self.assertFalse(delete.called)
            bot._expiring = [(0.0, chat, mid) for _, chat, mid in bot._expiring]
            self.assertEqual(bot.sweep_expired(), 2)
        self.assertEqual([c.args[2] for c in delete.call_args_list], [7, 8])
        self.assertEqual(bot._expiring, [])               # queue drains

    def test_the_users_own_message_is_never_touched(self):
        """Telegram forbids it in a private chat, and the bot must not try."""
        bot = self._bot(60)
        with mock.patch("chat.telegram_bot.telegram_api.send_message", return_value=[7]):
            bot.handle(message(update_id=1))
        queued = [mid for _, _, mid in bot._expiring]
        self.assertEqual(queued, [7])                      # the reply …
        self.assertNotIn(INBOUND_ID, queued)               # … and never the question

    def test_partial_send_still_expires_what_was_delivered(self):
        """Parts that reached the chat must expire even though the send failed."""
        bot = self._bot(60)
        failure = telegram_api.PartialSend("can't parse entities",
                                           sent_ids=[11], unsent="the rest")
        with mock.patch("chat.telegram_bot.telegram_api.send_message",
                        side_effect=[failure, [12]]):
            self.assertTrue(bot.handle(message()))
        self.assertEqual(sorted(mid for _, _, mid in bot._expiring), [11, 12])

    def test_a_failed_deletion_does_not_break_the_loop(self):
        bot = self._bot(60)
        bot._expiring = [(0.0, "555", 7), (0.0, "555", 8)]
        with mock.patch("chat.telegram_bot.telegram_api.delete_message",
                        side_effect=[telegram_api.TelegramError("message to delete not found"),
                                     None]) as delete:
            self.assertEqual(bot.sweep_expired(), 1)      # the second one still goes
        self.assertEqual(delete.call_count, 2)

    def test_poll_sweeps_without_any_updates(self):
        bot = self._bot(60)
        bot._expiring = [(0.0, "555", 7)]
        with mock.patch("chat.telegram_bot.telegram_api.get_updates", return_value=[]), \
             mock.patch("chat.telegram_bot.telegram_api.delete_message") as delete:
            bot.poll_once(0)
        self.assertTrue(delete.called)


class TestHeader(unittest.TestCase):
    """The first line of every reply: the *checked* session mode, the agent mode,
    and which model answered."""

    def test_states_mode_agent_and_model(self):
        cfg = bot_cfg()
        cfg._raw["chat"]["model"] = "claude-haiku-4-5-20251001"
        bot = make_bot(cfg, backend=FakeBackend("hi"))
        head = bot.header()
        self.assertIn("READ-ONLY", head)
        self.assertIn("✅", head)
        self.assertIn("MONITOR", head)
        self.assertIn("Haiku 4.5", head)

    def test_session_agent_and_model_are_separate_labelled_lines(self):
        """Three different facts — never merged into one badge (see mode.py)."""
        cfg = bot_cfg()
        lines = make_bot(cfg, backend=FakeBackend("hi")).header().splitlines()
        self.assertIn("CLI session:", lines[0])
        self.assertIn("READ-ONLY", lines[0])
        self.assertIn("Agent mode:", lines[1])
        self.assertIn("MONITOR", lines[1])
        self.assertNotIn("READ-ONLY", lines[1])     # the session mode is not the agent's
        self.assertIn("Model:", lines[2])
        self.assertEqual(lines[3], telegram_format.RULE)

    def test_body_follows_the_rule(self):
        cfg = bot_cfg()
        bot = make_bot(cfg, backend=FakeBackend("AAPL is +12.8%."))
        with mock.patch("chat.telegram_bot.telegram_api.send_message") as send:
            bot.handle(message())
        sent = send.call_args.args[2].splitlines()
        self.assertEqual(sent[-2], telegram_format.RULE)
        self.assertEqual(sent[-1], "AAPL is +12.8%.")

    def test_unknown_session_is_not_dressed_up_as_read_only(self):
        cfg = bot_cfg()
        bot = make_bot(cfg, backend=FakeBackend("hi"),
                       status=lambda: fake_status(mode.SessionMode.UNKNOWN,
                                                  warning="could not confirm"))
        head = bot.header()
        self.assertIn("UNKNOWN", head)
        self.assertNotIn("READ-ONLY", head)
        self.assertIn("⚠️", head)          # the badge still flags it …
        self.assertNotIn("could not confirm", head)   # … without the explanation

    def test_the_warning_sentence_stays_off_the_phone(self):
        """A standing condition explained on every single reply is noise; the
        ⚠️ carries it, and `./sc-agent status` carries the sentence."""
        cfg = bot_cfg()
        bot = make_bot(cfg, backend=FakeBackend("hi"),
                       status=lambda: fake_status(mode.SessionMode.UNKNOWN,
                                                  warning="`sc` does not report session scope"))
        self.assertEqual(len(bot.header().splitlines()), 4)   # session + agent + model + rule
        self.assertNotIn("does not report", bot.header())

    def test_failed_check_reports_unknown_rather_than_crashing(self):
        cfg = bot_cfg()
        def boom():
            raise mode.ModeMismatch("session is READ-WRITE")
        bot = make_bot(cfg, backend=FakeBackend("hi"), status=boom)
        with mock.patch("chat.telegram_bot.telegram_api.send_message") as send:
            self.assertTrue(bot.handle(message()))
        self.assertIn("UNKNOWN", send.call_args.args[2])

    def test_fixture_mode_is_disclosed(self):
        cfg = bot_cfg()
        bot = make_bot(cfg, backend=FakeBackend("hi"),
                       status=lambda: fake_status(offline=True))
        self.assertIn("fixture", bot.header())

    def test_session_is_checked_once_per_cache_window(self):
        cfg = bot_cfg()
        calls = []
        bot = make_bot(cfg, backend=FakeBackend("hi"),
                       status=lambda: (calls.append(1), fake_status())[1])
        with mock.patch("chat.telegram_bot.telegram_api.send_message"):
            bot.handle(message())
            bot.handle(message())
        self.assertEqual(len(calls), 1)

    def test_an_answer_about_monitor_mode_keeps_its_first_line(self):
        """"What does MONITOR mean?" is a fair question — its answer opens with
        the word, and stripping that line would delete the answer itself."""
        reply = ("Monitor means the agent only suggests; it never trades.\n"
                 "Ask the Scalable app to place an order.")
        cfg = bot_cfg()
        bot = make_bot(cfg, backend=FakeBackend(reply))
        with mock.patch("chat.telegram_bot.telegram_api.send_message") as send:
            bot.handle(message())
        self.assertIn("Monitor means the agent only suggests", send.call_args.args[2])

    def test_model_written_mode_line_is_not_duplicated(self):
        cfg = bot_cfg()
        bot = make_bot(cfg, backend=FakeBackend("READ-ONLY\nAAPL is +12.8%."))
        with mock.patch("chat.telegram_bot.telegram_api.send_message") as send:
            bot.handle(message())
        self.assertEqual(send.call_args.args[2].count("READ-ONLY"), 1)

    def test_header_can_be_turned_off(self):
        cfg = bot_cfg()
        cfg._raw["chat"]["header"] = False
        bot = make_bot(cfg, backend=FakeBackend("just the answer"))
        with mock.patch("chat.telegram_bot.telegram_api.send_message") as send:
            bot.handle(message())
        self.assertEqual(send.call_args.args[2], "just the answer")


class TestHtmlFormatting(unittest.TestCase):
    def test_escapes_before_converting(self):
        out = telegram_format.to_html("5 < 6 & AT&T **wins**")
        self.assertIn("&lt;", out)
        self.assertIn("&amp;", out)
        self.assertIn("<b>wins</b>", out)

    def test_code_survives_emphasis_rules(self):
        out = telegram_format.to_html("run `./sc-agent --offline status`")
        self.assertIn("<code>./sc-agent --offline status</code>", out)
        self.assertNotIn("<i>", out)

    def test_fence_becomes_pre(self):
        out = telegram_format.to_html("```bash\n./sc-agent status\n```")
        self.assertEqual(out, "<pre>./sc-agent status</pre>")

    def test_link_becomes_anchor(self):
        out = telegram_format.to_html("see [Reuters](https://reuters.com/a)")
        self.assertEqual(out, 'see <a href="https://reuters.com/a">Reuters</a>')

    def test_quote_in_a_url_cannot_break_out_of_href(self):
        out = telegram_format.to_html('[x](https://x.com/a?q="b")')
        self.assertIn("&quot;", out)
        self.assertEqual(out.count('href="'), 1)
        self.assertTrue(out.endswith("</a>"))

    def test_ampersand_in_a_url_is_not_double_escaped(self):
        out = telegram_format.to_html("[x](https://x.com/a?b=1&c=2)")
        self.assertIn("b=1&amp;c=2", out)
        self.assertNotIn("&amp;amp;", out)

    def test_heading_becomes_a_bold_line(self):
        self.assertEqual(telegram_format.to_html("## Verdict"), "<b>Verdict</b>")

    def test_bullets_become_dots(self):
        out = telegram_format.to_html("- one\n* two")
        self.assertEqual(out, "• one\n• two")

    def test_emoji_pass_through(self):
        self.assertEqual(telegram_format.to_html("🔴 SELL AAPL"), "🔴 SELL AAPL")

    def test_html_to_plain_round_trips_links(self):
        out = telegram_format.html_to_plain(
            '<b>Mode:</b> READ-ONLY\n<a href="https://x.com/a">Apple</a>')
        self.assertEqual(out, "Mode: READ-ONLY\nApple (https://x.com/a)")

    def test_model_label_shortens_claude_ids(self):
        self.assertEqual(telegram_format.model_label("claude-haiku-4-5-20251001"),
                         "Haiku 4.5")
        self.assertEqual(telegram_format.model_label("claude-opus-5"), "Opus 5")

    def test_model_label_leaves_other_ids_alone(self):
        self.assertEqual(telegram_format.model_label("llama3:8b"), "llama3:8b")


class TestPlainText(unittest.TestCase):
    def test_flattens_common_markdown(self):
        out = telegram_bot.to_plain_text(
            "# Status\n**READ-ONLY**\n- up _12%_ via `sc`\n```\ncode\n```")
        self.assertNotIn("**", out)
        self.assertNotIn("#", out)
        self.assertNotIn("`", out)
        self.assertIn("READ-ONLY", out)
        self.assertIn("• up 12% via sc", out)

    def test_link_becomes_text_and_url(self):
        out = telegram_bot.to_plain_text("see [Apple](https://x.com/a)")
        self.assertEqual(out, "see Apple (https://x.com/a)")

    def test_plain_text_is_untouched(self):
        plain = "READ-ONLY | MONITOR\nAAPL is +12.8%, past your sell line."
        self.assertEqual(telegram_bot.to_plain_text(plain), plain)


class TestAudit(unittest.TestCase):
    def _read_audit(self, cfg):
        path = telegram_bot._audit_path(cfg)
        if not path.exists():
            return []
        return [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines() if line]

    def _fresh_cfg(self, **kw):
        cfg = bot_cfg(**kw)
        path = telegram_bot._audit_path(cfg)
        if path.exists():
            path.unlink()
        return cfg

    def test_full_question_and_answer_are_recorded(self):
        cfg = self._fresh_cfg(chat="555")
        long_q = "why sell Apple? " + "detail " * 60   # well past the 120-char log cap
        long_q = long_q.strip()                          # handle() strips edges before storing
        bot = make_bot(cfg, backend=FakeBackend("Up 12.8% — past your sell line."))
        with mock.patch("chat.telegram_bot.telegram_api.send_message"):
            bot.handle(message(chat_id="555", text=long_q))
        records = self._read_audit(cfg)
        self.assertEqual(len(records), 1)
        rec = records[0]
        self.assertTrue(rec["authorised"])
        self.assertEqual(rec["question"], long_q)                    # full, not truncated
        self.assertIn("Up 12.8% — past your sell line.", rec["answer"])
        self.assertNotIn("<b>", rec["answer"])       # recorded as sent, minus the markup
        self.assertEqual(rec["mode"], "READ-ONLY")   # the checked session mode
        self.assertTrue(rec["delivered"])
        self.assertIn("model", rec)
        self.assertIn("at", rec)

    def test_usage_is_recorded_when_the_backend_reports_it(self):
        cfg = self._fresh_cfg(chat="555")
        backend = FakeBackend("Up 12.8%.")
        backend.last_usage = {"tokens_in": 900, "tokens_out": 120, "cost_usd": 0.004}
        bot = make_bot(cfg, backend=backend)
        with mock.patch("chat.telegram_bot.telegram_api.send_message"):
            bot.handle(message(chat_id="555"))
        rec = self._read_audit(cfg)[0]
        self.assertEqual(rec["usage"]["tokens_out"], 120)
        self.assertEqual(rec["usage"]["cost_usd"], 0.004)

    def test_no_usage_key_when_backend_reports_none(self):
        cfg = self._fresh_cfg(chat="555")
        bot = make_bot(cfg, backend=FakeBackend("hi"))  # no last_usage
        with mock.patch("chat.telegram_bot.telegram_api.send_message"):
            bot.handle(message(chat_id="555"))
        self.assertNotIn("usage", self._read_audit(cfg)[0])

    def test_unauthorised_attempt_is_recorded(self):
        cfg = self._fresh_cfg(chat="555")
        bot = make_bot(cfg, backend=FakeBackend())
        with mock.patch("chat.telegram_bot.telegram_api.send_message"):
            bot.handle(message(chat_id="999", text="who are you"))
        rec = self._read_audit(cfg)[0]
        self.assertFalse(rec["authorised"])
        self.assertEqual(rec["chat"], "999")
        self.assertIsNone(rec["answer"])

    def test_audit_can_be_turned_off(self):
        cfg = self._fresh_cfg(chat="555")
        cfg._raw["chat"]["audit"] = False
        bot = make_bot(cfg, backend=FakeBackend("hi"))
        with mock.patch("chat.telegram_bot.telegram_api.send_message"):
            bot.handle(message(chat_id="555"))
        self.assertEqual(self._read_audit(cfg), [])


class TestBackendSelection(unittest.TestCase):
    def test_default_is_claude(self):
        self.assertIsInstance(chat_backends.build_backend(bot_cfg(backend="claude")),
                              chat_backends.ClaudeBackend)

    def test_ollama_selected_but_refuses(self):
        backend = chat_backends.build_backend(bot_cfg(backend="ollama"))
        self.assertIsInstance(backend, chat_backends.OllamaBackend)
        with self.assertRaises(chat_backends.BackendError):
            backend.answer("hi")

    def test_unknown_backend_raises(self):
        with self.assertRaises(chat_backends.BackendError):
            chat_backends.build_backend(bot_cfg(backend="bogus"))


class TestStandingPrompt(unittest.TestCase):
    """The routing and headless rules a chat answer depends on. A Telegram reply
    that asks for permission, or that spends two minutes building an HTML file,
    is a failed answer — both have happened, so both are pinned here."""

    def test_news_questions_are_routed_to_research(self):
        prompt = chat_backends.system_prompt(bot_cfg())
        self.assertIn("research", prompt)
        self.assertIn("portfolio-report", prompt)      # named, to be ruled out
        self.assertIn("Never run", prompt)

    def test_headless_rule_forbids_asking_for_permission(self):
        prompt = chat_backends.system_prompt(bot_cfg()).lower()
        self.assertIn("headless", prompt)
        self.assertIn("never ask for permission", prompt)


class TestRedactionToggle(unittest.TestCase):
    def test_redaction_clause_present_when_on(self):
        self.assertIn("euro", chat_backends.system_prompt(bot_cfg(redact=True)).lower())

    def test_redaction_clause_absent_when_off(self):
        self.assertNotIn("euro amounts", chat_backends.system_prompt(bot_cfg(redact=False)))


class TestClaudeCommand(unittest.TestCase):
    """_command() wraps the real claude invocation in `/bin/bash -ilc "...;
    exec ..."` (shell_env.wrap — the PATH fix for a plain subprocess call
    otherwise missing wherever `claude` is actually installed), so the real
    command lives inside cmd[2] as one shell-quoted string, not as separate
    list elements. See test_market_report.py for the same pattern."""

    def test_command_carries_question_model_and_system_prompt(self):
        cfg = bot_cfg()
        cfg._raw["chat"]["model"] = "claude-test-9"
        cmd = chat_backends.ClaudeBackend(cfg)._command("why sell Apple?")
        self.assertEqual(cmd[:2], ["/bin/bash", "-ilc"])
        inner = cmd[2]
        self.assertIn("-p", inner)
        self.assertIn("why sell Apple?", inner)
        self.assertIn("--model claude-test-9", inner)
        self.assertIn("--append-system-prompt", inner)

    def test_extra_args_are_appended(self):
        cfg = bot_cfg()
        cfg._raw["chat"]["claude"]["extra_args"] = ["--permission-mode", "plan"]
        inner = chat_backends.ClaudeBackend(cfg)._command("hi")[2]
        self.assertTrue(inner.endswith("--permission-mode plan"))

    def test_missing_cli_becomes_backend_error(self):
        cfg = bot_cfg()
        with mock.patch("chat.chat_backends.subprocess.run", side_effect=FileNotFoundError):
            with self.assertRaises(chat_backends.BackendError):
                chat_backends.ClaudeBackend(cfg).answer("hi")

    def test_output_format_json_precedes_extra_args(self):
        cfg = bot_cfg()
        cfg._raw["chat"]["claude"]["extra_args"] = ["--allowedTools", "Bash", "Read"]
        inner = chat_backends.ClaudeBackend(cfg)._command("hi")[2]
        self.assertIn("--output-format json", inner)
        # --allowedTools is variadic and must stay last; json flag comes before it
        self.assertLess(inner.index("--output-format"), inner.index("--allowedTools"))

    def test_successful_run_parses_json_result(self):
        cfg = bot_cfg()
        payload = json.dumps({
            "result": "READ-ONLY. HOLD everything.",
            "total_cost_usd": 0.0123,
            "num_turns": 3,
            "usage": {"input_tokens": 1200, "output_tokens": 340,
                      "cache_read_input_tokens": 800},
        })
        proc = mock.MagicMock(stdout=payload + "\n", stderr="", returncode=0)
        with mock.patch("chat.chat_backends.subprocess.run", return_value=proc):
            backend = chat_backends.ClaudeBackend(cfg)
            self.assertEqual(backend.answer("hi"), "READ-ONLY. HOLD everything.")
            self.assertEqual(backend.last_usage["tokens_in"], 1200)
            self.assertEqual(backend.last_usage["tokens_out"], 340)
            self.assertEqual(backend.last_usage["cache_read_tokens"], 800)
            self.assertEqual(backend.last_usage["cost_usd"], 0.0123)
            self.assertEqual(backend.last_usage["model_turns"], 3)

    def test_non_json_stdout_falls_back_to_raw_text(self):
        cfg = bot_cfg()
        proc = mock.MagicMock(stdout="plain answer, no json\n", stderr="", returncode=0)
        with mock.patch("chat.chat_backends.subprocess.run", return_value=proc):
            backend = chat_backends.ClaudeBackend(cfg)
            self.assertEqual(backend.answer("hi"), "plain answer, no json")
            self.assertIsNone(backend.last_usage)


if __name__ == "__main__":
    unittest.main()
