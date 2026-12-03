"""Opt-in packaged-JAR checks against a fresh disposable MySQL database only."""
import errno
import json
import os
from pathlib import Path
import pty
import secrets
import select
import signal
import socket
import subprocess
import time
import unittest
import urllib.error
import urllib.request

ROOT = Path(__file__).resolve().parent.parent
JAR = ROOT / 'backend/target/yasong-art-gallery.jar'


@unittest.skipUnless(os.environ.get('BOOTSTRAP_CLI_TESTS') == 'true', 'Requires a built JAR and fresh disposable MySQL')
class AdminBootstrapCliTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        import re
        url = os.environ.get('DB_URL', '')
        if not re.fullmatch(r'jdbc:mysql://127\.0\.0\.1:[0-9]+/(yasongmuseum_ci|yasong_bootstrap_test_[a-zA-Z0-9_]+)(\?.*)?', url):
            raise RuntimeError('Only a loopback disposable test database is allowed')
        if not JAR.is_file():
            raise RuntimeError('Build the JAR before running this check')
        home = os.environ.get('JAVA_HOME')
        cls.java = str(Path(home) / 'bin/java') if home else 'java'

    def interactive(self, answers):
        command = [self.java, '-Xmx256m', '-jar', str(JAR), '--bootstrap-admin']
        master, slave = pty.openpty()
        process = None
        output = bytearray()
        try:
            process = subprocess.Popen(command, stdin=slave, stdout=slave, stderr=slave, start_new_session=True)
            os.close(slave)
            slave = None
            prompts = ['아이디 (3~50자): ', '이메일: ', '이름: ',
                       '비밀번호 (12자 이상, UTF-8 72바이트 이하): ', '비밀번호 확인: ']
            index = 0
            deadline = time.monotonic() + 90
            while time.monotonic() < deadline:
                ready, _, _ = select.select([master], [], [], 0.1)
                if ready:
                    try:
                        chunk = os.read(master, 8192)
                    except OSError as error:
                        if error.errno != errno.EIO:
                            raise
                        break
                    if not chunk:
                        break
                    output.extend(chunk)
                    text = output.decode('utf-8', errors='replace')
                    if index < len(answers) and prompts[index] in text:
                        os.write(master, (answers[index] + '\n').encode())
                        index += 1
                elif process.poll() is not None:
                    break
            else:
                self.fail('Bootstrap command timed out')
            code = process.wait(timeout=5)
            text = output.decode('utf-8', errors='replace')
            for password in answers[3:]:
                self.assertNotIn(password, text, 'Password must never be echoed')
            return code, text
        finally:
            if process and process.poll() is None:
                os.killpg(process.pid, signal.SIGTERM)
                process.wait(timeout=5)
            os.close(master)
            if slave is not None:
                os.close(slave)

    def test_interactive_creation_confirmation_and_existing_admin_protection(self):
        username = 'bootstrap-test-cli-' + secrets.token_hex(4)
        password = 'disposable-' + secrets.token_urlsafe(20)
        fields = [username, username + '@example.test', 'Test owner']
        code, output = self.interactive(fields + [password, password + '-mismatch'])
        self.assertEqual(code, 1)
        self.assertIn('일치하지', output)
        code, output = self.interactive(fields + [password, password])
        self.assertEqual(code, 0, 'Interactive creation failed')
        self.assertIn('관리자 계정을 생성했습니다.', output)
        code, output = self.interactive([])
        self.assertEqual(code, 1)
        self.assertIn('이미 관리자가 존재합니다.', output)
        self.assertNotIn('아이디 (3~50자):', output)
        self.assertNotIn(password, output)

        # Normal startup preserves the account, and the real login endpoint accepts its hash.
        with socket.socket() as sock:
            sock.bind(('127.0.0.1', 0))
            port = sock.getsockname()[1]
        command = [self.java, '-Xmx256m', '-jar', str(JAR), '--spring.profiles.active=prod',
                   '--server.address=127.0.0.1', '--server.port=' + str(port)]
        process = subprocess.Popen(command, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True)
        try:
            body = json.dumps({'username': username, 'password': password}).encode()
            request = urllib.request.Request('http://127.0.0.1:' + str(port) + '/api/auth/login',
                data=body, headers={'Content-Type': 'application/json'})
            deadline = time.monotonic() + 180
            while time.monotonic() < deadline:
                if process.poll() is not None:
                    self.fail('Normal application exited before login')
                try:
                    with urllib.request.urlopen(request, timeout=5) as response:
                        result = json.load(response)
                    self.assertEqual(result['role'], 'ADMIN')
                    self.assertEqual(result['username'], username)
                    self.assertTrue(result['token'])
                    break
                except urllib.error.HTTPError as error:
                    error.close()
                    self.fail('The created account could not log in after normal startup')
                except (OSError, urllib.error.URLError):
                    time.sleep(0.2)
            else:
                self.fail('Normal application readiness timed out')
        finally:
            if process.poll() is None:
                os.killpg(process.pid, signal.SIGTERM)
                process.wait(timeout=30)

    def test_noninteractive_and_argument_input_are_rejected(self):
        for args in [[], ['--username=not-accepted']]:
            result = subprocess.run([self.java, '-jar', str(JAR), '--bootstrap-admin', *args],
                stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=30)
            self.assertEqual(result.returncode, 2)
            self.assertNotIn('관리자 계정을 생성했습니다.', result.stdout)
