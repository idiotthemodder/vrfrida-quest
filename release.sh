#!/usr/bin/env bash
# publishes a vrfrida update the Quest app can install by itself (Log tab -> Updates)
#   ./release.sh "what changed"           stable release (everyone gets it)
#   ./release.sh --beta "what changed"    beta: GitHub pre-release v<N>-beta, only installs with Beta updates on get it
# bumps version.txt, builds, and makes GitHub release v<version> in update_repo.txt (owner/repo, must be PUBLIC:
# the app downloads without a token) with vrfrida.apk + menu.js. Needs: gh auth login (once).
set -euo pipefail
cd "$(dirname "$0")"
BETA=; [ "${1:-}" = --beta ] && { BETA=1; shift; }
REPO=$(tr -d '[:space:]' < update_repo.txt 2>/dev/null || true)
[ -n "$REPO" ] || { echo "put owner/repo into questapp/update_repo.txt first"; exit 1; }
gh auth status >/dev/null 2>&1 || { echo "run: gh auth login"; exit 1; }
[ "$(gh repo view "$REPO" --json visibility -q .visibility 2>/dev/null)" = "PUBLIC" ] || { echo "$REPO doesn't exist or isn't public (the app can't download from a private repo)"; exit 1; }
V=$(( $(cat version.txt 2>/dev/null || echo 1) + 1 ))
echo "$V" > version.txt
LEAN=1 BETA=$BETA ./build.sh
# never publish an apk that carries a private key, plugins or sounds
unzip -l vrfrida.apk | grep -qE "assets/(patchkey/|seed/plugins/.|seed/sounds/.)" && { echo "apk contains patchkey/plugins/sounds, not releasing"; exit 1; }
cp build/assets/menu.js build/menu.js
TAG=v$V${BETA:+-beta}
# --prerelease keeps a beta out of releases/latest, which is what the stable channel reads
gh release create "$TAG" vrfrida.apk build/menu.js --repo "$REPO" --title "vrfrida $TAG" --notes "${1:-vrfrida $TAG}" ${BETA:+--prerelease}
echo "released $TAG: the app picks it up on its next check (Updates tab -> Check now)${BETA:+, beta channel only}"
