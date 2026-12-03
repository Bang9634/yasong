"""Exercise the bootstrap helper with a fake systemd, never a real server or DB."""
import errno
import json
import os
from pathlib import Path
import pty
import select
import subprocess
import sys
import tempfile
import time
import unittest
import zipfile

ROOT = Path(__file__).resolve().parent.parent
SCRIPT = ROOT / 'deployment/bootstrap-admin.sh'


class AdminBootstrapHelperTest(unittest.TestCase):
    def run_helper(self, args=(), terminal=True, platform='Linux', supported=True, obsolete=False):
        with tempfile.TemporaryDirectory() as directory:
            temp = Path(directory)
            tools = temp / 'bin'
            tools.mkdir()
            jar = temp / 'app.jar'
            with zipfile.ZipFile(jar, 'w') as archive:
                if supported:
                    archive.writestr('BOOT-INF/classes/com/bang9634/yasongmuseum/user/bootstrap/AdminBootstrapCommand.class', b'test')
                if obsolete:
                    archive.writestr('BOOT-INF/classes/com/bang9634/yasongmuseum/user/config/InitialDataLoader.class', b'test')
            commands = {
                'uname': '#!/bin/sh\nprintf "%s\\n" "$TEST_PLATFORM"\n',
                'sudo': '#!/bin/sh\nexec "$@"\n',
                'systemd-run': '#!/usr/bin/env python3\nimport json, os, pathlib, sys\npathlib.Path(os.environ["TEST_ARGUMENTS"]).write_text(json.dumps(sys.argv[1:]))\n',
                'python3': '#!/bin/sh\nif [ "$1" = "-" ]; then\n exec "$TEST_PYTHON" - "$TEST_JAR"\nfi\nexec "$TEST_PYTHON" "$@"\n',
            }
            for name, source in commands.items():
                file = tools / name
                file.write_text(source)
                file.chmod(0o755)
            capture = temp / 'arguments.json'
            env = dict(os.environ, PATH=str(tools) + os.pathsep + os.environ['PATH'],
                       TEST_PLATFORM=platform, TEST_ARGUMENTS=str(capture), TEST_JAR=str(jar), TEST_PYTHON=sys.executable)
            command = ['bash', str(SCRIPT), *args]
            if terminal:
                master, slave = pty.openpty()
                try:
                    process = subprocess.Popen(command, stdin=slave, stdout=slave, stderr=slave, env=env)
                    os.close(slave)
                    slave = None
                    output = bytearray()
                    deadline = time.monotonic() + 10
                    while time.monotonic() < deadline:
                        ready, _, _ = select.select([master], [], [], 0.1)
                        if ready:
                            try:
                                chunk = os.read(master, 4096)
                            except OSError as error:
                                if error.errno != errno.EIO:
                                    raise
                                break
                            if not chunk:
                                break
                            output.extend(chunk)
                        elif process.poll() is not None:
                            break
                    code = process.wait(timeout=2)
                    output = output.decode()
                finally:
                    os.close(master)
                    if slave is not None:
                        os.close(slave)
            else:
                result = subprocess.run(command, env=env, text=True, capture_output=True, timeout=10)
                code, output = result.returncode, result.stdout + result.stderr
            return code, output, json.loads(capture.read_text()) if capture.exists() else None

    def test_systemd_reads_existing_environment_and_uses_a_tty_as_the_app_user(self):
        code, output, args = self.run_helper()
        self.assertEqual(code, 0, output)
        for value in ['--pty', '--wait', '--collect', '--uid=yasong-art-gallery',
                      '--gid=yasong-art-gallery', '--property=EnvironmentFile=/home/yasong-art-gallery/.env',
                      '--property=NoNewPrivileges=yes', '--property=LimitCORE=0']:
            self.assertIn(value, args)
        self.assertEqual(args[-3:], ['-jar', '/home/yasong-art-gallery/yasong-art-gallery.jar', '--bootstrap-admin'])
        self.assertNotIn('--scope', args)
        self.assertNotIn('DB_PASSWORD=', ' '.join(args))

    def test_redirected_input_is_rejected_before_systemd_runs(self):
        code, output, args = self.run_helper(terminal=False)
        self.assertEqual(code, 2)
        self.assertIn('interactive terminal', output)
        self.assertIsNone(args)

    def test_unsupported_or_stale_jar_cannot_fall_back_to_normal_startup(self):
        for settings in [{'supported': False}, {'obsolete': True}]:
            code, output, args = self.run_helper(**settings)
            self.assertEqual(code, 2)
            self.assertIn('matching JAR', output)
            self.assertIsNone(args)

    def test_account_arguments_and_other_platforms_are_rejected(self):
        code, output, args = self.run_helper(args=['--password=disposable-test-only'])
        self.assertEqual(code, 2)
        self.assertNotIn('disposable-test-only', output)
        self.assertIsNone(args)
        code, output, args = self.run_helper(platform='Darwin')
        self.assertEqual(code, 2)
        self.assertIn('Ubuntu/systemd', output)
        self.assertIsNone(args)


if __name__ == '__main__':
    unittest.main()
