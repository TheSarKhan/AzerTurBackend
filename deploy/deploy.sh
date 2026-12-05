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

# which slot serves now: blue | green | legacy (the single `api` service of the first setup) | none
active_slot() { ssh_ "cd $dir 2>/dev/null && if [ -s active ]; then cat active; elif docker ps --format '{{.Names}}' | grep -qx aztrip-$env-api-1; then echo legacy; else echo none; fi"; }
tag_of() { ssh_ "sed -n 's/^$(echo "$1" | tr a-z A-Z)_TAG=//p' $dir/release.env 2>/dev/null" || true; }

# The gateway's whole configuration; only the slot name changes between deploys.
gateway_conf() {
  cat <<CONF
server {
    listen 80;
    client_max_body_size 20m;
    # Docker's DNS, asked per request, so the gateway can start while a slot is still coming up
    resolver 127.0.0.11 valid=2s;
    location / {
        set \$slot api-$1;
        proxy_pass http://\$slot:8080;
        proxy_http_version 1.1;
        proxy_set_header Host \$host;
        # the host's nginx already put the visitor's address here (the API rate limits by it): pass it on unchanged
        proxy_set_header X-Forwarded-For \$http_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto \$http_x_forwarded_proto;
        proxy_read_timeout 60s;
    }
}
CONF
}

# Starts `image tag` in the idle slot, moves the gateway to it once healthy, then stops the old one. The API never stops.
switch_to() {
  tag="$1"
  current="$(active_slot)"
  case "$current" in blue) next=green ;; *) next=blue ;; esac
  blue="$(tag_of blue)"; green="$(tag_of green)"
  if [ $next = blue ]; then blue="$tag"; else green="$tag"; fi
  ssh_ "cd $dir && printf 'BLUE_TAG=%s\nGREEN_TAG=%s\n' '$blue' '$green' > release.env && $compose up -d postgres redis && $compose up -d --no-deps --force-recreate api-$next"
  ok=0
  for _ in $(seq 1 60); do
    ssh_ "cd $dir && $compose exec -T api-$next wget -qO- -T 3 http://127.0.0.1:8080/actuator/health >/dev/null" 2>/dev/null && { ok=1; break; }
    sleep 3
  done
  if [ $ok != 1 ]; then
    echo "new version did not become healthy; the old one keeps serving" >&2
    ssh_ "cd $dir && $compose logs --tail 60 api-$next; $compose stop api-$next" >&2 || true
    return 1
  fi
  gateway_conf "$next" | ssh_ "mkdir -p $dir/gateway && cat > $dir/gateway/.next && mv $dir/gateway/.next $dir/gateway/default.conf"
  if ssh_ "docker ps --format '{{.Names}}' | grep -qx aztrip-$env-gateway-1"; then
    ssh_ "cd $dir && $compose exec -T gateway nginx -t -q && $compose exec -T gateway nginx -s reload"
  else
    # first time only: the old single container still holds the port, hand it over to the gateway in one step
    [ "$current" = legacy ] && ssh_ "docker stop -t 30 aztrip-$env-api-1 >/dev/null"
    ssh_ "cd $dir && $compose up -d --no-deps gateway"
  fi
  for _ in $(seq 1 20); do health && break; sleep 1; done
  health || { echo "gateway does not answer on port $port" >&2; return 1; }
  ssh_ "echo $next > $dir/active"
  sleep 5 # let requests that are already running finish on the old slot
  case "$current" in
    blue|green) ssh_ "cd $dir && $compose --profile $current stop api-$current" ;;
    legacy) ssh_ "docker rm -f aztrip-$env-api-1 >/dev/null" ;;
  esac
  echo "serving: aztrip-api:$tag ($next slot)"
}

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
    # the environment is part of the tag, so a Production build never re-points a Test image
    tag="$env-$(git rev-parse --short=8 HEAD)"
    [ -z "$(git status --porcelain)" ] || tag="$tag-dirty$(date +%H%M%S)"
    echo "deploying $jar as aztrip-api:$tag to $env"
    ssh_ "mkdir -p $dir/build"
    rsync -e "ssh -o BatchMode=yes ${DEPLOY_SSH_OPTS:-}" -q "$jar" "$host:$dir/build/app.jar"
    rsync -e "ssh -o BatchMode=yes ${DEPLOY_SSH_OPTS:-}" -q deploy/Dockerfile.runtime "$host:$dir/build/Dockerfile"
    rsync -e "ssh -o BatchMode=yes ${DEPLOY_SSH_OPTS:-}" -q deploy/compose.server.yml "$host:$dir/compose.yml"
    ssh_ "cd $dir && docker build -q -t aztrip-api:$tag build >/dev/null"
    previous="$(tag_of "$(active_slot)")"
    switch_to "$tag"
    [ -n "$previous" ] && ssh_ "echo 'PREVIOUS_TAG=$previous' > $dir/previous.env"
    ssh_ "docker image ls aztrip-api --format '{{.Tag}}' | grep '^$env-' | tail -n +4 | xargs -r -I{} docker rmi aztrip-api:{} >/dev/null 2>&1 || true"
    ;;

  rollback)
    prev="$(ssh_ "cd $dir && sed -n 's/^PREVIOUS_TAG=//p' previous.env")"
    [ -n "$prev" ] || { echo "no previous release recorded" >&2; exit 1; }
    switch_to "$prev"
    ;;

  status)
    echo "active slot: $(active_slot)"
    ssh_ "cd $dir && cat release.env && docker ps --filter name=aztrip-$env- --format '{{.Names}} {{.Status}} {{.Image}}' && curl -fsS -m 3 http://127.0.0.1:$port/actuator/health; echo"
    ;;

  *) echo "usage: $0 init|backend|rollback|status test|prod" >&2; exit 2 ;;
esac
