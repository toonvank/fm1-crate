#!/bin/bash
# Build the web version, and with --push put it online at https://toonvank.github.io/fm1-crate/app/ (the gh-pages branch, next to the F-Droid repository).
set -euo pipefail
cd "$(dirname "$0")/.."; OUT=web/build/dist/js/productionExecutable
[ -f web/src/jsMain/resources/emu/fm1_web.wasm ] && [ -f web/src/jsMain/resources/emu/lab.wasm ] || ./build-web-emu.sh
./gradlew :core:jsNodeTest :web:jsBrowserDistribution
[ "${1:-}" = --push ] || { echo "Built in $OUT. Nothing was put online. Use --push for that."; exit 0; }
W=$(mktemp -d); git clone -q --branch gh-pages --single-branch "$(git remote get-url origin)" "$W/site"
rm -rf "$W/site/app"; mkdir "$W/site/app"; cp -r "$OUT"/. "$W/site/app/"; rm -f "$W/site/app/"*.map
if grep -rqF "$HOME" "$W/site/app"; then echo "Something private would be published. Stopped."; exit 1; fi
# Browsers keep files for a while: name them after this build, so an old one never runs with a new one.
V=$(sha256sum "$W/site/app/crate.js" "$W/site/app/style.css" | sha256sum | cut -c1-10)
sed -i "s/crate\.js\"/crate.js?$V\"/; s/style\.css\"/style.css?$V\"/" "$W/site/app/index.html"
cd "$W/site"; git config user.name toonvank; git config user.email toonvank@users.noreply.github.com
git add -A; git commit -qm "Web version $V"; git push -q origin gh-pages; echo "pushed $V"
