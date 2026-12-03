#!/usr/bin/env bash
set -euo pipefail

# Run on the Ubuntu server as an administrator. systemd reads the existing file;
# the shell must never source it or pass credentials as command arguments.
if (( $# != 0 )); then
    echo 'Usage: sudo bash deployment/bootstrap-admin.sh (no account/password arguments)' >&2
    exit 2
fi
if [[ ! -t 0 || ! -t 1 ]]; then
    echo 'An interactive terminal is required. Use ssh -t when connecting remotely.' >&2
    exit 2
fi
if [[ $(uname -s) != Linux ]]; then
    echo 'This helper requires Ubuntu/systemd.' >&2
    exit 2
fi
python3 - /home/yasong-art-gallery/yasong-art-gallery.jar <<'PY'
import sys
import zipfile

try:
    with zipfile.ZipFile(sys.argv[1]) as jar:
        names = set(jar.namelist())
    supported = 'BOOT-INF/classes/com/bang9634/yasongmuseum/user/bootstrap/AdminBootstrapCommand.class' in names
    obsolete = 'BOOT-INF/classes/com/bang9634/yasongmuseum/user/config/InitialDataLoader.class' in names
    if not supported or obsolete:
        raise ValueError()
except (OSError, ValueError, zipfile.BadZipFile):
    print('Deploy a matching JAR with administrator initialization support before running this helper.', file=sys.stderr)
    sys.exit(2)
PY
runner=()
if (( EUID != 0 )); then
    runner=(sudo)
fi
exec "${runner[@]}" systemd-run \
    --unit=yasong-admin-bootstrap \
    --pty --wait --collect --quiet \
    --uid=yasong-art-gallery --gid=yasong-art-gallery \
    --property=Type=exec \
    --property=WorkingDirectory=/home/yasong-art-gallery \
    --property=EnvironmentFile=/home/yasong-art-gallery/.env \
    --property=NoNewPrivileges=yes \
    --property=PrivateTmp=yes \
    --property=LimitCORE=0 \
    --property=UMask=0077 \
    /usr/bin/java -Xms32m -Xmx256m \
    -jar /home/yasong-art-gallery/yasong-art-gallery.jar --bootstrap-admin
