"""Exercise deployment/backup.sh and restore.sh with fake MySQL client commands.

No real database or server is touched: mysqldump/mysql are replaced on PATH and record their
arguments. gzip, tar, sha256sum and flock are the real GNU tools, so run on Linux as CI does.
"""
import fcntl
import json
import os
from pathlib import Path
import stat
import subprocess
import sys
import tempfile
import time
import unittest

ROOT = Path(__file__).resolve().parent.parent
BACKUP = ROOT / "deployment/backup.sh"
RESTORE = ROOT / "deployment/restore.sh"
RELEASE = "b" * 40

FAKE_MYSQLDUMP = r'''#!/usr/bin/env python3
import json, os, pathlib, sys
base = pathlib.Path(os.environ["FAKE_BASE"])
with (base / "calls.jsonl").open("a") as log:
    log.write(json.dumps(["mysqldump", *sys.argv[1:]]) + "\n")
sys.stdout.write("-- MySQL dump (test)\nCREATE TABLE notices (id INT);\nINSERT INTO notices VALUES (1),(2);\n")
if (base / "fail-dump").exists():
    sys.exit(2)
sys.stdout.write("-- Dump completed on 2026-01-01  0:00:00\n")
'''

FAKE_MYSQL = r'''#!/usr/bin/env python3
import json, os, pathlib, sys
base = pathlib.Path(os.environ["FAKE_BASE"])
args = sys.argv[1:]
with (base / "calls.jsonl").open("a") as log:
    log.write(json.dumps(["mysql", *args]) + "\n")
if "-e" not in args:
    (base / "loaded.sql").write_bytes(sys.stdin.buffer.read())
    sys.exit(1 if (base / "fail-load").exists() else 0)
query = args[args.index("-e") + 1]
if "DEFAULT_CHARACTER_SET_NAME" in query:
    print("utf8mb4\tutf8mb4_unicode_ci")
elif query.startswith("SELECT (SELECT COUNT(*) FROM information_schema.SCHEMATA"):
    print(os.environ.get("FAKE_TARGET_STATE", "0\t0"))
elif query.startswith("CREATE DATABASE"):
    pass
elif "flyway_schema_history" in query:
    print("15")
elif "SELECT TABLE_NAME" in query:
    print("notices\nusers")
elif "UNION ALL" in query:
    print("notices\t2\nusers\t1")
else:
    sys.exit("unexpected query: " + query)
'''


@unittest.skipUnless(sys.platform.startswith("linux"), "backup scripts target Ubuntu (GNU tools, flock)")
class BackupRestoreTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.base = Path(self.temp.name)
        self.bin = self.base / "bin"
        self.bin.mkdir()
        for name, source in {"mysqldump": FAKE_MYSQLDUMP, "mysql": FAKE_MYSQL}.items():
            (self.bin / name).write_text(source)
            (self.bin / name).chmod(0o755)
        self.uploads = self.base / "app/uploads"
        (self.uploads / "images/notices").mkdir(parents=True)
        (self.uploads / "images/notices/a.png").write_bytes(b"png-a")
        (self.uploads / "images/b.jpg").write_bytes(b"jpg-b")
        # Non-public directories under the upload root must be included as well.
        (self.uploads / "private/attachments").mkdir(parents=True)
        (self.uploads / "private/attachments/c.pdf").write_bytes(b"pdf-c")
        release_dir = self.base / f"app/releases/{RELEASE}"
        release_dir.mkdir(parents=True)
        (release_dir / "yasong-art-gallery.jar").write_bytes(b"jar")
        (self.base / "app/yasong-art-gallery.jar").symlink_to(release_dir / "yasong-art-gallery.jar")
        self.option_file = self.base / "backup-mysql.cnf"
        self.option_file.write_text("[client]\nuser=test\npassword=disposable-test-only\n")
        self.option_file.chmod(0o600)
        self.backups = self.base / "backups"
        self.env = dict(os.environ, PATH=str(self.bin) + os.pathsep + os.environ["PATH"],
                        FAKE_BASE=str(self.base), BACKUP_ROOT=str(self.backups),
                        BACKUP_MYSQL_DEFAULTS_FILE=str(self.option_file), BACKUP_DB_NAME="gallery",
                        BACKUP_UPLOAD_DIR=str(self.uploads),
                        BACKUP_APP_JAR=str(self.base / "app/yasong-art-gallery.jar"),
                        RESTORE_MYSQL_DEFAULTS_FILE=str(self.option_file),
                        RESTORE_ROOT=str(self.base / "restore"), LIVE_UPLOAD_DIR=str(self.uploads))

    def tearDown(self):
        self.temp.cleanup()

    def run_script(self, script, *args, **env):
        return subprocess.run(["bash", str(script), *args], env=dict(self.env, **env),
                              capture_output=True, text=True, timeout=30)

    def calls(self):
        path = self.base / "calls.jsonl"
        if not path.exists():
            return []
        return [json.loads(line) for line in path.read_text().splitlines()]

    def complete_backups(self):
        if not self.backups.exists():
            return []
        return sorted(p for p in self.backups.iterdir() if p.is_dir() and not p.name.startswith("."))

    def backup(self, **env):
        result = self.run_script(BACKUP, **env)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        backups = self.complete_backups()
        self.assertTrue(backups)
        (self.base / "calls.jsonl").unlink(missing_ok=True)
        time.sleep(1.1)  # backup directories are named by the second
        return backups[-1]

    # --- backup ---------------------------------------------------------------------------------

    def test_backup_writes_private_checksummed_dump_archive_and_manifest(self):
        result = self.run_script(BACKUP)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        [backup] = self.complete_backups()
        self.assertEqual(stat.S_IMODE(self.backups.stat().st_mode), 0o700)
        self.assertEqual(stat.S_IMODE(backup.stat().st_mode), 0o700)
        names = sorted(p.name for p in backup.iterdir())
        self.assertEqual(names, ["SHA256SUMS", "database.sql.gz", "manifest.txt", "uploads.tar.gz"])
        for file in backup.iterdir():
            self.assertEqual(stat.S_IMODE(file.stat().st_mode), 0o600, file.name)
        check = subprocess.run(["sha256sum", "--check", "--strict", "SHA256SUMS"], cwd=backup,
                               capture_output=True, text=True)
        self.assertEqual(check.returncode, 0, check.stdout + check.stderr)
        manifest = dict(line.split("=", 1) for line in (backup / "manifest.txt").read_text().splitlines())
        self.assertEqual(manifest["db_name"], "gallery")
        self.assertEqual(manifest["upload_files"], "3")
        self.assertEqual(manifest["release_id"], RELEASE)
        self.assertEqual(manifest["encryption"], "none")
        self.assertEqual(manifest["flyway_version"], "15")
        listing = subprocess.run(["tar", "-tzf", str(backup / "uploads.tar.gz")],
                                 capture_output=True, text=True, check=True).stdout
        self.assertIn("./private/attachments/c.pdf", listing)
        [dump] = [call for call in self.calls() if call[0] == "mysqldump"]
        self.assertEqual(dump[1], f"--defaults-extra-file={self.option_file}")
        for option in ["--single-transaction", "--routines", "--triggers"]:
            self.assertIn(option, dump)
        self.assertEqual(dump[-1], "gallery")
        self.assertNotIn("--databases", dump)
        for call in self.calls():
            self.assertNotIn("disposable-test-only", " ".join(call))
            self.assertFalse(any(arg.startswith(("-p", "--password")) for arg in call), call)

    def test_file_created_during_backup_keeps_manifest_count_equal_to_archive(self):
        # A find wrapper creates an upload right after the first scan of the upload root, standing
        # in for a user upload that lands while the backup is running.
        real_find = subprocess.run(["sh", "-c", "command -v find"], capture_output=True, text=True,
                                   check=True).stdout.strip()
        (self.bin / "find").write_text(f"""#!/bin/sh
"{real_find}" "$@"
status=$?
if [ "$(pwd -P)" = "{self.uploads.resolve()}" ] && [ ! -e "$FAKE_BASE/late-added" ]; then
    : > "$FAKE_BASE/late-added"
    printf late > "{self.uploads}/images/late.png"
fi
exit $status
""")
        (self.bin / "find").chmod(0o755)
        result = self.run_script(BACKUP)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertTrue((self.base / "late-added").exists())
        [backup] = self.complete_backups()
        manifest = dict(line.split("=", 1) for line in (backup / "manifest.txt").read_text().splitlines())
        self.assertEqual(int(manifest["upload_files"]), len(self.archived_regular_files(backup)))
        (self.bin / "find").unlink()
        result = self.run_script(RESTORE, str(backup))
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("Restore verification passed.", result.stdout)

    def archived_regular_files(self, backup):
        members = subprocess.run(["tar", "-tvzf", str(backup / "uploads.tar.gz")],
                                 capture_output=True, text=True, check=True).stdout.splitlines()
        return [line for line in members if line.startswith("-")]

    def test_file_removed_after_scan_is_skipped_with_warning_and_backup_succeeds(self):
        # A tar wrapper deletes a scanned file just before archiving, as the application's cleanup
        # job may do at any time.
        real_tar = subprocess.run(["sh", "-c", "command -v tar"], capture_output=True, text=True,
                                  check=True).stdout.strip()
        victim = self.uploads / "images/b.jpg"
        (self.bin / "tar").write_text(f"""#!/bin/sh
case " $* " in *" --create "*) rm -f "{victim}" ;; esac
exec "{real_tar}" "$@"
""")
        (self.bin / "tar").chmod(0o755)
        result = self.run_script(BACKUP)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("1 upload file(s) were removed while the backup ran", result.stderr)
        self.assertFalse(victim.exists())
        [backup] = self.complete_backups()
        manifest = dict(line.split("=", 1) for line in (backup / "manifest.txt").read_text().splitlines())
        archived = self.archived_regular_files(backup)
        self.assertEqual(manifest["upload_files"], "2")
        self.assertEqual(manifest["upload_files_vanished"], "1")
        self.assertEqual(int(manifest["upload_files"]), len(archived))
        self.assertFalse(any(line.endswith("./images/b.jpg") for line in archived))
        (self.bin / "tar").unlink()
        result = self.run_script(RESTORE, str(backup))
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("Upload files: 2 restored, 2 in manifest", result.stdout)

    def test_unreadable_upload_file_still_fails_the_backup(self):
        if os.geteuid() == 0:
            self.skipTest("root can read files regardless of mode")
        old = self.backup()
        unreadable = self.uploads / "images/notices/a.png"
        unreadable.chmod(0)
        try:
            result = self.run_script(BACKUP)
        finally:
            unreadable.chmod(0o644)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Permission denied", result.stderr)
        self.assertIn("archiving the upload directory failed", result.stderr)
        self.assertEqual(self.complete_backups(), [old])

    def test_hard_linked_uploads_are_counted_and_restored_as_files(self):
        os.link(self.uploads / "images/b.jpg", self.uploads / "images/b-copy.jpg")
        backup = self.backup()
        manifest = dict(line.split("=", 1) for line in (backup / "manifest.txt").read_text().splitlines())
        self.assertEqual(manifest["upload_files"], "4")
        self.assertEqual(len(self.archived_regular_files(backup)), 4)
        result = self.run_script(RESTORE, str(backup))
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("Upload files: 4 restored, 4 in manifest", result.stdout)
        target = self.base / "restore" / backup.name / "uploads"
        self.assertEqual((target / "images/b-copy.jpg").read_bytes(), b"jpg-b")

    def test_readable_option_file_is_rejected_before_connecting(self):
        self.option_file.chmod(0o644)
        result = self.run_script(BACKUP)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("mode 600", result.stderr)
        self.assertEqual(self.calls(), [])
        self.assertEqual(self.complete_backups(), [])

    def test_invalid_settings_and_arguments_are_rejected(self):
        for env, args in [({"BACKUP_KEEP": "0"}, ()), ({"BACKUP_KEEP": "two"}, ()),
                          ({"BACKUP_DB_NAME": "gallery;drop"}, ()), ({"BACKUP_DB_NAME": ""}, ()),
                          ({"BACKUP_UPLOAD_DIR": "relative/uploads"}, ()), ({}, ("--now",))]:
            result = self.run_script(BACKUP, *args, **env)
            self.assertNotEqual(result.returncode, 0, (env, args))
        self.assertEqual(self.calls(), [])
        self.assertEqual(self.complete_backups(), [])

    def test_backup_root_inside_upload_directory_is_rejected(self):
        result = self.run_script(BACKUP, BACKUP_ROOT=str(self.uploads / "backups"))
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("inside the upload directory", result.stderr)
        self.assertEqual(self.calls(), [])

    def test_failed_dump_keeps_no_partial_backup_and_prunes_nothing(self):
        old = self.backup()
        (self.base / "fail-dump").touch()
        result = self.run_script(BACKUP, BACKUP_KEEP="1")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("mysqldump failed", result.stderr)
        self.assertEqual(self.complete_backups(), [old])
        self.assertEqual([p.name for p in self.backups.iterdir() if p.name.startswith(".incomplete")], [])

    def test_retention_keeps_newest_complete_backups_only(self):
        self.backups.mkdir(mode=0o700)
        for name in ["20200101T000000Z", "20200102T000000Z", "20200103T000000Z"]:
            (self.backups / name).mkdir()
            (self.backups / name / "SHA256SUMS").write_text("")
        (self.backups / "operator-notes").mkdir()
        (self.backups / "20200104T000000Z").mkdir()  # no SHA256SUMS: not a complete backup
        result = self.run_script(BACKUP, BACKUP_KEEP="2")
        self.assertEqual(result.returncode, 0, result.stderr)
        remaining = sorted(p.name for p in self.backups.iterdir() if not p.name.startswith("."))
        self.assertEqual(len(remaining), 4, remaining)
        self.assertIn("20200103T000000Z", remaining)
        self.assertIn("operator-notes", remaining)
        self.assertIn("20200104T000000Z", remaining)
        self.assertNotIn("20200101T000000Z", remaining)
        self.assertNotIn("20200102T000000Z", remaining)

    def test_concurrent_backup_is_rejected(self):
        self.backups.mkdir(mode=0o700)
        with (self.backups / ".backup.lock").open("w") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            result = self.run_script(BACKUP)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.calls(), [])

    def test_offsite_hook_receives_backup_and_its_failure_is_reported(self):
        hook = self.base / "hook.sh"
        hook.write_text('#!/bin/sh\nprintf "%s" "$1" > "$FAKE_BASE/hook-arg"\nexit "${HOOK_EXIT:-0}"\n')
        hook.chmod(0o755)
        result = self.run_script(BACKUP, BACKUP_OFFSITE_HOOK=str(hook))
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual((self.base / "hook-arg").read_text(), str(self.complete_backups()[-1]))
        time.sleep(1.1)  # backup directories are named by the second
        result = self.run_script(BACKUP, BACKUP_OFFSITE_HOOK=str(hook), HOOK_EXIT="4")
        self.assertEqual(result.returncode, 3)
        self.assertIn("Off-host copy hook failed", result.stderr)

    # --- restore --------------------------------------------------------------------------------

    def restore_calls(self, kind):
        return [call for call in self.calls() if call[0] == "mysql" and
                (("-e" in call and call[call.index("-e") + 1].startswith(kind)) or (kind == "load" and "-e" not in call))]

    def test_restore_defaults_to_rehearsal_targets_and_verifies_counts(self):
        backup = self.backup()
        result = self.run_script(RESTORE, str(backup))
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        [create] = self.restore_calls("CREATE DATABASE")
        self.assertIn("CREATE DATABASE `gallery_restore`", " ".join(create))
        [load] = self.restore_calls("load")
        self.assertEqual(load[-1], "gallery_restore")
        self.assertIn(b"INSERT INTO notices", (self.base / "loaded.sql").read_bytes())
        target = self.base / "restore" / backup.name / "uploads"
        self.assertEqual((target / "private/attachments/c.pdf").read_bytes(), b"pdf-c")
        self.assertIn("notices", result.stdout)
        self.assertIn("Upload files: 3 restored, 3 in manifest", result.stdout)
        self.assertIn("Restore verification passed.", result.stdout)
        self.assertEqual((self.uploads / "images/b.jpg").read_bytes(), b"jpg-b")

    def test_live_database_target_is_refused_without_explicit_flag(self):
        backup = self.backup()
        for name in ["gallery", "GALLERY"]:
            result = self.run_script(RESTORE, "--target-db", name, str(backup))
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("Refusing live target", result.stderr)
        result = self.run_script(RESTORE, "--target-db", "other", str(backup), LIVE_DB_NAME="other")
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.restore_calls("CREATE DATABASE") + self.restore_calls("load"), [])
        result = self.run_script(RESTORE, "--target-db", "gallery", "--i-understand-live-target", str(backup))
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_live_upload_directory_target_is_refused(self):
        backup = self.backup()
        for target in [self.uploads, self.uploads / "restored", self.uploads.parent]:
            result = self.run_script(RESTORE, "--target-upload-dir", str(target), str(backup))
            self.assertNotEqual(result.returncode, 0, target)
            self.assertIn("Refusing live target", result.stderr)
        self.assertEqual(self.restore_calls("load"), [])
        self.assertEqual(sorted(p.name for p in self.uploads.iterdir()), ["images", "private"])

    def test_checksum_mismatch_stops_before_any_database_change(self):
        backup = self.backup()
        archive = backup / "uploads.tar.gz"
        data = bytearray(archive.read_bytes())
        data[-1] ^= 0xFF
        archive.write_bytes(bytes(data))
        result = self.run_script(RESTORE, str(backup))
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("checksum verification failed", result.stderr)
        self.assertEqual(self.calls(), [])
        self.assertFalse((self.base / "restore").exists())

    def test_unexpected_checksum_entries_are_rejected(self):
        backup = self.backup()
        with (backup / "SHA256SUMS").open("a") as sums:
            sums.write("0" * 64 + "  ../outside\n")
        result = self.run_script(RESTORE, str(backup))
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("unexpected entry", result.stderr)
        self.assertEqual(self.calls(), [])

    def test_non_empty_targets_are_not_overwritten(self):
        backup = self.backup()
        result = self.run_script(RESTORE, str(backup), FAKE_TARGET_STATE="1\t5")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("already has tables", result.stderr)
        occupied = self.base / "occupied"
        occupied.mkdir()
        (occupied / "keep.txt").write_text("keep")
        result = self.run_script(RESTORE, "--target-upload-dir", str(occupied), str(backup))
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("not empty", result.stderr)
        self.assertEqual(self.restore_calls("load"), [])
        self.assertEqual((occupied / "keep.txt").read_text(), "keep")

    def test_restore_waits_for_running_backup_and_rejects_bad_arguments(self):
        backup = self.backup()
        with (self.backups / ".backup.lock").open("w") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            result = self.run_script(RESTORE, str(backup))
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("backup is running", result.stderr)
        for args in [(), ("--force", str(backup)), (str(backup), str(backup)),
                     ("--target-db", "x;drop", str(backup)), ("--target-upload-dir", "relative", str(backup))]:
            self.assertNotEqual(self.run_script(RESTORE, *args).returncode, 0, args)
        self.assertEqual(self.calls(), [])


class BackupUnitExampleTest(unittest.TestCase):
    """The example units must keep secrets out and report failures."""

    def test_service_timer_and_failure_hook_are_wired_together(self):
        units = ROOT / "deployment/backup"
        service = (units / "yasong-art-gallery-backup.service").read_text()
        timer = (units / "yasong-art-gallery-backup.timer").read_text()
        failure = (units / "yasong-art-gallery-backup-failure@.service").read_text()
        self.assertIn("OnFailure=yasong-art-gallery-backup-failure@%n.service", service)
        self.assertIn("Type=oneshot", service)
        self.assertIn("ExecStart=/usr/local/lib/yasong-art-gallery/backup.sh", service)
        self.assertNotIn("/home/yasong-art-gallery/.env", service)
        self.assertIn("Unit=yasong-art-gallery-backup.service", timer)
        self.assertIn("Persistent=true", timer)
        self.assertIn("ExecStart=", failure)
        for example in ["backup.env.example", "mysql-option-file.example"]:
            text = (units / example).read_text()
            self.assertIn("CHANGE_ME", text)
        self.assertNotIn("password=", (units / "backup.env.example").read_text().lower())


if __name__ == "__main__":
    unittest.main()
