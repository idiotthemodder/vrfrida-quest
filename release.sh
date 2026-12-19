#!/usr/bin/env bash
# publishes a vrfrida update the Quest app can install by itself (Log tab -> Updates)
#   ./release.sh "what changed"           stable v<N> (everyone gets it), then version.txt moves on to N+1
#   ./release.sh --beta "what changed"    beta v<N>-beta<B>: GitHub pre-release, only installs with Beta updates on get it
# version.txt = N being worked on, beta.txt = last beta number of N. versionCode N*100+B (beta) / N*100+99 (stable).
# TAG=... overrides the tag (v1802-beta2 was needed once: v18-beta1 only reads the tag's first number)
# bumps version.txt, builds, and makes GitHub release v<version> in update_repo.txt (owner/repo, must be PUBLIC:
# the app downloads without a token) with vrfrida.apk + menu.js. Needs: gh auth login (once).
set -euo pipefail
cd "$(dirname "$0")"
BETA=; [ "${1:-}" = --beta ] && { BETA=1; shift; }
REPO=$(tr -d '[:space:]' < update_repo.txt 2>/dev/null || true)
[ -n "$REPO" ] || { echo "put owner/repo into questapp/update_repo.txt first"; exit 1; }
gh auth status >/dev/null 2>&1 || { echo "run: gh auth login"; exit 1; }
[ "$(gh repo view "$REPO" --json visibility -q .visibility 2>/dev/null)" = "PUBLIC" ] || { echo "$REPO doesn't exist or isn't public (the app can't download from a private repo)"; exit 1; }
V=$(cat version.txt 2>/dev/null || echo 1)
B=
[ -n "$BETA" ] && B=$(( $(cat beta.txt 2>/dev/null || echo 0) + 1 ))
LEAN=1 BETA=$B ./build.sh
# never publish an apk that carries a private key, plugins or sounds
unzip -l vrfrida.apk | grep -qE "assets/(patchkey/|seed/plugins/.|seed/sounds/.)" && { echo "apk contains patchkey/plugins/sounds, not releasing"; exit 1; }
cp build/assets/menu.js build/menu.js
TAG=${TAG:-v$V${B:+-beta$B}}
TITLE="vrfrida v$V${B:+ beta-$B}"
# --prerelease keeps a beta out of releases/latest, which is what the stable channel reads
gh release create "$TAG" vrfrida.apk build/menu.js --repo "$REPO" --title "$TITLE" --notes "${1:-$TITLE}" ${BETA:+--prerelease}
if [ -n "$B" ]; then echo "$B" > beta.txt; else echo $(( V + 1 )) > version.txt; echo 0 > beta.txt; fi
echo "released $TITLE ($TAG): the app picks it up on its next check (Updates tab -> Check now)${BETA:+, beta channel only}"
