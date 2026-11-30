#!/bin/bash
# Keeps the live demo up to date with GitHub. Run every minute by jbend-autodeploy.timer.
#
# For each of the four repositories the demo is built from, fetch from GitHub. If any of them
# has new commits, bring it up to date, rebuild the demo, and restart it. A failed build leaves
# the running demo alone. Nothing happens when nothing changed.
#
#   journalctl -u jbend-autodeploy -f      watch it
set -u
BASE="${JBEND_BASE:-/home/admin/jbend}"

changed=""
for repo in JBend JBGame TCPServer client; do
    cd "$BASE/$repo" || { echo "$repo: not found in $BASE"; continue; }
    git fetch --quiet origin || { echo "$repo: couldn't fetch from GitHub"; continue; }
    upstream=$(git rev-parse --abbrev-ref --symbolic-full-name '@{u}' 2>/dev/null) || { echo "$repo: no upstream branch"; continue; }
    [ "$(git rev-parse HEAD)" = "$(git rev-parse "$upstream")" ] && continue
    if git merge --ff-only --quiet "$upstream"; then
        changed="$changed $repo@$(git rev-parse --short HEAD)"
    else
        echo "$repo: can't fast-forward to $upstream (changed on the server?), skipped"
    fi
done
[ -z "$changed" ] && exit 0

echo "new commits in:$changed"
cd "$BASE/JBend/demo" || exit 1
if ./build.sh; then
    sudo systemctl restart jbend-demo && echo "rebuilt and restarted jbend-demo"
else
    echo "build failed: jbend-demo is still running the previous version"
    exit 1
fi
