"""The inbound Telegram bot — sender lock, offset, redaction, backend selection."""

from __future__ import annotations

import json
import unittest
from unittest import mock

import helpers

import chat_backends
import telegram_api
import telegram_bot


def bot_cfg(*, redact=True, backend="claude", token="TOK", chat="555"):
    """Real agent.toml with the [chat] block + secrets patched in, mirroring the
    alert tests' cfg_with — credentials go through Config.secret, never the tree."""
    cfg = helpers.config()
    chat_tbl = cfg._raw.setdefault("chat", {})
    chat_tbl["redact"] = redact
    chat_tbl["backend"] = backend
    cfg._secrets = {"TELEGRAM_BOT_TOKEN": token, "TELEGRAM_CHAT_ID": chat}
    return cfg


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


def message(chat_id="555", text="how am I doing?", update_id=1):
    return {"update_id": update_id,
            "message": {"chat": {"id": chat_id}, "text": text}}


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
        with mock.patch("telegram_api._post", return_value='{"ok":true}') as post:
            telegram_api.send_message("T", "9", "hi", timeout=1)
            params = post.call_args.args[2]
            self.assertEqual(params["parse_mode"], "HTML")

    def test_plain_text_omits_parse_mode(self):
        with mock.patch("telegram_api._post", return_value='{"ok":true}') as post:
            telegram_api.send_message("T", "9", "hi", timeout=1, parse_mode="")
            params = post.call_args.args[2]
            self.assertNotIn("parse_mode", params)

    def test_not_ok_raises(self):
        body = '{"ok":false,"description":"bot was blocked by the user"}'
        with mock.patch("telegram_api._post", return_value=body):
            with self.assertRaises(telegram_api.TelegramError) as ctx:
                telegram_api.send_message("T", "9", "hi", timeout=1)
            self.assertIn("blocked", str(ctx.exception))


class TestGetUpdates(unittest.TestCase):
    def test_returns_result_list(self):
        body = json.dumps({"ok": True, "result": [message(update_id=7)]})
        with mock.patch("telegram_api._post", return_value=body) as post:
            updates = telegram_api.get_updates("T", 5, timeout=1)
            self.assertEqual(updates[0]["update_id"], 7)
            self.assertEqual(post.call_args.args[2]["offset"], 5)  # offset forwarded

    def test_not_ok_raises(self):
        with mock.patch("telegram_api._post", return_value='{"ok":false,"description":"x"}'):
            with self.assertRaises(telegram_api.TelegramError):
                telegram_api.get_updates("T", 0, timeout=1)


# ── the sender allow-list (the primary lock) ─────────────────────────────────

class TestSenderAllowList(unittest.TestCase):
    def test_authorised_chat_is_answered(self):
        cfg = bot_cfg(chat="555")
        bot = telegram_bot.Bot(cfg, backend=FakeBackend("hi there"))
        with mock.patch("telegram_bot.telegram_api.send_message") as send:
            answered = bot.handle(message(chat_id="555"))
        self.assertTrue(answered)
        self.assertEqual(send.call_args.args[1], "555")
        self.assertEqual(send.call_args.args[2], "hi there")

    def test_foreign_chat_is_ignored(self):
        cfg = bot_cfg(chat="555")
        backend = FakeBackend()
        bot = telegram_bot.Bot(cfg, backend=backend)
        with mock.patch("telegram_bot.telegram_api.send_message") as send:
            answered = bot.handle(message(chat_id="999"))
        self.assertFalse(answered)
        self.assertFalse(send.called)          # never even reaches Telegram
        self.assertEqual(backend.asked, [])    # never even reaches the model

    def test_empty_text_is_ignored(self):
        cfg = bot_cfg()
        bot = telegram_bot.Bot(cfg, backend=FakeBackend())
        with mock.patch("telegram_bot.telegram_api.send_message") as send:
            self.assertFalse(bot.handle(message(text="   ")))
            self.assertFalse(send.called)


# ── answering ────────────────────────────────────────────────────────────────

class TestAnswering(unittest.TestCase):
    def test_reply_is_plain_text(self):
        cfg = bot_cfg()
        bot = telegram_bot.Bot(cfg, backend=FakeBackend("<b>not html</b> & co"))
        with mock.patch("telegram_bot.telegram_api.send_message") as send:
            bot.handle(message())
        self.assertEqual(send.call_args.kwargs["parse_mode"], "")

    def test_markdown_is_stripped_before_sending(self):
        cfg = bot_cfg()
        raw = "**Up 12.8%** — past your `sell` line.\n- watch _closely_"
        bot = telegram_bot.Bot(cfg, backend=FakeBackend(raw))
        with mock.patch("telegram_bot.telegram_api.send_message") as send:
            bot.handle(message())
        sent = send.call_args.args[2]
        self.assertNotIn("**", sent)
        self.assertNotIn("`", sent)
        self.assertIn("Up 12.8%", sent)
        self.assertIn("• watch closely", sent)

    def test_backend_error_becomes_a_reply_not_a_crash(self):
        cfg = bot_cfg()
        backend = FakeBackend(error=chat_backends.BackendError("model offline"))
        bot = telegram_bot.Bot(cfg, backend=backend)
        with mock.patch("telegram_bot.telegram_api.send_message") as send:
            answered = bot.handle(message())
        self.assertTrue(answered)
        self.assertIn("model offline", send.call_args.args[2])


# ── offset / polling ─────────────────────────────────────────────────────────

class TestOffset(unittest.TestCase):
    def test_round_trips_through_disk(self):
        cfg = bot_cfg()
        telegram_bot.write_offset(cfg, 42)
        self.assertEqual(telegram_bot.read_offset(cfg), 42)

    def test_missing_offset_starts_at_zero(self):
        cfg = bot_cfg()
        path = telegram_bot._offset_path(cfg)
        if path.exists():
            path.unlink()
        self.assertEqual(telegram_bot.read_offset(cfg), 0)

    def test_poll_advances_past_processed_updates(self):
        cfg = bot_cfg(chat="555")
        bot = telegram_bot.Bot(cfg, backend=FakeBackend())
        updates = [message(chat_id="555", update_id=10),
                   message(chat_id="555", update_id=11)]
        with mock.patch("telegram_bot.telegram_api.get_updates", return_value=updates) as gu, \
             mock.patch("telegram_bot.telegram_api.send_message"):
            new_offset = bot.poll_once(0)
        self.assertEqual(gu.call_args.args[1], 0)   # requested from the current offset
        self.assertEqual(new_offset, 12)            # highest update_id + 1


# ── backend selection & prompt ───────────────────────────────────────────────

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
        bot = telegram_bot.Bot(cfg, backend=FakeBackend("Up 12.8% — past your sell line."))
        with mock.patch("telegram_bot.telegram_api.send_message"):
            bot.handle(message(chat_id="555", text=long_q))
        records = self._read_audit(cfg)
        self.assertEqual(len(records), 1)
        rec = records[0]
        self.assertTrue(rec["authorised"])
        self.assertEqual(rec["question"], long_q)                    # full, not truncated
        self.assertEqual(rec["answer"], "Up 12.8% — past your sell line.")
        self.assertTrue(rec["delivered"])
        self.assertIn("model", rec)
        self.assertIn("at", rec)

    def test_usage_is_recorded_when_the_backend_reports_it(self):
        cfg = self._fresh_cfg(chat="555")
        backend = FakeBackend("Up 12.8%.")
        backend.last_usage = {"tokens_in": 900, "tokens_out": 120, "cost_usd": 0.004}
        bot = telegram_bot.Bot(cfg, backend=backend)
        with mock.patch("telegram_bot.telegram_api.send_message"):
            bot.handle(message(chat_id="555"))
        rec = self._read_audit(cfg)[0]
        self.assertEqual(rec["usage"]["tokens_out"], 120)
        self.assertEqual(rec["usage"]["cost_usd"], 0.004)

    def test_no_usage_key_when_backend_reports_none(self):
        cfg = self._fresh_cfg(chat="555")
        bot = telegram_bot.Bot(cfg, backend=FakeBackend("hi"))  # no last_usage
        with mock.patch("telegram_bot.telegram_api.send_message"):
            bot.handle(message(chat_id="555"))
        self.assertNotIn("usage", self._read_audit(cfg)[0])

    def test_unauthorised_attempt_is_recorded(self):
        cfg = self._fresh_cfg(chat="555")
        bot = telegram_bot.Bot(cfg, backend=FakeBackend())
        with mock.patch("telegram_bot.telegram_api.send_message"):
            bot.handle(message(chat_id="999", text="who are you"))
        rec = self._read_audit(cfg)[0]
        self.assertFalse(rec["authorised"])
        self.assertEqual(rec["chat"], "999")
        self.assertIsNone(rec["answer"])

    def test_audit_can_be_turned_off(self):
        cfg = self._fresh_cfg(chat="555")
        cfg._raw["chat"]["audit"] = False
        bot = telegram_bot.Bot(cfg, backend=FakeBackend("hi"))
        with mock.patch("telegram_bot.telegram_api.send_message"):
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


class TestRedactionToggle(unittest.TestCase):
    def test_redaction_clause_present_when_on(self):
        self.assertIn("euro", chat_backends.system_prompt(bot_cfg(redact=True)).lower())

    def test_redaction_clause_absent_when_off(self):
        self.assertNotIn("euro amounts", chat_backends.system_prompt(bot_cfg(redact=False)))


class TestClaudeCommand(unittest.TestCase):
    def test_command_carries_question_model_and_system_prompt(self):
        cfg = bot_cfg()
        cfg._raw["chat"]["model"] = "claude-test-9"
        cmd = chat_backends.ClaudeBackend(cfg)._command("why sell Apple?")
        self.assertIn("-p", cmd)
        self.assertIn("why sell Apple?", cmd)
        self.assertEqual(cmd[cmd.index("--model") + 1], "claude-test-9")
        self.assertIn("--append-system-prompt", cmd)

    def test_extra_args_are_appended(self):
        cfg = bot_cfg()
        cfg._raw["chat"]["claude"]["extra_args"] = ["--permission-mode", "plan"]
        cmd = chat_backends.ClaudeBackend(cfg)._command("hi")
        self.assertEqual(cmd[-2:], ["--permission-mode", "plan"])

    def test_missing_cli_becomes_backend_error(self):
        cfg = bot_cfg()
        with mock.patch("chat_backends.subprocess.run", side_effect=FileNotFoundError):
            with self.assertRaises(chat_backends.BackendError):
                chat_backends.ClaudeBackend(cfg).answer("hi")

    def test_output_format_json_precedes_extra_args(self):
        cfg = bot_cfg()
        cfg._raw["chat"]["claude"]["extra_args"] = ["--allowedTools", "Bash", "Read"]
        cmd = chat_backends.ClaudeBackend(cfg)._command("hi")
        self.assertEqual(cmd[cmd.index("--output-format") + 1], "json")
        # --allowedTools is variadic and must stay last; json flag comes before it
        self.assertLess(cmd.index("--output-format"), cmd.index("--allowedTools"))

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
        with mock.patch("chat_backends.subprocess.run", return_value=proc):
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
        with mock.patch("chat_backends.subprocess.run", return_value=proc):
            backend = chat_backends.ClaudeBackend(cfg)
            self.assertEqual(backend.answer("hi"), "plain answer, no json")
            self.assertIsNone(backend.last_usage)


if __name__ == "__main__":
    unittest.main()
