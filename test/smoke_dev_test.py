"""Exercise the background runner lifecycle without compiling or opening Qt."""
import os
from pathlib import Path
import signal
import subprocess
import tempfile
import time
import unittest


class SmokeDevTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        for path in ('src/jktt/qt.jank', 'test/jktt/gui_checks.jank', 'tools/jank-env.sh', 'devenv.nix'):
            file = self.root / path
            file.parent.mkdir(parents=True, exist_ok=True)
            file.touch()
        (self.root / 'test/echo_server.py').write_text(
            'import time\nprint(12345, flush=True)\ntime.sleep(60)\n')
        self.cli = self.root / 'run-smoke-dev'
        source = (Path(__file__).resolve().parents[1] / self.cli.name).read_text()
        self.cli.write_text(source.replace('IDLE = 15 * 60', 'IDLE = 2'))
        self.cli.chmod(0o755)
        build = self.root / 'build.sh'
        build.write_text('''#!/bin/sh
test "$JKTT_TEST_SERVER" = http://127.0.0.1:12345 || exit 1
cmd=$2
while true; do
  echo "worker $$ command $cmd"
  case $cmd in unit*|all*)
    if test -f fail-unit; then echo 'tests: 1 assertions: 1 passed / 1 failed'; else echo 'tests: 1 assertions: 1 passed / 0 failed'; fi;;
  esac
  case $cmd in run*|all*)
    if test -f fail; then echo 'assertions: 1 passed / 1 failed'; else echo 'assertions: 1 passed / 0 failed'; fi;;
  esac
  echo 'Enter: repeat | v: reload view | t: reload tests | q: quit'
  read -r cmd || exit 0
done
''')
        build.chmod(0o755)
        self.addCleanup(self.call, 'stop')

    def call(self, *args, expected=0):
        result = subprocess.run([self.cli, *args], capture_output=True, text=True, timeout=10)
        self.assertEqual(expected, result.returncode, result.stdout + result.stderr)
        return result.stdout.strip()

    def test_reuse_and_invalidation(self):
        self.assertEqual('stopped', self.call('status'))
        cold = self.call()
        self.assertIn('cold start', cold)
        self.assertIn('warm', self.call())
        (self.root / 'src/jktt/qt.jank').write_text('new view')
        (self.root / 'test/jktt/gui_checks.jank').write_text('new checks')
        self.assertIn(cold.splitlines()[0] + ' jktt.qt jktt.gui-checks jktt.qt-smoke-test', self.call())
        (self.root / 'src/header.hpp').touch()
        self.assertIn('cold start', self.call())
        self.assertIn('cold start', self.call('restart'))
        self.call('stop')
        self.assertEqual('stopped', self.call('status'))

    def test_shared_suites_and_reload_order(self):
        src = self.root / 'src/jktt/domain.jank'
        test = self.root / 'test/jktt/domain_test.jank'
        src.write_text('(defn example [] 1)')
        test.write_text('(deftest example (is true))')
        unit = self.call('unit')
        pid = unit.split()[1]
        self.assertIn('cold start', unit)
        self.assertNotIn('\nassertions:', unit)
        self.assertIn(f'worker {pid} command run', self.call())
        src.write_text('(defn example [] 2)')
        test.write_text('(deftest example (is (= 2 (example))))')
        self.assertIn(f'worker {pid} command all jktt.domain jktt.domain-test', self.call('all'))
        test.write_text('(deftest renamed (is true))')
        self.assertIn('cold start', self.call('unit'))

    def test_all_requires_both_summaries(self):
        for failure in ('fail-unit', 'fail'):
            marker = self.root / failure
            marker.touch()
            self.assertIn('1 failed', self.call('all', expected=1))
            marker.unlink()
            self.assertIn('cold start', self.call('all'))

    def test_failure_and_recovery(self):
        pid = int(self.call().split()[1])
        os.kill(pid, signal.SIGKILL)
        self.assertIn('cold start', self.call())
        (self.root / 'fail').touch()
        self.assertIn('1 failed', self.call(expected=1))
        (self.root / 'fail').unlink()
        self.assertIn('cold start', self.call())

    def test_idle_shutdown(self):
        self.call()
        time.sleep(2.5)
        self.assertEqual('stopped', self.call('status'))


if __name__ == '__main__':
    unittest.main()
