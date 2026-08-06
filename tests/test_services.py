"""services.py — the bot registry, cron rendering, and start/stop dispatch.

Subprocess-invoking backends (crontab, pgrep) are mocked, the same policy the
old test_scheduler.py stated for itself: cover the rendering and the pure
logic; never actually shell out to a platform tool from a test. The one
exception is the resident (nohup/pidfile) mechanics, which only make sense on
a real POSIX process model (macOS/Linux, not native Windows) and are skipped
elsewhere — they were verified by hand against a real Linux target during
development (see the session's own commit history), not just here."""

from __future__ import annotations

import os
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import helpers

from runners import services


class TestRegistry(unittest.TestCase):
    def setUp(self):
        self.cfg = helpers.config()
        self.reg = services.registry(self.cfg)

    def test_known_bots(self):
        self.assertEqual(set(self.reg), {"monitor", "telegram", "calendar"})

    def test_monitor_is_interval_always_enabled(self):
        spec = self.reg["monitor"]
        self.assertEqual(spec.shape, "interval")
        self.assertEqual(spec.argv, ("monitor",))
        self.assertIsNone(spec.enabled_key)
        self.assertEqual(spec.schedule_key, "monitor.interval_minutes")

    def test_telegram_is_resident_gated_by_chat_enabled(self):
        spec = self.reg["telegram"]
        self.assertEqual(spec.shape, "resident")
        self.assertEqual(spec.argv, ("chat",))
        self.assertEqual(spec.enabled_key, "chat.enabled")

    def test_calendar_is_daily_gated_by_earnings_enabled(self):
        spec = self.reg["calendar"]
        self.assertEqual(spec.shape, "daily")
        self.assertEqual(spec.argv, ("earnings",))
        self.assertEqual(spec.enabled_key, "earnings.enabled")
        self.assertEqual(spec.schedule_key, "earnings.times")

    def test_spec_for_unknown_bot_raises(self):
        with self.assertRaises(KeyError):
            services.spec_for(self.cfg, "does-not-exist")


class TestIsEnabled(unittest.TestCase):
    def test_no_enabled_key_means_always_on(self):
        cfg = helpers.config()
        spec = services.registry(cfg)["monitor"]
        self.assertTrue(services.is_enabled(cfg, spec))

    def test_gated_key_is_respected(self):
        cfg = helpers.config()
        cfg._raw.setdefault("chat", {})["enabled"] = False
        spec = services.registry(cfg)["telegram"]
        self.assertFalse(services.is_enabled(cfg, spec))
        cfg._raw["chat"]["enabled"] = True
        self.assertTrue(services.is_enabled(cfg, spec))


class TestScheduleHelpers(unittest.TestCase):
    def test_interval_minutes_floors_at_one(self):
        cfg = helpers.config()
        cfg._raw.setdefault("monitor", {})["interval_minutes"] = 0
        spec = services.registry(cfg)["monitor"]
        self.assertEqual(services.interval_minutes(cfg, spec), 1)

    def test_interval_seconds_is_minutes_times_sixty(self):
        cfg = helpers.config()
        cfg._raw.setdefault("monitor", {})["interval_minutes"] = 5
        spec = services.registry(cfg)["monitor"]
        self.assertEqual(services.interval_seconds(cfg, spec), 300)

    def test_daily_times_reads_the_configured_list(self):
        cfg = helpers.config()
        cfg._raw.setdefault("earnings", {})["times"] = ["08:00", "22:15"]
        spec = services.registry(cfg)["calendar"]
        self.assertEqual(services.daily_times(cfg, spec), ["08:00", "22:15"])


class TestCronLines(unittest.TestCase):
    def setUp(self):
        self.cfg = helpers.config()
        self.reg = services.registry(self.cfg)

    def test_interval_one_minute_is_every_minute(self):
        self.cfg._raw.setdefault("monitor", {})["interval_minutes"] = 1
        line = services._cron_lines(self.cfg, self.reg["monitor"])[0]
        self.assertTrue(line.startswith("* * * * *"))

    def test_interval_n_minutes_uses_slash_notation(self):
        self.cfg._raw.setdefault("monitor", {})["interval_minutes"] = 15
        line = services._cron_lines(self.cfg, self.reg["monitor"])[0]
        self.assertTrue(line.startswith("*/15 * * * *"))

    def test_daily_emits_one_line_per_time(self):
        self.cfg._raw.setdefault("earnings", {})["times"] = ["08:00", "22:15"]
        lines = services._cron_lines(self.cfg, self.reg["calendar"])
        self.assertEqual(len(lines), 2)
        self.assertTrue(lines[0].startswith("0 8 * * 1-5"))
        self.assertTrue(lines[1].startswith("15 22 * * 1-5"))

    def test_weekdays_collapse_to_a_readable_range(self):
        """`crontab -l` should say 'weekdays' at a glance, not list five numbers."""
        self.cfg._raw.setdefault("earnings", {})["days"] = ["mon", "tue", "wed", "thu", "fri"]
        self.assertEqual(services._cron_dow(self.cfg, self.reg["calendar"]), "1-5")

    def test_all_seven_days_means_every_day(self):
        self.cfg._raw.setdefault("earnings", {})["days"] = [
            "mon", "tue", "wed", "thu", "fri", "sat", "sun"]
        self.assertEqual(services._cron_dow(self.cfg, self.reg["calendar"]), "*")
        self.assertIn("* * *", services._cron_lines(self.cfg, self.reg["calendar"])[0])

    def test_scattered_days_are_listed(self):
        self.cfg._raw.setdefault("earnings", {})["days"] = ["mon", "wed", "fri"]
        self.assertEqual(services._cron_dow(self.cfg, self.reg["calendar"]), "1,3,5")

    def test_an_unknown_day_name_is_refused_not_ignored(self):
        """Dropping it would narrow the schedule silently; dropping every name
        would widen it to all seven. Neither is what the config asked for."""
        self.cfg._raw.setdefault("earnings", {})["days"] = ["mnday", "tue"]
        with self.assertRaises(ValueError) as ctx:
            services._cron_dow(self.cfg, self.reg["calendar"])
        self.assertIn("mnday", str(ctx.exception))

    def test_all_unknown_days_do_not_silently_become_every_day(self):
        self.cfg._raw.setdefault("earnings", {})["days"] = ["omn", "teu"]
        with self.assertRaises(ValueError):
            services._cron_lines(self.cfg, self.reg["calendar"])

    def test_a_bot_without_a_days_key_runs_every_day(self):
        """Only bots that declare days_key are restricted; the monitor gates itself in-run."""
        self.assertEqual(services.days(self.cfg, self.reg["monitor"]), [])
        dow_field = services._cron_lines(self.cfg, self.reg["monitor"])[0].split()[4]
        self.assertEqual(dow_field, "*")

    def test_start_message_names_the_days(self):
        message = services._start_message(self.cfg, self.reg["calendar"])
        self.assertIn("Mon", message)
        self.assertIn("Fri", message)

    def test_lines_carry_their_own_marker(self):
        lines = services._cron_lines(self.cfg, self.reg["monitor"])
        self.assertTrue(all("# sc-agent-monitor" in line for line in lines))

    def test_command_uses_an_interactive_login_shell(self):
        """Cron and the resident spawn both need `-i` (interactive), not just
        `-l` (login) — Debian/Ubuntu's default ~/.bashrc returns immediately
        for a non-interactive shell, so a plain login shell never reaches the
        PATH-setting lines tool installers put there (Homebrew's `claude`
        going missing was the concrete case that surfaced this)."""
        line = services._cron_lines(self.cfg, self.reg["monitor"])[0]
        self.assertIn("/bin/bash -ilc", line)
        self.assertIn("source ~/.bashrc", line)

    def test_resident_shape_is_not_a_cron_backend_concern(self):
        with self.assertRaises(ValueError):
            services._cron_lines(self.cfg, self.reg["telegram"])


class TestCrontabSafety(unittest.TestCase):
    """`crontab -l` exits non-zero for "you have no crontab" *and* for real
    failures. Confusing the two means the next write wipes the user's jobs."""

    def setUp(self):
        self.cfg = helpers.config()

    def _crontab(self, returncode, stdout="", stderr=""):
        return mock.patch("runners.services.subprocess.run",
                          return_value=mock.MagicMock(returncode=returncode,
                                                      stdout=stdout, stderr=stderr))

    def test_no_crontab_for_user_reads_as_empty(self):
        with self._crontab(1, stderr="no crontab for moshi"):
            self.assertEqual(services._crontab_read(), "")

    def test_a_real_failure_raises_instead(self):
        with self._crontab(126, stderr="crontab: permission denied"):
            with self.assertRaises(services.CrontabUnreadable):
                services._crontab_read()

    def test_start_refuses_to_write_when_it_cannot_read(self):
        """The bug this guards: writing our lines over an unread table."""
        with mock.patch("runners.services._crontab_read",
                        side_effect=services.CrontabUnreadable("boom")), \
             mock.patch("runners.services._crontab_write") as write:
            result = services.start(self.cfg, "calendar")
        self.assertFalse(result.ok)
        self.assertFalse(write.called)              # the user's jobs survive

    def test_status_says_cannot_tell_rather_than_off(self):
        with mock.patch("runners.services._is_loaded_cron",
                        side_effect=services.CrontabUnreadable("boom")):
            result = services.status(self.cfg, "calendar")
        self.assertFalse(result.ok)
        self.assertIn("cannot tell", result.message)
        self.assertNotIn("OFF", result.message)


class TestCronQuoting(unittest.TestCase):
    """A path with a space silently disabled both scheduled bots, while
    `./sc-agent bot` went on reporting them as ON."""

    class _Cfg:
        def __init__(self, root, inner):
            self.project_root = Path(root)
            self.data_dir = Path(root) / "data"
            self._inner = inner

        def get(self, key):
            return self._inner.get(key)

    def test_a_path_with_spaces_is_quoted(self):
        cfg = helpers.config()
        spaced = self._Cfg("/mnt/d/My Work/agent-scalable", cfg)
        command = services._cron_command(spaced, services.registry(cfg)["calendar"])
        self.assertIn("'/mnt/d/My Work/agent-scalable'", command)
        self.assertNotIn("cd /mnt/d/My Work", command)

    def test_percent_is_escaped_for_cron(self):
        cfg = helpers.config()
        odd = self._Cfg("/tmp/100%done/agent", cfg)
        command = services._cron_command(odd, services.registry(cfg)["calendar"])
        self.assertNotIn("100%done", command)       # a bare % ends the command
        self.assertIn(r"100\%done", command)


class TestCronDispatch(unittest.TestCase):
    """start/stop/status routing on the (now the only) cron backend —
    subprocess mocked."""

    def setUp(self):
        self.cfg = helpers.config()

    def test_start_disabled_bot_is_refused(self):
        self.cfg._raw.setdefault("chat", {})["enabled"] = False
        result = services.start(self.cfg, "telegram")
        self.assertFalse(result.ok)
        self.assertIn("disabled", result.message.lower())

    def test_start_writes_a_crontab_line(self):
        with mock.patch("runners.services._crontab_read", return_value=""), \
             mock.patch("runners.services._crontab_write") as write, \
             mock.patch("runners.services._ensure_cron_running", return_value=""):
            result = services.start(self.cfg, "monitor")
        self.assertTrue(result.ok)
        written = write.call_args[0][0]
        self.assertIn("# sc-agent-monitor", written)

    def test_start_replaces_rather_than_duplicates(self):
        existing = "* * * * * old-command # sc-agent-monitor\n"
        with mock.patch("runners.services._crontab_read", return_value=existing), \
             mock.patch("runners.services._crontab_write") as write, \
             mock.patch("runners.services._ensure_cron_running", return_value=""):
            services.start(self.cfg, "monitor")
        written = write.call_args[0][0]
        self.assertEqual(written.count("# sc-agent-monitor"), 1)
        self.assertNotIn("old-command", written)

    def test_start_preserves_other_bots_lines(self):
        existing = "0 8 * * * something # sc-agent-calendar\n"
        with mock.patch("runners.services._crontab_read", return_value=existing), \
             mock.patch("runners.services._crontab_write") as write, \
             mock.patch("runners.services._ensure_cron_running", return_value=""):
            services.start(self.cfg, "monitor")
        written = write.call_args[0][0]
        self.assertIn("# sc-agent-calendar", written)
        self.assertIn("# sc-agent-monitor", written)

    def test_stop_removes_only_its_own_marker(self):
        existing = ("* * * * * a # sc-agent-monitor\n"
                    "0 8 * * * b # sc-agent-calendar\n")
        with mock.patch("runners.services._crontab_read", return_value=existing), \
             mock.patch("runners.services._crontab_write") as write:
            result = services.stop(self.cfg, "monitor")
        self.assertTrue(result.ok)
        written = write.call_args[0][0]
        self.assertNotIn("# sc-agent-monitor", written)
        self.assertIn("# sc-agent-calendar", written)

    def test_stop_when_not_in_crontab_is_a_noop_success(self):
        with mock.patch("runners.services._crontab_read", return_value=""):
            result = services.stop(self.cfg, "monitor")
        self.assertTrue(result.ok)
        self.assertIn("already off", result.message.lower())

    def test_status_reflects_marker_presence(self):
        with mock.patch("runners.services._crontab_read",
                        return_value="* * * * * x # sc-agent-monitor\n"):
            result = services.status(self.cfg, "monitor")
        self.assertIn("ON", result.message)


class TestEnsureCronRunning(unittest.TestCase):
    """Detection is portable (pgrep); the fix command is not, so it's only
    ever named when we're confident which platform we're on."""

    def test_running_process_means_no_warning(self):
        with mock.patch("runners.services.subprocess.run",
                        return_value=mock.MagicMock(returncode=0)):
            self.assertEqual(services._ensure_cron_running(), "")

    def test_missing_process_warns_with_a_platform_appropriate_hint(self):
        with mock.patch("runners.services.subprocess.run",
                        return_value=mock.MagicMock(returncode=1)), \
             mock.patch("runners.services.sys.platform", "linux"):
            warning = services._ensure_cron_running()
        self.assertIn("cron", warning.lower())
        self.assertIn("service cron start", warning)

    def test_missing_process_on_macos_mentions_launchd(self):
        with mock.patch("runners.services.subprocess.run",
                        return_value=mock.MagicMock(returncode=1)), \
             mock.patch("runners.services.sys.platform", "darwin"):
            warning = services._ensure_cron_running()
        self.assertIn("launchd", warning.lower())

    def test_missing_pgrep_fails_open_silently(self):
        with mock.patch("runners.services.subprocess.run", side_effect=OSError("no pgrep")):
            self.assertEqual(services._ensure_cron_running(), "")


class TestResidentSpawnCommand(unittest.TestCase):
    """The argv construction itself is pure string-building — worth testing on
    any platform, unlike the real process lifecycle in TestResident below."""

    def test_sources_bashrc_and_execs_in_place(self):
        cfg = helpers.config()
        spec = services.registry(cfg)["telegram"]
        with tempfile.TemporaryDirectory() as tmp, \
             mock.patch.dict(os.environ, {"SC_AGENT_DATA_DIR": tmp}), \
             mock.patch("runners.services.subprocess.Popen") as popen:
            popen.return_value = mock.MagicMock(pid=12345)
            services._start_resident(cfg, spec)
        argv = popen.call_args[0][0]
        self.assertEqual(argv[:2], ["/bin/bash", "-ilc"])
        self.assertIn("source ~/.bashrc", argv[2])
        self.assertIn("exec", argv[2])
        self.assertIn("chat", argv[2])  # telegram's spec.argv


@unittest.skipUnless(sys.platform in ("linux", "darwin"),
                     "resident bot mechanics (waitpid/WNOHANG, SIGTERM semantics, "
                     "detached process groups) assume a real POSIX process model — "
                     "verified by hand against a real Linux target separately.")
class TestResident(unittest.TestCase):
    def setUp(self):
        self.cfg = helpers.config()
        self.tmp = tempfile.TemporaryDirectory()
        self._env_patch = mock.patch.dict(os.environ, {"SC_AGENT_DATA_DIR": self.tmp.name})
        self._env_patch.start()
        self.spec = services.registry(self.cfg)["telegram"]

    def tearDown(self):
        self._env_patch.stop()
        self.tmp.cleanup()

    def test_pid_running_true_for_self(self):
        self.assertTrue(services._pid_running(os.getpid()))

    def test_pid_running_false_for_bogus_pid(self):
        self.assertFalse(services._pid_running(999999999))

    def test_is_alive_false_when_pidfile_absent(self):
        pid_path = services._pid_path(self.cfg, self.spec)
        self.assertFalse(services._is_alive(pid_path))

    def test_stop_with_no_pidfile_is_a_noop_success(self):
        result = services._stop_resident(self.cfg, self.spec)
        self.assertTrue(result.ok)
        self.assertIn("already off", result.message.lower())

    def test_start_stop_round_trip_with_a_harmless_process(self):
        """Bypass the real sc-agent invocation — spawn `sleep` directly so this
        test never touches real Telegram credentials or a real subprocess of
        the CLI itself. The real process must be spawned with the *unpatched*
        subprocess.Popen, before entering the patch context — patching
        services.subprocess.Popen patches the shared subprocess module, so a
        Popen call made from inside the same `with` block would hit the mock
        too and never actually spawn anything."""
        pid_path = services._pid_path(self.cfg, self.spec)
        import subprocess as sp
        real_proc = sp.Popen(["sleep", "5"], start_new_session=True,
                             stdout=sp.DEVNULL, stderr=sp.DEVNULL)
        with mock.patch("runners.services.subprocess.Popen", return_value=real_proc):
            result = services._start_resident(self.cfg, self.spec)
        self.assertTrue(result.ok)
        self.assertTrue(pid_path.exists())
        self.assertTrue(services._is_alive(pid_path))

        stop_result = services._stop_resident(self.cfg, self.spec)
        self.assertTrue(stop_result.ok)
        self.assertFalse(pid_path.exists())


if __name__ == "__main__":
    unittest.main()
