"""shell_env.py — the shared PATH fix every headless subprocess.run/Popen call
to `claude` or `sc` routes through. Pure string-building, safe to test
directly on any platform; the actual PATH-correction behavior is what the
live WSL/cron verification in this session's other work confirmed."""

from __future__ import annotations

import unittest

import helpers  # noqa: F401 — sets up sys.path so scripts/ imports resolve

from core import shell_env


class TestConstants(unittest.TestCase):
    def test_covers_both_homebrew_prefixes_and_linuxbrew(self):
        # Apple Silicon macOS, Intel macOS (shared with Linuxbrew's own
        # historical default), and Linuxbrew's actual prefix — missing any
        # one of these is exactly the class of bug this module exists to
        # close (confirmed live: Homebrew-installed `claude` going missing).
        self.assertIn("/opt/homebrew/bin", shell_env.PATH_EXTRA_DIRS)
        self.assertIn("/usr/local/bin", shell_env.PATH_EXTRA_DIRS)
        self.assertIn("/home/linuxbrew/.linuxbrew/bin", shell_env.PATH_EXTRA_DIRS)

    def test_rc_source_prefix_includes_the_path_prefix(self):
        self.assertTrue(shell_env.RC_SOURCE_PREFIX.startswith(shell_env.PATH_PREFIX))
        self.assertIn("source ~/.bashrc", shell_env.RC_SOURCE_PREFIX)


class TestWrap(unittest.TestCase):
    def test_shape_is_bash_dash_ilc(self):
        argv = shell_env.wrap(["claude", "-p", "hi"])
        self.assertEqual(argv[:2], ["/bin/bash", "-ilc"])
        self.assertEqual(len(argv), 3)

    def test_execs_the_real_command_after_the_path_fix(self):
        inner = shell_env.wrap(["claude", "-p", "hi"])[2]
        self.assertTrue(inner.startswith(shell_env.RC_SOURCE_PREFIX + "exec "))
        self.assertIn("claude -p hi", inner)

    def test_arguments_with_spaces_or_quotes_survive_intact(self):
        argv = ["claude", "-p", "why sell Apple's stock?"]
        inner = shell_env.wrap(argv)[2]
        self.assertIn("why sell Apple", inner)
        # shlex.quote must have escaped the embedded apostrophe, not left it
        # to break out of the surrounding shell quoting.
        self.assertNotIn("Apple's stock?'", inner)  # would be unterminated

    def test_non_string_arguments_are_stringified(self):
        argv = shell_env.wrap(["echo", 123])
        self.assertIn("123", argv[2])


if __name__ == "__main__":
    unittest.main()
