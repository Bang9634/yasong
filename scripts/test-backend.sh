#!/usr/bin/env bash
# Run the backend Maven tests against a throwaway MySQL container, the same way CI does.
# The container, its data and the temporary upload directory are removed on exit.
# Never reads application-local.properties, .env files or caller-provided DB settings.
set -euo pipefail
ROOT=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)

MYSQL_IMAGE=mysql:8.4
DB_NAME=yasongmuseum_ci
DB_USER=ci
READY_TIMEOUT=${TEST_DB_READY_TIMEOUT:-180}
keep_db=false
host_port=""
maven_args=()

usage() {
    cat <<'EOF'
Usage: scripts/test-backend.sh [--keep-db] [--port PORT] [--] [MAVEN_ARGS...]

Starts a disposable MySQL 8.4 container on 127.0.0.1, runs `./mvnw -B test MAVEN_ARGS...`
in backend/ with the CI test environment, then removes the container.

  --keep-db    Leave the container running after the tests (prints how to remove it).
  --port PORT  Bind the container to 127.0.0.1:PORT instead of a free port chosen by Docker.
  -h, --help   Show this help.

Examples:
  scripts/test-backend.sh
  scripts/test-backend.sh -Dtest=FileCleanupIntegrationTest
EOF
}

fail() {
    printf 'test-backend: %s\n' "$1" >&2
    exit "${2:-2}"
}

while (($#)); do
    case "$1" in
        --keep-db) keep_db=true; shift ;;
        --port)
            (($# >= 2)) || fail '--port requires a value'
            host_port=$2; shift 2 ;;
        --port=*) host_port=${1#--port=}; shift ;;
        -h|--help) usage; exit 0 ;;
        --) shift; maven_args+=("$@"); break ;;
        *) maven_args+=("$1"); shift ;;
    esac
done

if [[ -n "$host_port" ]] && ! [[ "$host_port" =~ ^[0-9]+$ && "$host_port" -ge 1 && "$host_port" -le 65535 ]]; then
    fail "invalid --port value: $host_port"
fi

# The database, profile and signing key are owned by this script. Refuse Maven arguments or
# checked-in Maven/JVM config files that would point the tests at another database or configuration.
overrides='(spring\.(datasource|config|profiles|flyway|application\.json)|SPRING_|DB_(URL|USERNAME|PASSWORD)|jwt\.secret|JWT_SECRET|argLine)'
for arg in ${maven_args[@]+"${maven_args[@]}"}; do
    if [[ "$arg" =~ $overrides ]]; then
        fail "refusing Maven argument that overrides the test database or configuration: $arg"
    fi
done
for config in "$ROOT/backend/.mvn/jvm.config" "$ROOT/backend/.mvn/maven.config"; do
    if [[ -f "$config" ]] && grep -Eq "$overrides" "$config"; then
        fail "refusing to run: $config overrides the test database or configuration"
    fi
done

command -v docker >/dev/null 2>&1 || fail 'Docker is required. Install Docker (or Docker Desktop) and make sure `docker` is on PATH.' 3
docker info >/dev/null 2>&1 || fail 'Docker is installed but the daemon is not reachable. Start Docker and retry.' 3
command -v openssl >/dev/null 2>&1 || fail 'openssl is required to create the test-only JWT key.' 3

# Drop settings from the caller's shell that could redirect Spring to another database or
# configuration source. Only values set below reach Maven.
while read -r name; do
    case "$name" in SPRING_*|DB_*) unset "$name" ;; esac
done < <(compgen -e)
# JVM and Maven option variables can carry -D system properties into Maven or the test JVM.
unset JWT_SECRET GA_PROPERTY_ID GA_CREDENTIALS_PATH FILE_UPLOAD_DIR \
    JAVA_TOOL_OPTIONS JDK_JAVA_OPTIONS _JAVA_OPTIONS MAVEN_OPTS MAVEN_ARGS

# Throwaway credentials, valid only inside this container.
db_password="test-$(openssl rand -hex 12)"
root_password="root-$(openssl rand -hex 12)"
container="yasong-test-db-$(openssl rand -hex 4)"
upload_dir=$(mktemp -d "${TMPDIR:-/tmp}/yasong-test-uploads.XXXXXX")
started=false
maven_pid=""

cleanup() {
    local status=$?
    trap - EXIT INT TERM
    rm -rf "$upload_dir"
    if [[ "$started" == true ]]; then
        if [[ "$keep_db" == true ]]; then
            printf 'test-backend: kept container %s (127.0.0.1:%s, user %s, password %s, database %s)\n' \
                "$container" "${host_port:-?}" "$DB_USER" "$db_password" "$DB_NAME" >&2
            printf 'test-backend: remove it with: docker rm -f -v %s\n' "$container" >&2
        else
            docker rm -f -v "$container" >/dev/null 2>&1 || \
                printf 'test-backend: could not remove container %s; run: docker rm -f -v %s\n' "$container" "$container" >&2
        fi
    fi
    exit "$status"
}
# Forward INT/TERM to Maven's process group, wait for it to stop, then exit so cleanup runs.
on_signal() {
    trap '' INT TERM
    if [[ -n "$maven_pid" ]]; then
        kill -s "$1" -- "-$maven_pid" 2>/dev/null || kill -s "$1" "$maven_pid" 2>/dev/null || true
        wait "$maven_pid" 2>/dev/null || true
    fi
    exit "$2"
}
trap cleanup EXIT
trap 'on_signal INT 130' INT
trap 'on_signal TERM 143' TERM

printf 'test-backend: starting %s as %s\n' "$MYSQL_IMAGE" "$container" >&2
started=true
docker run -d --name "$container" \
    --label yasong.test-db=true \
    --tmpfs /var/lib/mysql \
    -e MYSQL_ROOT_PASSWORD="$root_password" \
    -e MYSQL_DATABASE="$DB_NAME" \
    -e MYSQL_USER="$DB_USER" \
    -e MYSQL_PASSWORD="$db_password" \
    -p "127.0.0.1:${host_port}:3306" \
    "$MYSQL_IMAGE" >/dev/null

mapping=$(docker port "$container" 3306/tcp | head -n 1)
host_port=${mapping##*:}
[[ "$mapping" == 127.0.0.1:* && "$host_port" =~ ^[0-9]+$ ]] || fail "unexpected port mapping for $container: $mapping"

# The image's init phase runs a socket-only server; a TCP login as the test user only works
# once the real server is up with the database and user created.
printf 'test-backend: waiting for MySQL on 127.0.0.1:%s\n' "$host_port" >&2
deadline=$((SECONDS + READY_TIMEOUT))
until docker exec -e MYSQL_PWD="$db_password" "$container" \
        mysql --protocol=TCP -h 127.0.0.1 -u "$DB_USER" -e 'SELECT 1' "$DB_NAME" >/dev/null 2>&1; do
    if [[ "$(docker inspect -f '{{.State.Running}}' "$container" 2>/dev/null)" != true ]]; then
        docker logs --tail 50 "$container" >&2 || true
        fail "MySQL container $container stopped during startup" 1
    fi
    ((SECONDS < deadline)) || fail "MySQL was not ready within ${READY_TIMEOUT}s" 1
    sleep 2
done

export SPRING_PROFILES_ACTIVE=prod
export DB_URL="jdbc:mysql://127.0.0.1:${host_port}/${DB_NAME}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Seoul"
export DB_USERNAME="$DB_USER"
export DB_PASSWORD="$db_password"
JWT_SECRET=$(openssl rand -base64 64 | tr -d '\n')
export JWT_SECRET
export FILE_UPLOAD_DIR="$upload_dir"
export BOOTSTRAP_INTEGRATION_TESTS=true
export AUTH_INTEGRATION_TESTS=true
export FILE_INTEGRATION_TESTS=true

cd "$ROOT/backend"
# Run Maven in its own process group (job control) so signals to this script are handled here
# immediately instead of after Maven exits, and are then forwarded to Maven and its forked JVMs.
set -m
./mvnw -B test ${maven_args[@]+"${maven_args[@]}"} </dev/null &
maven_pid=$!
set +m
status=0
wait "$maven_pid" || status=$?
exit "$status"
