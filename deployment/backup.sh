#!/usr/bin/env bash
# Ubuntu only. Back up the MySQL database and the whole upload root to one timestamped directory.
#
# Run as root (normally from the example systemd timer in deployment/backup/). Settings come from
# environment variables; DB credentials come ONLY from a MySQL option file that the operator creates
# (root-owned, mode 600) and that is passed with --defaults-extra-file, so they never appear on a
# command line, in the process list, or in this script's environment. The application's .env is
# never read or sourced here.
#
# Ordering: the database is dumped first (one InnoDB snapshot), then the upload root is archived.
# Files the snapshot refers to already exist when the snapshot is taken, and the application removes
# files only after a deferred delete delay (file.cleanup.delete-delay, default 10 minutes), so the
# archive contains them as long as archiving finishes within that delay. Files created after the
# snapshot may appear in the archive without a DB reference; they are harmless extra files.
set -euo pipefail
umask 077

BACKUP_ROOT=${BACKUP_ROOT:-/var/backups/yasong-art-gallery}
BACKUP_MYSQL_DEFAULTS_FILE=${BACKUP_MYSQL_DEFAULTS_FILE:-/etc/yasong-art-gallery/backup-mysql.cnf}
BACKUP_DB_NAME=${BACKUP_DB_NAME:-}
BACKUP_UPLOAD_DIR=${BACKUP_UPLOAD_DIR:-/home/yasong-art-gallery/uploads}
BACKUP_APP_JAR=${BACKUP_APP_JAR:-/home/yasong-art-gallery/yasong-art-gallery.jar}
BACKUP_KEEP=${BACKUP_KEEP:-14}
BACKUP_MAX_WINDOW_SECONDS=${BACKUP_MAX_WINDOW_SECONDS:-540}
# Optional, disabled when empty: age recipients file (public keys) and an off-host copy command.
BACKUP_AGE_RECIPIENTS_FILE=${BACKUP_AGE_RECIPIENTS_FILE:-}
BACKUP_OFFSITE_HOOK=${BACKUP_OFFSITE_HOOK:-}

fail() { echo "Backup failed: $*" >&2; exit 1; }

if (( $# != 0 )); then
    echo 'Usage: backup.sh (configure with BACKUP_* environment variables; see deployment/guides/production.md)' >&2
    exit 2
fi

[[ "$BACKUP_DB_NAME" =~ ^[A-Za-z0-9_]{1,64}$ ]] || fail 'BACKUP_DB_NAME must be set to the database name (letters, digits, underscore)'
[[ "$BACKUP_KEEP" =~ ^[1-9][0-9]{0,3}$ ]] || fail 'BACKUP_KEEP must be a positive integer'
[[ "$BACKUP_MAX_WINDOW_SECONDS" =~ ^[1-9][0-9]*$ ]] || fail 'BACKUP_MAX_WINDOW_SECONDS must be a positive integer'
for path in "$BACKUP_ROOT" "$BACKUP_UPLOAD_DIR" "$BACKUP_MYSQL_DEFAULTS_FILE"; do
    [[ "$path" == /* && "$path" != *$'\n'* ]] || fail "paths must be absolute: $path"
done
for tool in mysqldump mysql gzip tar sha256sum flock realpath; do
    command -v "$tool" >/dev/null || fail "required command not found: $tool"
done

# The option file holds the password, so it must not be readable by anyone but its owner.
private_file() {
    local file=$1 mode owner
    [[ -f "$file" && ! -L "$file" ]] || return 1
    read -r mode owner < <(stat -c '%a %u' -- "$file")
    (( (8#$mode & 8#077) == 0 )) && [[ "$owner" == "$(id -u)" || "$owner" == 0 ]]
}
private_file "$BACKUP_MYSQL_DEFAULTS_FILE" \
    || fail "MySQL option file must exist, be a regular file owned by root or the current user, and have mode 600: $BACKUP_MYSQL_DEFAULTS_FILE"
[[ -d "$BACKUP_UPLOAD_DIR" ]] || fail "upload directory not found: $BACKUP_UPLOAD_DIR"

ENCRYPT=()
SUFFIX=''
if [[ -n "$BACKUP_AGE_RECIPIENTS_FILE" ]]; then
    command -v age >/dev/null || fail 'BACKUP_AGE_RECIPIENTS_FILE is set but age is not installed'
    [[ -f "$BACKUP_AGE_RECIPIENTS_FILE" && -s "$BACKUP_AGE_RECIPIENTS_FILE" ]] || fail 'age recipients file is missing or empty'
    ENCRYPT=(age --encrypt -R "$BACKUP_AGE_RECIPIENTS_FILE")
    SUFFIX='.age'
fi
if [[ -n "$BACKUP_OFFSITE_HOOK" ]]; then
    [[ "$BACKUP_OFFSITE_HOOK" == /* && -f "$BACKUP_OFFSITE_HOOK" && -x "$BACKUP_OFFSITE_HOOK" ]] \
        || fail 'BACKUP_OFFSITE_HOOK must be an absolute path to an executable file'
fi

if [[ ! -d "$BACKUP_ROOT" ]]; then
    mkdir -p -- "$BACKUP_ROOT"
    chmod 700 -- "$BACKUP_ROOT"
fi
UPLOAD_REAL=$(realpath -e -- "$BACKUP_UPLOAD_DIR")
ROOT_REAL=$(realpath -e -- "$BACKUP_ROOT")
# A backup inside the upload root would be served under /uploads and archived into itself.
case "$ROOT_REAL/" in "$UPLOAD_REAL"/*) fail 'BACKUP_ROOT must not be inside the upload directory' ;; esac
case "$UPLOAD_REAL/" in "$ROOT_REAL"/*) fail 'the upload directory must not be inside BACKUP_ROOT' ;; esac
read -r root_mode _ < <(stat -c '%a %u' -- "$ROOT_REAL")
(( (8#$root_mode & 8#077) == 0 )) || fail "BACKUP_ROOT must not be accessible to group or others (chmod 700): $BACKUP_ROOT"

# Same lock as restore.sh (shared there) so retention never removes a backup being restored.
exec 9>"$ROOT_REAL/.backup.lock"
flock -n 9 || fail 'another backup or restore is using this backup directory'

STAMP=$(date -u +%Y%m%dT%H%M%SZ)
FINAL="$ROOT_REAL/$STAMP"
WORK="$ROOT_REAL/.incomplete-$STAMP"
[[ ! -e "$FINAL" && ! -e "$WORK" ]] || fail "backup $STAMP already exists"

# Remove leftovers of earlier runs that were interrupted (safe: we hold the exclusive lock).
find "$ROOT_REAL" -mindepth 1 -maxdepth 1 -type d -name '.incomplete-*' -exec rm -rf -- {} +

cleanup() {
    local status=$?
    trap - EXIT
    if (( status != 0 )); then
        rm -rf -- "$WORK"
        echo "Backup failed (exit $status); no new backup was kept and nothing was pruned" >&2
    fi
    exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM HUP
mkdir -m 700 -- "$WORK"

encrypt() { if (( ${#ENCRYPT[@]} )); then "${ENCRYPT[@]}"; else cat; fi; }
mysql_query() {
    mysql --defaults-extra-file="$BACKUP_MYSQL_DEFAULTS_FILE" --batch --skip-column-names -e "$1"
}

# --- application release -------------------------------------------------------------------------
RELEASE_ID=unknown
JAR_SHA256=unknown
if [[ -e "$BACKUP_APP_JAR" ]]; then
    jar_target=$(realpath -e -- "$BACKUP_APP_JAR")
    JAR_SHA256=$(sha256sum -- "$jar_target" | cut -d' ' -f1)
    release_dir=$(dirname -- "$jar_target")
    release_name=$(basename -- "$release_dir")
    # deploy.sh points the JAR path at releases/<release id>/yasong-art-gallery.jar.
    if [[ $(basename -- "$(dirname -- "$release_dir")") == releases && "$release_name" =~ ^[A-Za-z0-9._-]+$ ]]; then
        RELEASE_ID=$release_name
    fi
fi

# --- database ------------------------------------------------------------------------------------
schema=$(mysql_query "SELECT DEFAULT_CHARACTER_SET_NAME, DEFAULT_COLLATION_NAME FROM information_schema.SCHEMATA WHERE SCHEMA_NAME = '$BACKUP_DB_NAME'") \
    || fail 'could not connect to MySQL with the option file'
read -r DB_CHARSET DB_COLLATION <<<"$schema" || true
[[ "${DB_CHARSET:-}" =~ ^[a-z0-9_]+$ && "${DB_COLLATION:-}" =~ ^[a-z0-9_]+$ ]] || fail "database not found: $BACKUP_DB_NAME"

# Recorded so a backup of the wrong (for example pre-recovery) database is visible in the manifest.
FLYWAY_VERSION=$(mysql_query "SELECT version FROM \`$BACKUP_DB_NAME\`.flyway_schema_history WHERE success = 1 AND version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1" 2>/dev/null) \
    || FLYWAY_VERSION=''
[[ "$FLYWAY_VERSION" =~ ^[0-9][0-9._]*$ ]] || FLYWAY_VERSION=unknown

DB_FILE="database.sql.gz$SUFFIX"
DUMP_STARTED=$(date -u +%s)
# No --databases: the dump has no CREATE DATABASE/USE, so it can be restored under another name.
mysqldump --defaults-extra-file="$BACKUP_MYSQL_DEFAULTS_FILE" \
    --single-transaction --quick --routines --triggers --no-tablespaces --hex-blob \
    --default-character-set=utf8mb4 --set-gtid-purged=OFF \
    "$BACKUP_DB_NAME" | gzip -c | encrypt >"$WORK/$DB_FILE" || fail 'mysqldump failed'
if [[ -z "$SUFFIX" ]]; then
    [[ $(gzip -dc -- "$WORK/$DB_FILE" | tail -n 1) == '-- Dump completed'* ]] || fail 'database dump is incomplete'
fi

# --- uploads -------------------------------------------------------------------------------------
UPLOAD_FILE="uploads.tar.gz$SUFFIX"
LIST="$WORK/.upload-list"
INDEX="$WORK/.upload-index"
TAR_ERRORS="$WORK/.upload-errors"
# One scan fixes the member list. Each record is "<type><path>"; files added later are not archived.
(cd -- "$UPLOAD_REAL" && find . \( -type d -o -type f \) -printf '%y%p\0') >"$LIST.typed" \
    || fail 'could not list upload files'
LISTED_FILES=$(grep -zc '^f' "$LIST.typed" || true)
sed -z 's/^.//' "$LIST.typed" >"$LIST" || fail 'could not list upload files'
rm -f -- "$LIST.typed"
# The application may delete queued files at any time, so a listed file can disappear before tar
# reads it. --ignore-failed-read turns every read failure into a warning; the warnings are then
# checked so that only "no such file" (vanished) and "changed while reading" are tolerated and any
# other failure, such as permission denied, still fails the backup.
set +e
tar --create --file=- --directory="$UPLOAD_REAL" --no-recursion --null --files-from="$LIST" \
    --hard-dereference --ignore-failed-read --verbose --verbose --index-file="$INDEX" 2>"$TAR_ERRORS" \
    | gzip -c | encrypt >"$WORK/$UPLOAD_FILE"
statuses=("${PIPESTATUS[@]}")
set -e
unexpected=$(grep -v -E ': (Warning: Cannot (stat|open): No such file or directory|File removed before we read it|file changed as we read it)$' "$TAR_ERRORS" || true)
if (( statuses[0] > 1 || statuses[1] != 0 || statuses[2] != 0 )) || [[ -n "$unexpected" ]]; then
    [[ -n "$unexpected" ]] && printf '%s\n' "$unexpected" | head -n 20 >&2
    fail 'archiving the upload directory failed'
fi
# The recorded count comes from tar's own listing of what it archived, so manifest == archive.
# --hard-dereference stores every hard-linked path as a regular file entry, matching the restored
# tree that restore.sh counts with find -type f.
UPLOAD_FILES=$(grep -c '^-' "$INDEX" || true)
VANISHED=$(( LISTED_FILES - UPLOAD_FILES ))
if (( VANISHED > 0 )); then
    echo "Warning: $VANISHED upload file(s) were removed while the backup ran and are not in the archive" >&2
fi
if grep -q 'file changed as we read it$' "$TAR_ERRORS"; then
    echo "Warning: $(grep -c 'file changed as we read it$' "$TAR_ERRORS") upload file(s) changed while being archived" >&2
fi
rm -f -- "$LIST" "$INDEX" "$TAR_ERRORS"
FINISHED=$(date -u +%s)
WINDOW=$(( FINISHED - DUMP_STARTED ))
if (( WINDOW > BACKUP_MAX_WINDOW_SECONDS )); then
    echo "Warning: dump and upload archive took ${WINDOW}s (> ${BACKUP_MAX_WINDOW_SECONDS}s); files deleted meanwhile may be missing from the archive" >&2
fi

# --- manifest, checksums, publish ----------------------------------------------------------------
cat >"$WORK/manifest.txt" <<EOF
format=1
created_at=$STAMP
db_name=$BACKUP_DB_NAME
db_charset=$DB_CHARSET
db_collation=$DB_COLLATION
flyway_version=$FLYWAY_VERSION
db_file=$DB_FILE
upload_dir=$UPLOAD_REAL
upload_file=$UPLOAD_FILE
upload_files=$UPLOAD_FILES
upload_files_vanished=$VANISHED
encryption=$([[ -n "$SUFFIX" ]] && echo age || echo none)
release_id=$RELEASE_ID
jar_sha256=$JAR_SHA256
consistency_window_seconds=$WINDOW
EOF
(cd -- "$WORK" && sha256sum -- "$DB_FILE" "$UPLOAD_FILE" manifest.txt >SHA256SUMS) || fail 'could not write checksums'
(cd -- "$WORK" && sha256sum --check --strict --quiet SHA256SUMS) || fail 'checksum verification of the new backup failed'
chmod 600 -- "$WORK"/*
mv -T -- "$WORK" "$FINAL"
echo "Backup written: $FINAL (database $BACKUP_DB_NAME, Flyway $FLYWAY_VERSION, release $RELEASE_ID, $UPLOAD_FILES upload files, ${WINDOW}s)"

# --- off-host copy (optional) --------------------------------------------------------------------
HOOK_STATUS=0
if [[ -n "$BACKUP_OFFSITE_HOOK" ]]; then
    "$BACKUP_OFFSITE_HOOK" "$FINAL" || HOOK_STATUS=$?
    (( HOOK_STATUS == 0 )) || echo "Off-host copy hook failed (exit $HOOK_STATUS); the local backup was kept" >&2
fi

# --- retention: keep the newest BACKUP_KEEP complete backups -------------------------------------
mapfile -t complete < <(find "$ROOT_REAL" -mindepth 1 -maxdepth 1 -type d -regextype posix-extended \
    -regex '.*/[0-9]{8}T[0-9]{6}Z' -exec test -f '{}/SHA256SUMS' \; -printf '%f\n' | sort)
remove=$(( ${#complete[@]} - BACKUP_KEEP ))
for (( i = 0; i < remove; i++ )); do
    rm -rf -- "${ROOT_REAL:?}/${complete[i]}"
    echo "Pruned old backup: ${complete[i]}"
done

trap - EXIT
(( HOOK_STATUS == 0 )) || exit 3
exit 0
