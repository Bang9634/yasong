#!/usr/bin/env bash
# Ubuntu only. Restore a backup made by backup.sh into a SEPARATE database and upload directory.
#
# Default targets are a rehearsal database "<db>_restore" and a directory under RESTORE_ROOT. The
# live database name and upload directory (from the manifest, LIVE_DB_NAME and LIVE_UPLOAD_DIR) are
# refused unless --i-understand-live-target is given. Targets must be empty in every case: this
# script never merges into or overwrites existing tables or files. Checksums are verified before
# anything is created. Credentials come only from a MySQL option file (--defaults-extra-file).
set -euo pipefail
umask 077

RESTORE_MYSQL_DEFAULTS_FILE=${RESTORE_MYSQL_DEFAULTS_FILE:-/etc/yasong-art-gallery/restore-mysql.cnf}
RESTORE_ROOT=${RESTORE_ROOT:-/var/tmp/yasong-restore}
RESTORE_AGE_IDENTITY_FILE=${RESTORE_AGE_IDENTITY_FILE:-}
LIVE_DB_NAME=${LIVE_DB_NAME:-}
LIVE_UPLOAD_DIR=${LIVE_UPLOAD_DIR:-/home/yasong-art-gallery/uploads}

usage() {
    cat >&2 <<'EOF'
Usage: restore.sh [--target-db NAME] [--target-upload-dir DIR] [--i-understand-live-target] BACKUP_DIR

Restores BACKUP_DIR (a directory written by backup.sh) after verifying its checksums.
  --target-db NAME          empty or new database to load (default: <source db>_restore)
  --target-upload-dir DIR   empty or new directory for uploads (default: $RESTORE_ROOT/<backup>/uploads)
  --i-understand-live-target
                            allow the live database name or upload directory as a target
EOF
    exit 2
}
fail() { echo "Restore failed: $*" >&2; exit 1; }

TARGET_DB=''
TARGET_DIR=''
ALLOW_LIVE=0
BACKUP_DIR=''
while (( $# )); do
    case "$1" in
        --target-db) (( $# >= 2 )) || usage; TARGET_DB=$2; shift 2 ;;
        --target-upload-dir) (( $# >= 2 )) || usage; TARGET_DIR=$2; shift 2 ;;
        --i-understand-live-target) ALLOW_LIVE=1; shift ;;
        -h|--help) usage ;;
        -*) echo "Unknown option: $1" >&2; usage ;;
        *) [[ -z "$BACKUP_DIR" ]] || usage; BACKUP_DIR=$1; shift ;;
    esac
done
[[ -n "$BACKUP_DIR" ]] || usage
for tool in mysql gzip tar sha256sum flock realpath; do
    command -v "$tool" >/dev/null || fail "required command not found: $tool"
done
[[ -d "$BACKUP_DIR" ]] || fail "backup directory not found: $BACKUP_DIR"
BACKUP_DIR=$(realpath -e -- "$BACKUP_DIR")

# Hold a shared lock so backup.sh retention cannot remove this backup while it is being read.
if [[ -f "$(dirname -- "$BACKUP_DIR")/.backup.lock" ]]; then
    exec 9<"$(dirname -- "$BACKUP_DIR")/.backup.lock"
    flock -s -n 9 || fail 'a backup is running in this backup directory; retry when it finishes'
fi

# --- 1. checksums first --------------------------------------------------------------------------
SUMS="$BACKUP_DIR/SHA256SUMS"
[[ -f "$SUMS" ]] || fail 'SHA256SUMS is missing; this is not a complete backup'
declare -A listed=()
while IFS= read -r line; do
    [[ "$line" =~ ^[0-9a-f]{64}\ \ (manifest\.txt|database\.sql\.gz(\.age)?|uploads\.tar\.gz(\.age)?)$ ]] \
        || fail 'SHA256SUMS contains an unexpected entry'
    listed[${BASH_REMATCH[1]}]=1
done <"$SUMS"
[[ -n "${listed[manifest.txt]:-}" ]] || fail 'SHA256SUMS does not cover manifest.txt'
(cd -- "$BACKUP_DIR" && sha256sum --check --strict --quiet SHA256SUMS) \
    || fail 'checksum verification failed; the backup is damaged or incomplete. Nothing was restored'
echo 'Checksums verified.'

# --- 2. manifest (parsed, never sourced) ---------------------------------------------------------
declare -A manifest=()
while IFS='=' read -r key value; do
    [[ "$key" =~ ^[a-z0-9_]+$ ]] || fail 'manifest.txt is malformed'
    manifest[$key]=$value
done <"$BACKUP_DIR/manifest.txt"
[[ "${manifest[format]:-}" == 1 ]] || fail 'unsupported manifest format'
SOURCE_DB=${manifest[db_name]:-}
DB_FILE=${manifest[db_file]:-}
UPLOAD_FILE=${manifest[upload_file]:-}
EXPECTED_FILES=${manifest[upload_files]:-}
DB_CHARSET=${manifest[db_charset]:-}
DB_COLLATION=${manifest[db_collation]:-}
[[ "$SOURCE_DB" =~ ^[A-Za-z0-9_]{1,64}$ && "$EXPECTED_FILES" =~ ^[0-9]+$ ]] || fail 'manifest.txt is malformed'
[[ "$DB_CHARSET" =~ ^[a-z0-9_]+$ && "$DB_COLLATION" =~ ^[a-z0-9_]+$ ]] || fail 'manifest.txt is malformed'
[[ -n "${listed[$DB_FILE]:-}" && -n "${listed[$UPLOAD_FILE]:-}" ]] || fail 'SHA256SUMS does not cover the backup files'

DECRYPT=()
if [[ "${manifest[encryption]:-}" == age ]]; then
    command -v age >/dev/null || fail 'this backup is encrypted but age is not installed'
    [[ -n "$RESTORE_AGE_IDENTITY_FILE" && -f "$RESTORE_AGE_IDENTITY_FILE" ]] \
        || fail 'this backup is encrypted; set RESTORE_AGE_IDENTITY_FILE to the private key file'
    DECRYPT=(age --decrypt -i "$RESTORE_AGE_IDENTITY_FILE")
elif [[ "${manifest[encryption]:-}" != none ]]; then
    fail 'manifest.txt is malformed'
fi
decompress() { if (( ${#DECRYPT[@]} )); then "${DECRYPT[@]}" "$1" | gzip -dc; else gzip -dc -- "$1"; fi; }

# --- 3. targets ----------------------------------------------------------------------------------
TARGET_DB=${TARGET_DB:-${SOURCE_DB}_restore}
TARGET_DIR=${TARGET_DIR:-$RESTORE_ROOT/$(basename -- "$BACKUP_DIR")/uploads}
[[ "$TARGET_DB" =~ ^[A-Za-z0-9_]{1,64}$ ]] || fail 'target database name must use letters, digits and underscore only'
[[ "$TARGET_DIR" == /* && "$TARGET_DIR" != *$'\n'* ]] || fail 'target upload directory must be an absolute path'
TARGET_DIR=$(realpath -m -- "$TARGET_DIR")

lower() { printf '%s' "$1" | tr '[:upper:]' '[:lower:]'; }
declare -A live_hits=()
for live in "$SOURCE_DB" "$LIVE_DB_NAME"; do
    if [[ -n "$live" && "$(lower "$live")" == "$(lower "$TARGET_DB")" ]]; then
        live_hits["database $TARGET_DB is the live database"]=1
    fi
done
for live in "${manifest[upload_dir]:-}" "$LIVE_UPLOAD_DIR"; do
    [[ -n "$live" ]] || continue
    live=$(realpath -m -- "$live")
    # Equal, nested in either direction: all would mix restored files with live files.
    case "$TARGET_DIR/" in "$live"/*) live_hits["upload directory $TARGET_DIR overlaps the live $live"]=1 ;; esac
    case "$live/" in "$TARGET_DIR"/*) live_hits["upload directory $TARGET_DIR overlaps the live $live"]=1 ;; esac
done
if (( ${#live_hits[@]} )) && (( ! ALLOW_LIVE )); then
    printf 'Refusing live target: %s\n' "${!live_hits[@]}" >&2
    fail 'restore into a separate database/directory, or pass --i-understand-live-target after stopping the service and taking a fresh backup'
fi

private_file() {
    local file=$1 mode owner
    [[ -f "$file" && ! -L "$file" ]] || return 1
    read -r mode owner < <(stat -c '%a %u' -- "$file")
    (( (8#$mode & 8#077) == 0 )) && [[ "$owner" == "$(id -u)" || "$owner" == 0 ]]
}
private_file "$RESTORE_MYSQL_DEFAULTS_FILE" \
    || fail "MySQL option file must exist, be a regular file owned by root or the current user, and have mode 600: $RESTORE_MYSQL_DEFAULTS_FILE"
mysql_run() { mysql --defaults-extra-file="$RESTORE_MYSQL_DEFAULTS_FILE" --batch --skip-column-names "$@"; }

state=$(mysql_run -e "SELECT (SELECT COUNT(*) FROM information_schema.SCHEMATA WHERE SCHEMA_NAME = '$TARGET_DB'), (SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = '$TARGET_DB')") \
    || fail 'could not connect to MySQL with the restore option file'
read -r db_exists db_tables <<<"$state" || true
[[ "${db_tables:-x}" == 0 ]] || fail "target database $TARGET_DB already has tables; drop it or choose another name"
if [[ -e "$TARGET_DIR" ]]; then
    [[ -d "$TARGET_DIR" && -z "$(find "$TARGET_DIR" -mindepth 1 -maxdepth 1 -print -quit)" ]] \
        || fail "target upload directory is not empty: $TARGET_DIR"
fi

# --- 4. database ---------------------------------------------------------------------------------
[[ $(decompress "$BACKUP_DIR/$DB_FILE" | tail -n 1) == '-- Dump completed'* ]] || fail 'database dump is incomplete'
echo "Restoring database $SOURCE_DB -> $TARGET_DB"
if [[ "${db_exists:-0}" == 0 ]]; then
    mysql_run -e "CREATE DATABASE \`$TARGET_DB\` CHARACTER SET $DB_CHARSET COLLATE $DB_COLLATION" \
        || fail "could not create database $TARGET_DB"
fi
decompress "$BACKUP_DIR/$DB_FILE" | mysql_run --default-character-set=utf8mb4 "$TARGET_DB" \
    || fail "loading the dump failed; database $TARGET_DB may be partially restored and should be dropped"

# --- 5. uploads ----------------------------------------------------------------------------------
echo "Restoring uploads -> $TARGET_DIR"
mkdir -p -- "$TARGET_DIR"
decompress "$BACKUP_DIR/$UPLOAD_FILE" | tar --extract --file=- --directory="$TARGET_DIR" \
    || fail "extracting uploads failed; $TARGET_DIR may be partially restored"

# --- 6. verification -----------------------------------------------------------------------------
echo "Backup ${manifest[created_at]:-?} of database $SOURCE_DB (Flyway ${manifest[flyway_version]:-unknown}) from release ${manifest[release_id]:-unknown}"
mapfile -t tables < <(mysql_run -e "SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA = '$TARGET_DB' AND TABLE_TYPE = 'BASE TABLE' ORDER BY TABLE_NAME")
(( ${#tables[@]} )) || fail "no tables were restored into $TARGET_DB"
query=''
for table in "${tables[@]}"; do
    [[ "$table" =~ ^[A-Za-z0-9_]{1,64}$ ]] || fail "unexpected table name in $TARGET_DB"
    query+="${query:+ UNION ALL }SELECT '$table', COUNT(*) FROM \`$TARGET_DB\`.\`$table\`"
done
echo 'Table row counts:'
mysql_run -e "$query" | while IFS=$'\t' read -r table count; do printf '  %-32s %s\n' "$table" "$count"; done
if printf '%s\n' "${tables[@]}" | grep -qx flyway_schema_history; then
    version=$(mysql_run -e "SELECT version FROM \`$TARGET_DB\`.flyway_schema_history WHERE success = 1 AND version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1")
    echo "Flyway schema version: ${version:-none}"
fi
restored_files=$(find "$TARGET_DIR" -type f -print0 | tr -cd '\0' | wc -c)
echo "Upload files: $restored_files restored, $EXPECTED_FILES in manifest"
(( restored_files == EXPECTED_FILES )) || fail 'restored upload file count does not match the manifest'
echo 'Restore verification passed.'
