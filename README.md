# platen

The household web app served by the `platen-web` umbrel app: a landing
page, the barcode/inventory list, and the scan page that talks to
Barcode Buddy and Grocy.

```
site/     the whole site -- identical on every server
conf/     nginx config templates, rendered per server at deploy time
secrets/  one <server>.env per umbrel server (gitignored, holds API keys)
tools/    off-enrich.py, one-off helper
```

The umbrel app definition (docker-compose, icon, version) lives in a
separate repo: <https://github.com/friedger/platen-umbrel-store>.

## Deploying

```sh
./deploy.sh              # push to every server in secrets/*.env
./deploy.sh umbrel       # push to one server
./deploy.sh conf umbrel  # print what that server's nginx config would be
./deploy.sh pull         # copy the master's inventory.json back into the repo
```

`./deploy.sh` with no argument is the normal case -- it keeps every
server on the same version of the site. Servers that are unreachable are
reported at the end; the others still get the update.

## Working with two developers

The repo is the shared source of truth. Before deploying, `git pull`;
after changing anything, commit and push. Deploying from a stale
checkout is the one way the servers can end up disagreeing, so pull
first, always.

`secrets/*.env` are not in the repo. A new developer needs them handed
over privately once; everything else comes from git.

## Adding another server

1. Install the `platen-web` app on it from the community app store
   (`https://github.com/friedger/platen-umbrel-store`).
2. `cp secrets/example.env secrets/<name>.env` and fill in the SSH host,
   the app data dir, and that server's Barcode Buddy / Grocy API keys.
3. Leave `INVENTORY_ROLE=replica` and point `INVENTORY_MASTER` at the
   master's **IP address** -- the nginx container resolves through
   Docker's DNS, which does not do mDNS, so a `.local` name fails there.
4. `./deploy.sh <name>`.

## inventory.json

`umbrel` is the master: it holds the real `site/barcode/inventory.json`,
the editor at `/barcode/edit/` PUTs to it, and the mobile app fetches it
from there. Replicas do not keep their own copy -- their nginx proxies
`/barcode/inventory.json` to the master, so every server and the phone
show one list.

The copy in the repo is only a seed for a fresh install and a backup;
deploys never overwrite the live file. Run `./deploy.sh pull` now and
then to refresh the backup.
