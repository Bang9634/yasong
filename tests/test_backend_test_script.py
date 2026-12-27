"""Check scripts/test-backend.sh with fake Docker and Maven; no container or Java is started."""
import json
import os
from pathlib import Path
import shutil
import signal
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parent.parent

FAKE_DOCKER = '''#!/usr/bin/env python3
import json, os, sys
log = os.environ['FAKE_LOG']
with open(log, 'a') as handle:
    handle.write(json.dumps(['docker'] + sys.argv[1:]) + '\\n')
command = sys.argv[1]
if command == 'info' and os.environ.get('FAKE_DOCKER_DOWN'):
    sys.exit(1)
if command == 'run':
    print('fake-container-id')
elif command == 'port':
    print('127.0.0.1:' + os.environ.get('FAKE_PORT', '45678'))
elif command == 'inspect':
    print('true')
'''

FAKE_MVNW = '''#!/usr/bin/env python3
import json, os, sys
names = ['SPRING_PROFILES_ACTIVE', 'DB_URL', 'DB_USERNAME', 'DB_PASSWORD', 'JWT_SECRET', 'FILE_UPLOAD_DIR',
         'BOOTSTRAP_INTEGRATION_TESTS', 'AUTH_INTEGRATION_TESTS', 'FILE_INTEGRATION_TESTS',
         'SPRING_CONFIG_ADDITIONAL_LOCATION', 'SPRING_DATASOURCE_URL',
         'JAVA_TOOL_OPTIONS', 'JDK_JAVA_OPTIONS', '_JAVA_OPTIONS', 'MAVEN_OPTS', 'MAVEN_ARGS']
with open(os.environ['FAKE_LOG'], 'a') as handle:
    handle.write(json.dumps(['mvnw', os.getcwd()] + sys.argv[1:] + [{n: os.environ.get(n) for n in names}]) + '\\n')
if os.environ.get('FAKE_MVN_PIDS'):
    import subprocess, time
    forked = subprocess.Popen(['sleep', '60'])  # stands in for a forked test JVM
    with open(os.environ['FAKE_MVN_PIDS'], 'w') as handle:
        handle.write('%d %d' % (os.getpid(), forked.pid))
    time.sleep(60)
sys.exit(int(os.environ.get('FAKE_MVN_STATUS', '0')))
'''


def is_running(pid):
    """True while pid exists and is not a zombie (an unreaped orphan counts as stopped)."""
    try:
        os.kill(pid, 0)
    except ProcessLookupError:
        return False
    stat = Path(f'/proc/{pid}/stat')
    if stat.exists():
        try:
            state = stat.read_text().rsplit(')', 1)[1].split()[0]
        except (OSError, IndexError):
            return False
    else:
        state = subprocess.run(['ps', '-o', 'stat=', '-p', str(pid)], capture_output=True, text=True).stdout.strip()
    return bool(state) and not state.startswith('Z')


class BackendTestScriptTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory(prefix='yasong test-backend ')
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        (self.root / 'scripts').mkdir()
        shutil.copy(ROOT / 'scripts/test-backend.sh', self.root / 'scripts/test-backend.sh')
        (self.root / 'backend').mkdir()
        mvnw = self.root / 'backend/mvnw'
        mvnw.write_text(FAKE_MVNW)
        mvnw.chmod(0o755)
        self.bin = self.root / 'bin'
        self.bin.mkdir()
        docker = self.bin / 'docker'
        docker.write_text(FAKE_DOCKER)
        docker.chmod(0o755)
        self.log = self.root / 'calls.log'

    def script_env(self, docker=True, **env_overrides):
        env = dict(os.environ, FAKE_LOG=str(self.log), TMPDIR=str(self.root))
        if docker:
            env['PATH'] = str(self.bin) + os.pathsep + env.get('PATH', '')
        else:
            # Only the tools the script needs before its Docker check, so no real docker is found.
            minimal = self.root / 'minimal-bin'
            minimal.mkdir(exist_ok=True)
            for tool in ['dirname']:
                (minimal / tool).symlink_to(shutil.which(tool))
            env['PATH'] = str(minimal)
        env.update(env_overrides)
        return env

    def run_script(self, *args, docker=True, **env_overrides):
        env = self.script_env(docker, **env_overrides)
        return subprocess.run([shutil.which('bash'), str(self.root / 'scripts/test-backend.sh'), *args],
                              env=env, capture_output=True, text=True, timeout=60)

    def calls(self):
        if not self.log.exists():
            return []
        return [json.loads(line) for line in self.log.read_text().splitlines()]

    def docker_calls(self, command):
        return [c for c in self.calls() if c[0] == 'docker' and c[1] == command]

    def maven_call(self):
        calls = [c for c in self.calls() if c[0] == 'mvnw']
        self.assertEqual(len(calls), 1)
        return calls[0]

    def test_runs_maven_with_ci_environment_against_its_own_container(self):
        process = self.run_script('-Dtest=SomeTest', DB_URL='jdbc:mysql://dev.example.invalid/yasongmuseum',
                                  DB_PASSWORD='caller-value', SPRING_PROFILES_ACTIVE='local',
                                  SPRING_CONFIG_ADDITIONAL_LOCATION='file:/elsewhere.properties',
                                  SPRING_DATASOURCE_URL='jdbc:mysql://dev.example.invalid/other')
        self.assertEqual(process.returncode, 0, process.stderr)
        call = self.maven_call()
        self.assertEqual(Path(call[1]).resolve(), (self.root / 'backend').resolve())
        self.assertEqual(call[2:-1], ['-B', 'test', '-Dtest=SomeTest'])
        env = call[-1]
        self.assertEqual(env['SPRING_PROFILES_ACTIVE'], 'prod')
        self.assertTrue(env['DB_URL'].startswith('jdbc:mysql://127.0.0.1:45678/yasongmuseum_ci?'))
        self.assertEqual(env['DB_USERNAME'], 'ci')
        self.assertNotEqual(env['DB_PASSWORD'], 'caller-value')
        self.assertIsNone(env['SPRING_CONFIG_ADDITIONAL_LOCATION'])
        self.assertIsNone(env['SPRING_DATASOURCE_URL'])
        self.assertGreaterEqual(len(env['JWT_SECRET']), 44)
        for flag in ['BOOTSTRAP_INTEGRATION_TESTS', 'AUTH_INTEGRATION_TESTS', 'FILE_INTEGRATION_TESTS']:
            self.assertEqual(env[flag], 'true')
        self.assertFalse(Path(env['FILE_UPLOAD_DIR']).exists(), 'temporary upload directory must be removed')

        run = self.docker_calls('run')[0]
        self.assertIn('127.0.0.1::3306', run)
        self.assertEqual(run[-1], 'mysql:8.4')
        name = run[run.index('--name') + 1]
        self.assertTrue(name.startswith('yasong-test-db-'))
        self.assertEqual(self.docker_calls('rm'), [['docker', 'rm', '-f', '-v', name]])

    def test_caller_db_name_and_user_do_not_break_or_change_the_run(self):
        process = self.run_script(DB_NAME='caller_db', DB_USER='caller_user')
        self.assertEqual(process.returncode, 0, process.stderr)
        env = self.maven_call()[-1]
        self.assertIn('/yasongmuseum_ci?', env['DB_URL'])
        self.assertEqual(env['DB_USERNAME'], 'ci')
        run = self.docker_calls('run')[0]
        self.assertIn('MYSQL_DATABASE=yasongmuseum_ci', run)
        self.assertIn('MYSQL_USER=ci', run)

    def test_jvm_and_maven_option_variables_do_not_reach_maven(self):
        injected = '-Dspring.datasource.url=jdbc:mysql://dev.example.invalid/x'
        process = self.run_script(JAVA_TOOL_OPTIONS=injected, JDK_JAVA_OPTIONS=injected, _JAVA_OPTIONS=injected,
                                  MAVEN_OPTS=injected, MAVEN_ARGS=injected)
        self.assertEqual(process.returncode, 0, process.stderr)
        env = self.maven_call()[-1]
        for name in ['JAVA_TOOL_OPTIONS', 'JDK_JAVA_OPTIONS', '_JAVA_OPTIONS', 'MAVEN_OPTS', 'MAVEN_ARGS']:
            self.assertIsNone(env[name], name)

    def test_refuses_maven_config_files_that_redirect_database(self):
        mvn = self.root / 'backend/.mvn'
        mvn.mkdir()
        for name in ['jvm.config', 'maven.config']:
            with self.subTest(name=name):
                (mvn / name).write_text('-Dspring.datasource.url=jdbc:mysql://dev.example.invalid/x\n')
                process = self.run_script()
                self.assertEqual(process.returncode, 2)
                self.assertIn(name, process.stderr)
                (mvn / name).write_text('-Xmx1g\n')
        self.assertEqual(self.docker_calls('run'), [])
        self.assertEqual(self.run_script().returncode, 0, 'harmless config files are allowed')

    def test_sigterm_stops_maven_and_removes_container(self):
        pids_file = self.root / 'maven.pids'
        env = self.script_env(FAKE_MVN_PIDS=str(pids_file))
        process = subprocess.Popen([shutil.which('bash'), str(self.root / 'scripts/test-backend.sh')], env=env,
                                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        try:
            for _ in range(200):
                if pids_file.exists() and pids_file.read_text():
                    break
                process.poll()
                self.assertIsNone(process.returncode, 'script exited before Maven started')
                subprocess.run(['sleep', '0.05'])
            maven_pid, forked_pid = map(int, pids_file.read_text().split())
            process.send_signal(signal.SIGTERM)
            self.assertEqual(process.wait(timeout=20), 143)
        finally:
            if process.poll() is None:
                process.kill()
        for pid in [maven_pid, forked_pid]:
            for _ in range(100):
                if not is_running(pid):
                    break
                subprocess.run(['sleep', '0.05'])
            else:
                os.kill(pid, signal.SIGKILL)
                self.fail(f'process {pid} still running after SIGTERM')
        self.assertEqual(len(self.docker_calls('rm')), 1)

    def test_container_is_removed_and_status_kept_when_tests_fail(self):
        process = self.run_script(FAKE_MVN_STATUS='3')
        self.assertEqual(process.returncode, 3)
        self.assertEqual(len(self.docker_calls('rm')), 1)

    def test_keep_db_leaves_container_and_explicit_port_is_used(self):
        process = self.run_script('--keep-db', '--port', '33999', FAKE_PORT='33999')
        self.assertEqual(process.returncode, 0, process.stderr)
        self.assertIn('127.0.0.1:33999:3306', self.docker_calls('run')[0])
        self.assertEqual(self.docker_calls('rm'), [])
        self.assertIn('docker rm -f -v yasong-test-db-', process.stderr)

    def test_refuses_arguments_that_redirect_database_or_configuration(self):
        for arg in ['-Dspring.datasource.url=jdbc:mysql://dev.example.invalid/x', '-Dspring.profiles.active=local',
                    '-Dspring.config.additional-location=file:/x', '-DDB_URL=x', '-DargLine=-Dx=y',
                    '-Djwt.secret=x']:
            with self.subTest(arg=arg):
                process = self.run_script(arg)
                self.assertEqual(process.returncode, 2)
                self.assertIn('refusing', process.stderr)
        self.assertEqual(self.calls(), [], 'nothing may start before arguments are checked')

    def test_invalid_port_is_rejected(self):
        for value in ['abc', '0', '70000']:
            with self.subTest(value=value):
                self.assertEqual(self.run_script('--port', value).returncode, 2)
        self.assertEqual(self.calls(), [])

    def test_missing_docker_gives_clear_message(self):
        process = self.run_script(docker=False)
        self.assertEqual(process.returncode, 3)
        self.assertIn('Docker is required', process.stderr)

    def test_unreachable_docker_daemon_gives_clear_message(self):
        process = self.run_script(FAKE_DOCKER_DOWN='1')
        self.assertEqual(process.returncode, 3)
        self.assertIn('daemon is not reachable', process.stderr)
        self.assertEqual(self.docker_calls('run'), [])


if __name__ == '__main__':
    unittest.main()
