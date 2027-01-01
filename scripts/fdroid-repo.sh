#!/bin/bash
# Build our own F-Droid repository with the APK of a GitHub release (default: the latest).
#   scripts/fdroid-repo.sh [tag]          builds it in a temporary folder and shows where; nothing goes online
#   scripts/fdroid-repo.sh --push [tag]   also pushes it to the gh-pages branch
# Needs config.yml and keystore.p12 in ~/.config/fm1-crate/fdroid. That key never leaves this computer; keep a copy,
# because without it the people who added the repository get no more updates.
set -euo pipefail
PUSH=; [ "${1:-}" = --push ] && { PUSH=1; shift; }
R=toonvank/fm1-crate; ID=com.toonvank.crate
cd "$(dirname "$0")/.."
KEY="$HOME/.config/fm1-crate/fdroid"; ORIGIN=$(git remote get-url origin)
TAG="${1:-$(gh release view -R $R --json tagName -q .tagName)}"
[ -x "$KEY/venv/bin/fdroid" ] || { python3 -m venv "$KEY/venv"; "$KEY/venv/bin/pip" install -q fdroidserver==2.4.6; }
W=$(mktemp -d); FD="$W/fd"; SITE="$W/site"

gh release download "$TAG" -R $R -D "$W/dl" -p '*.apk' -p SHA256SUMS
(cd "$W/dl" && sha256sum -c SHA256SUMS)

# Earlier versions stay available.
if git ls-remote --exit-code --heads origin gh-pages >/dev/null; then git clone -q --branch gh-pages --single-branch "$ORIGIN" "$W/old"; else mkdir "$W/old"; fi
mkdir -p "$FD/metadata/$ID" "$FD/repo" "$SITE/fdroid"
[ -d "$W/old/fdroid/repo" ] && find "$W/old/fdroid/repo" -maxdepth 1 -name '*.apk' -exec cp {} "$FD/repo/" \;
cp "$W"/dl/*.apk "$FD/repo/"

install -m 600 "$KEY/config.yml" "$KEY/keystore.p12" "$FD/"
# Without apksigner fdroid takes every APK for unsigned. If the SDK of config.yml is gone, ANDROID_HOME says where one is (only in this copy).
SDK=$(sed -n 's/^sdk_path: //p' "$FD/config.yml")
if [ ! -d "$SDK/build-tools" ]; then
    [ -d "${ANDROID_HOME:-}/build-tools" ] || { echo "No Android SDK at '$SDK'. Set ANDROID_HOME to one with build-tools."; exit 1; }
    sed -i "s#^sdk_path: .*#sdk_path: $ANDROID_HOME#" "$FD/config.yml"
fi
cp docs/fdroid/$ID.yml "$FD/metadata/"
cp -r fastlane/metadata/android/en-US "$FD/metadata/$ID/"
cp fastlane/metadata/android/en-US/images/icon.png "$FD/icon.png"
(cd "$FD" && "$KEY/venv/bin/fdroid" update --pretty)

FP=$(keytool -list -v -keystore "$KEY/keystore.p12" -storepass "$(sed -n 's/^keystorepass: //p' "$KEY/config.yml")" 2>/dev/null | sed -n 's/.*SHA256: //p' | head -1 | tr -d ':')
[ ${#FP} = 64 ]
# The web version lives on the same branch.
[ ! -d "$W/old/app" ] || cp -r "$W/old/app" "$SITE/app"
# Only the public folder is copied: never the key or its password.
cp -r "$FD/repo" "$SITE/fdroid/repo"
rm -r "$SITE/fdroid/repo/status"          # build reports, with paths of this computer
sed "s/@FP@/$FP/g" docs/fdroid/page.html > "$SITE/index.html"
cp "$FD/icon.png" "$SITE/icon.png"; touch "$SITE/.nojekyll"
PASS=$(sed -n 's/^keystorepass: //p' "$KEY/config.yml")
if find "$SITE" -name '*.p12' -o -name 'config.yml' | grep -q . || grep -rqF -e "$PASS" -e "$HOME" "$SITE"; then echo "Something private would be published. Stopped."; exit 1; fi

echo "fingerprint $FP"
echo "site $SITE"
[ -n "$PUSH" ] || { echo "Nothing was put online. Use --push for that."; exit 0; }
cd "$SITE"
if [ -d "$W/old/.git" ]; then mv "$W/old/.git" .git; else git init -q -b gh-pages; git remote add origin "$ORIGIN"; fi
git config user.name toonvank; git config user.email toonvank@users.noreply.github.com
git add -A; git commit -qm "F-Droid repository: $TAG"; git push -q origin gh-pages
echo "pushed $TAG"
