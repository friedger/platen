#!/usr/bin/env bash
# Deploy the static site + nginx config to the platen-web umbrel app.
#
#   ./deploy.sh              push to every server in secrets/*.env
#   ./deploy.sh umbrel       push to one server (reads secrets/umbrel.env)
#   ./deploy.sh pull         copy the master's inventory.json into the repo
#                            (backup; the master's copy is the master copy,
#                            edited via /barcode/edit/)
#   ./deploy.sh conf umbrel  print that server's rendered nginx config
#
# The site is identical on every server -- the pages talk to /bb/ and
# /grocy/ same-origin. Only the nginx config differs, and it is rendered
# per server from conf/*.template plus that server's secrets/<name>.env
# (API keys, inventory role). Those env files are the one thing not in
# the repo; see secrets/example.env.
set -euo pipefail

cd "$(dirname "$0")"

# Share one SSH connection across all rsync/ssh calls to a host, so the
# password is asked at most once per host.
SSH="ssh -o ControlMaster=auto -o ControlPath=/tmp/platen-ssh-%r@%h -o ControlPersist=30"

VARS='${INVENTORY_BLOCK} ${INVENTORY_MASTER} ${BB_UPSTREAM} ${BB_API_KEY} ${GROCY_UPSTREAM} ${GROCY_API_KEY}'

die() { echo "error: $*" >&2; exit 1; }

command -v envsubst >/dev/null || die "envsubst not found (apt install gettext-base)"

STAGING=$(mktemp -d)
trap 'rm -rf "$STAGING"' EXIT

# Every configured server, in file order; example.env is the blank sample.
servers() {
    local f name
    for f in secrets/*.env; do
        [[ -e $f ]] || die "no secrets/*.env -- copy secrets/example.env first"
        name=$(basename "$f" .env)
        [[ $name == example ]] || echo "$name"
    done
}

# Load secrets/<name>.env into the environment, clearing the previous
# server's values first so a missing key never silently leaks across.
load() {
    local name=$1
    [[ -f secrets/$name.env ]] || die "no secrets/$name.env (have: $(servers | tr '\n' ' '))"
    unset SSH_HOST APP_DATA HTTP_URL INVENTORY_ROLE INVENTORY_MASTER \
          BB_UPSTREAM BB_API_KEY GROCY_UPSTREAM GROCY_API_KEY
    set -a; source "secrets/$name.env"; set +a
    : "${SSH_HOST:?not set in secrets/$name.env}"
    : "${APP_DATA:?not set in secrets/$name.env}"
    : "${INVENTORY_ROLE:?not set in secrets/$name.env}"
    [[ -f conf/inventory-$INVENTORY_ROLE.conf.template ]] \
        || die "secrets/$name.env: INVENTORY_ROLE must be master or replica"
    [[ $INVENTORY_ROLE == master || -n ${INVENTORY_MASTER:-} ]] \
        || die "secrets/$name.env: a replica needs INVENTORY_MASTER"
}

render() {
    local name=$1 out="$STAGING/$1"
    mkdir -p "$out"
    INVENTORY_BLOCK=$(envsubst "$VARS" < "conf/inventory-$INVENTORY_ROLE.conf.template")
    export INVENTORY_BLOCK
    envsubst "$VARS" < conf/default.conf.template > "$out/default.conf"
    echo "$out"
}

# Returns non-zero if this server could not be reached, so a push to all
# servers can carry on with the rest.
push() {
    local name=$1 out
    load "$name"
    echo "==> $name ($SSH_HOST, $INVENTORY_ROLE)"
    out=$(render "$name")

    # inventory.json is excluded: on the master it is live data owned by
    # the editor, on a replica nginx proxies the URL and no file is used.
    rsync -rltz --delete --exclude /barcode/inventory.json \
        -e "$SSH" site/ "$SSH_HOST:$APP_DATA/www/" || return 1
    rsync -rltz --delete -e "$SSH" "$out/" "$SSH_HOST:$APP_DATA/conf/" || return 1

    if [[ $INVENTORY_ROLE == master ]]; then
        # The repo copy only seeds a fresh install; never overwrite live data.
        rsync -tz --ignore-existing -e "$SSH" \
            site/barcode/inventory.json "$SSH_HOST:$APP_DATA/www/barcode/" || return 1
        # nginx workers (uid 101 inside the container) must be able to
        # replace inventory.json via PUT. Once the editor has saved at
        # least once the file belongs to uid 101 itself -- chmod then
        # fails but is unnecessary.
        $SSH "$SSH_HOST" "chmod 777 '$APP_DATA/www/barcode'; \
            chmod 666 '$APP_DATA/www/barcode/inventory.json' 2>/dev/null || true" || return 1
    fi

    echo "    deployed: ${HTTP_URL:-$SSH_HOST}"
}

pull() {
    local name
    for name in $(servers); do
        load "$name"
        [[ $INVENTORY_ROLE == master ]] || continue
        # Over HTTP, not rsync: after an editor save the file belongs to
        # the container's nginx user and may not be readable for the
        # umbrel user.
        curl -sf "$HTTP_URL/barcode/inventory.json" -o site/barcode/inventory.json
        echo "pulled: $name inventory.json -> site/barcode/inventory.json"
        return 0
    done
    die "no server has INVENTORY_ROLE=master"
}

case "${1:-}" in
    pull) pull ;;
    conf)
        # Print what a server would get, without touching it.
        load "${2:?usage: ./deploy.sh conf <server>}"
        cat "$(render "$2")/default.conf"
        ;;
    "")
        # Deploy everywhere, and keep going if one server is down so the
        # others still get the update.
        failed=()
        for s in $(servers); do push "$s" || failed+=("$s"); done
        [[ ${#failed[@]} -eq 0 ]] || die "failed: ${failed[*]}"
        ;;
    *) push "$1" ;;
esac
