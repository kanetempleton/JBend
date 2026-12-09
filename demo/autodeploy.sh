#!/bin/bash
# Keeps the live demo up to date with GitHub. Run every minute by jbend-autodeploy.timer.
#
# For each of the four repositories the demo is built from, fetch from GitHub. If any of them
# has new commits, bring it up to date, rebuild the demo, and restart it. A failed build leaves
# the running demo alone. Nothing happens when nothing changed.
#
# JBend has CI (.github/workflows/ci.yml), so a new JBend commit is only deployed once its
# GitHub Actions checks have all passed. While they run it waits; if any fail, that commit is
# never deployed and the next one is waited for instead.
#
#   journalctl -u jbend-autodeploy -f      watch it
set -u
BASE="${JBEND_BASE:-/home/admin/jbend}"
CI_REPOS="${JBEND_CI_REPOS:-JBend}"
GITHUB_API="${GITHUB_API:-https://api.github.com}"

# ci_verdict <owner/repo> <sha>: prints pass, fail or wait for the commit's GitHub Actions checks.
ci_verdict() {
    local json
    command -v python3 >/dev/null || { echo "python3 is needed to read CI results; install it" >&2; echo wait; return; }
    json=$(curl -fs --max-time 20 -H "Accept: application/vnd.github+json" "$GITHUB_API/repos/$1/commits/$2/check-runs?per_page=100") || { echo wait; return; }
    printf '%s' "$json" | python3 -c '
import json, sys
runs = json.load(sys.stdin).get("check_runs", [])
if not runs or any(r["status"] != "completed" for r in runs):
    print("wait")
elif all(r["conclusion"] in ("success", "skipped", "neutral") for r in runs):
    print("pass")
else:
    print("fail")' 2>/dev/null || echo wait
}

changed=""
for repo in JBend JBGame TCPServer client; do
    cd "$BASE/$repo" || { echo "$repo: not found in $BASE"; continue; }
    git fetch --quiet origin || { echo "$repo: couldn't fetch from GitHub"; continue; }
    upstream=$(git rev-parse --abbrev-ref --symbolic-full-name '@{u}' 2>/dev/null) || { echo "$repo: no upstream branch"; continue; }
    [ "$(git rev-parse HEAD)" = "$(git rev-parse "$upstream")" ] && continue
    if [[ " $CI_REPOS " == *" $repo "* ]]; then
        sha=$(git rev-parse "$upstream")
        failed="$BASE/.ci-failed-$repo-$sha"
        [ -f "$failed" ] && continue  # already reported; wait for a newer commit
        slug=$(git config --get remote.origin.url | sed -E 's#(git@|https://)github\.com[:/]##; s#\.git$##')
        case "$(ci_verdict "$slug" "$sha")" in
            pass) ;;
            fail) echo "$repo@${sha:0:7}: CI failed, not deploying it"; touch "$failed"; continue ;;
            *)    echo "$repo@${sha:0:7}: waiting for CI"; continue ;;
        esac
    fi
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
