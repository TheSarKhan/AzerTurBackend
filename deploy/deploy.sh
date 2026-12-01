#!/usr/bin/env bash
# Deploys the backend to the shared host. One stack per environment: /opt/aztrip-test and /opt/aztrip-prod.
#
#   deploy/deploy.sh init     <test|prod>   first time only: creates the stack folder and its .env with generated secrets
#   deploy/deploy.sh backend  <test|prod>   builds the jar, builds the image on the host, restarts the stack, rolls back if unhealthy
#   deploy/deploy.sh rollback <test|prod>   goes back to the previous image
#   deploy/deploy.sh status   <test|prod>
#
# Needs SSH access by key (DEPLOY_HOST, default root@185.176.254.76). No password or secret is ever read from or written to this repo.
set -euo pipefail
cd "$(dirname "$0")/.."

cmd="${1:-}"; env="${2:-}"
case "$env" in test) port=8211 ;; prod) port=8212 ;; *) echo "usage: $0 init|backend|rollback|status test|prod" >&2; exit 2 ;; esac
host="${DEPLOY_HOST:-root@185.176.254.76}"
dir="/opt/aztrip-$env"
ssh_() { ssh -o BatchMode=yes ${DEPLOY_SSH_OPTS:-} "$host" "$@"; }
compose="docker compose --env-file .env --env-file release.env"

health() { ssh_ "curl -fsS -m 3 http://127.0.0.1:$port/actuator/health >/dev/null" 2>/dev/null; }

case "$cmd" in
  init)
    : "${ADMIN_EMAIL:?ADMIN_EMAIL=first.super.admin@example.com ./deploy/deploy.sh init $env}"
    if ssh_ "test -f $dir/.env"; then echo "$dir/.env already exists, leaving it untouched"; exit 0; fi
    rnd() { openssl rand "$@"; }
    tmp="$(mktemp)"; trap 'rm -f "$tmp"' EXIT
    sed -e "s|^DATABASE_PASSWORD=.*|DATABASE_PASSWORD=$(rnd -hex 24)|" \
        -e "s|^JWT_SECRET=.*|JWT_SECRET=$(rnd -base64 48 | tr -d '\n')|" \
        -e "s|^FIELD_ENCRYPTION_KEY=.*|FIELD_ENCRYPTION_KEY=$(rnd -base64 32 | tr -d '\n')|" \
        -e "s|^BOOTSTRAP_ADMIN_EMAIL=.*|BOOTSTRAP_ADMIN_EMAIL=$ADMIN_EMAIL|" \
        -e "s|^BOOTSTRAP_ADMIN_PASSWORD=.*|BOOTSTRAP_ADMIN_PASSWORD=$(rnd -base64 18 | tr -d '/+=\n')|" \
        -e "s|^SEED_PASSWORD=.*|SEED_PASSWORD=$(rnd -base64 12 | tr -d '/+=\n')|" \
        "deploy/env/$env.env.example" > "$tmp"
    ssh_ "mkdir -p $dir/build && umask 077 && cat > $dir/.env" < "$tmp"
    ssh_ "touch $dir/release.env"
    echo "created $dir/.env (secrets generated on this machine, never printed). Read the admin password on the host: grep BOOTSTRAP $dir/.env"
    ;;

  backend)
    ssh_ "test -f $dir/.env" || { echo "run 'deploy/deploy.sh init $env' first" >&2; exit 1; }
    [ "${SKIP_BUILD:-}" = 1 ] || ./mvnw -B -q -DskipTests package
    jar="$(ls target/aztrip-backend-*.jar | grep -v original | head -1)"
    tag="$(git rev-parse --short=8 HEAD)"
    [ -z "$(git status --porcelain)" ] || tag="$tag-dirty$(date +%H%M%S)"
    echo "deploying $jar as aztrip-api:$tag to $env"
    ssh_ "mkdir -p $dir/build"
    rsync -e "ssh -o BatchMode=yes ${DEPLOY_SSH_OPTS:-}" -q "$jar" "$host:$dir/build/app.jar"
    rsync -e "ssh -o BatchMode=yes ${DEPLOY_SSH_OPTS:-}" -q deploy/Dockerfile.runtime "$host:$dir/build/Dockerfile"
    rsync -e "ssh -o BatchMode=yes ${DEPLOY_SSH_OPTS:-}" -q deploy/compose.server.yml "$host:$dir/compose.yml"
    previous="$(ssh_ "cd $dir && sed -n 's/^API_TAG=//p' release.env")"
    ssh_ "cd $dir && docker build -q -t aztrip-api:$tag build >/dev/null && echo 'PREVIOUS_TAG=$previous' > previous.env && echo 'API_TAG=$tag' > release.env && $compose up -d --remove-orphans"
    for _ in $(seq 1 40); do health && { echo "healthy: aztrip-api:$tag"; ssh_ "docker image ls aztrip-api --format '{{.Tag}}' | tail -n +4 | xargs -r -I{} docker rmi aztrip-api:{} >/dev/null 2>&1 || true"; exit 0; }; sleep 3; done
    echo "API did not become healthy, rolling back to '${previous:-none}'" >&2
    [ -n "$previous" ] && ssh_ "cd $dir && echo 'API_TAG=$previous' > release.env && $compose up -d"
    exit 1
    ;;

  rollback)
    prev="$(ssh_ "cd $dir && sed -n 's/^PREVIOUS_TAG=//p' previous.env")"
    [ -n "$prev" ] || { echo "no previous release recorded" >&2; exit 1; }
    ssh_ "cd $dir && echo 'API_TAG=$prev' > release.env && $compose up -d"
    echo "rolled back to aztrip-api:$prev"
    ;;

  status)
    ssh_ "cd $dir && cat release.env && $compose ps && curl -fsS -m 3 http://127.0.0.1:$port/actuator/health; echo"
    ;;

  *) echo "usage: $0 init|backend|rollback|status test|prod" >&2; exit 2 ;;
esac
