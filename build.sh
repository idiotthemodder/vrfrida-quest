#!/usr/bin/env bash
# builds vrfrida.apk (the Quest app) with no gradle: aapt2 + javac + d8 + apksigner from ~/Android/Sdk
#   ./build.sh            build
#   ./build.sh install    build and adb install -r
set -euo pipefail
cd "$(dirname "$0")"
MODS=..
SDK=${ANDROID_HOME:-$HOME/Android/Sdk}
BT=$SDK/build-tools/35.0.0
JAR=$SDK/platforms/android-34/android.jar
OUT=build
INJECT=dl/frida-inject           # official frida-inject android-arm64 (see README)
GADGET=dl/frida-gadget.so        # official frida-gadget android-arm64, put into games by the no-root mode
GADGET_VERSION=17.27.0
TOOLKIT_BRIDGE=$(ls ~/.local/share/pipx/venvs/il2cpp-toolkit/lib/python3*/site-packages/il2cpp_toolkit/assets/frida-il2cpp-bridge.js | head -1)

[ -f "$INJECT" ] || { echo "missing $INJECT"; exit 1; }
if [ ! -f "$GADGET" ]; then
    echo "== downloading frida-gadget $GADGET_VERSION"
    curl -fL "https://github.com/frida/frida/releases/download/$GADGET_VERSION/frida-gadget-$GADGET_VERSION-android-arm64.so.xz" -o "$GADGET.xz"
    xz -d "$GADGET.xz"
fi
# key the no-root mode signs patched games with. Keep it: repatching a game with the same key installs as an update
if [ ! -f patchkey/key.pk8 ]; then
    mkdir -p patchkey
    openssl req -x509 -newkey rsa:2048 -nodes -days 10000 -subj "/CN=vrfrida patch" -keyout patchkey/key.pem -out patchkey/cert.pem 2>/dev/null
    openssl pkcs8 -topk8 -nocrypt -in patchkey/key.pem -outform DER -out patchkey/key.pk8
    openssl x509 -in patchkey/cert.pem -outform DER -out patchkey/cert.der
fi
rm -rf "$OUT"; mkdir -p "$OUT"/{assets/seed/plugins,assets/seed/patterns,res,classes,apk/lib/arm64-v8a}

echo "== menu + bridge template"
python3 "$MODS/builtin/gen.py"   # builtin/*.js -> vendor/builtin_plugins.ts
(cd "$MODS" && frida-compile UniversalMenu.ts -S -B iife -T none -o "$OLDPWD/$OUT/assets/menu.js")
cp "$TOOLKIT_BRIDGE" "$OUT/assets/frida-il2cpp-bridge.js"
# make the bundled bridge tolerate builds that strip the il2cpp_domain_get_assemblies export (e.g. UnityTag /
# com.antifridaroot.antiverityroot): fall back to the managed AppDomain.GetAssemblies() instead of throwing.
python3 - "$OUT/assets/frida-il2cpp-bridge.js" <<'PY'
import sys
p = sys.argv[1]; s = open(p).read()
old = "            let handles = readNativeList(_ => Il2Cpp.exports.domainGetAssemblies(this, _));"
new = "            let handles = []; try { handles = readNativeList(_ => Il2Cpp.exports.domainGetAssemblies(this, _)); } catch (e) { handles = []; }"
if old in s:
    open(p, "w").write(s.replace(old, new, 1)); print("   patched bundled bridge: stripped-export assemblies fallback")
else:
    sys.exit("build.sh: could not patch assemblies getter in bundled bridge (toolkit layout changed)")
PY
# Unity 6 (e.g. Brick Tag 2): no get_unityVersion icall and no version string near "il2cpp" in libil2cpp, so the
# bridge throws "couldn't determine the Unity version". libunity.so keeps it as e.g. "6000.3.6f1": read it there.
python3 - "$OUT/assets/frida-il2cpp-bridge.js" <<'PY'
import sys
p = sys.argv[1]; s = open(p).read()
old = '        raise("couldn\'t determine the Unity version, please specify it manually");'
new = '''        for (const range of Process.findModuleByName("libunity.so")?.enumerateRanges("r--") ?? []) {
            for (const { address } of Memory.scanSync(range.base, range.size, "36 30 30 30 2e")) {
                const v = address.readCString(16);
                if (v != null && /^6\\d{3}\\.\\d{1,2}\\.\\d{1,2}[abcfp]\\d+$/.test(v)) return v;
            }
        }
''' + old
if s.count(old) == 1:
    open(p, "w").write(s.replace(old, new, 1)); print("   patched bundled bridge: Unity 6 version from libunity.so")
else:
    sys.exit("build.sh: could not patch unity version fallback in bundled bridge (toolkit layout changed)")
PY
# native calls propagate faults instead of Frida stealing them (stolen ART faults crash the next GC, see the script)
python3 patch_bridge_faults.py "$OUT/assets/frida-il2cpp-bridge.js"
cp assets/appsafety_spoof.js "$OUT/assets/appsafety_spoof.js"
# agent for com.oculus.vrshell (hides the Quest cursor over vrfrida), bundles frida-java-bridge
[ -d shellagent/node_modules/frida-java-bridge ] || (cd shellagent && npm install --no-audit --no-fund --silent)
frida-compile shellagent/vrshell_cursor.js -o "$OUT/assets/vrshell_cursor.js" -S -B iife -T none
cp -r assets/fonts "$OUT/assets/fonts"   # bundled app fonts (Customize > Font)
cp assets/sysmic.js "$OUT/assets/sysmic.js"   # system-wide mic soundboard (injected into audioserver)
cp "$MODS/shellplus/shellplus.apk" "$OUT/assets/shellplus.apk"   # Tools > Shell+ installs it
cp "$MODS/store/scan_rules.json" "$OUT/assets/scan_rules.json"   # store safety scan rules (the app also downloads newer ones)
# patchkey/ is NOT bundled: the app makes / loads a per-device key (ApkPatch.keyDir)

echo "== menu themes + backgrounds (runs the menu's own theme / background code in frida)"
FRIDA_PY=$(head -1 "$(command -v frida)" | sed 's/^#!//; s/ .*//')
"$FRIDA_PY" gen_menu_assets.py "$MODS/UniversalMenu.ts" "$OUT/assets/menu"

echo "== seed files (unpacked to /sdcard/vrfrida on first run)"
# sounds are never bundled (personal music library): the headset gets them from vrfrida.py --sync or the Sounds tab import
# LEAN=1 (release.sh): public download, so no plugins inside either
cp "$MODS"/patterns/*.png "$OUT/assets/seed/patterns/" 2>/dev/null || true
if [ -z "${LEAN:-}" ]; then
    find "$MODS/imgui_plugins" -maxdepth 1 -type f \( -name '*.js' -o -name '*.txt' -o -name '*.png' \) -exec cp {} "$OUT/assets/seed/plugins/" \;
fi

VERSION=$(cat version.txt 2>/dev/null || echo 1)
# BETA=<n> (release.sh --beta): beta n of version N, defaults the app to the beta update channel
# versionCode = N*100 + n for a beta, N*100 + 99 for stable (Updater.versionCode reads tags the same way)
BETA_N=${BETA:-}
BETA=$([ -n "$BETA_N" ] && echo true || echo false)
VERSION_CODE=$(( VERSION * 100 + ${BETA_N:-99} ))
VERSION_NAME="$VERSION${BETA_N:+ beta-$BETA_N}"
echo "== resources"
"$BT/aapt2" compile --dir res -o "$OUT/res.zip"
"$BT/aapt2" link -I "$JAR" --manifest AndroidManifest.xml -A "$OUT/assets" -o "$OUT/base.apk" \
    "$OUT/res.zip" --java "$OUT/gen" --min-sdk-version 29 --target-sdk-version 34 \
    --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" --replace-version -0 wav -0 mp3

echo "== java"
# version + update repo: version.txt (bumped by release.sh), update_repo.txt (owner/repo, empty = no default)
UPDATE_REPO=$(cat update_repo.txt 2>/dev/null | tr -d '[:space:]' || true)
# plugin store: store_repo.txt (owner/repo of universalmenu-store), uploads go to the chat_server Worker (CHAT_URL in the menu)
STORE_REPO=$(cat store_repo.txt 2>/dev/null | tr -d '[:space:]' || true)
STORE_UPLOAD=$(grep -oE '^const CHAT_URL *= *"[^"]*"' "$MODS/UniversalMenu.ts" | sed -E 's/.*"([^"]*)"/\1/')
mkdir -p "$OUT/gen/dev/vrfrida"
cat > "$OUT/gen/dev/vrfrida/BuildInfo.java" <<JAVA
package dev.vrfrida;
final class BuildInfo { static final String UPDATE_REPO = "$UPDATE_REPO"; static final int VERSION = $VERSION; static final boolean BETA = $BETA;
    static final String STORE_REPO = "$STORE_REPO"; static final String STORE_UPLOAD = "$STORE_UPLOAD"; }
JAVA
# apksig (Google's apksigner library) signs patched games on the headset
mkdir -p "$OUT/apksig" && (cd "$OUT/apksig" && unzip -qo "$BT/lib/apksigner.jar" 'com/android/apksig/*' && zip -qr ../apksig.jar com)
javac -source 11 -target 11 -Xlint:-options -encoding UTF-8 -classpath "$JAR:$OUT/apksig.jar" -d "$OUT/classes" \
    $(find src "$OUT/gen" -name '*.java')
"$BT/d8" --release --lib "$JAR" --min-api 29 --output "$OUT" $(find "$OUT/classes" -name '*.class') "$OUT/apksig.jar"

echo "== package"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
cp "$INJECT" "$OUT/apk/lib/arm64-v8a/libfrida-inject.so"
cp "$GADGET" "$OUT/apk/lib/arm64-v8a/libfrida-gadget.so"
# loads mod libs inside patched games
NDK=$(ls -d "$SDK"/ndk/* | tail -1)
"$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android29-clang" -shared -fPIC -O2 -Wall -s -Wl,-z,max-page-size=16384 \
    native/libs_loader.c -llog -ldl -o "$OUT/apk/lib/arm64-v8a/libvrfrida-libs.so"
(cd "$OUT" && zip -q unsigned.apk classes.dex)
# NOLIB=1 ./build.sh  -> test build without frida-inject (installs on an x86_64 emulator, for looking at the ui)
[ -n "${NOLIB:-}" ] || (cd "$OUT/apk" && zip -q -r ../unsigned.apk lib)
"$BT/zipalign" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
KS=vrfrida.keystore
[ -f "$KS" ] || keytool -genkeypair -keystore "$KS" -storepass vrfrida -keypass vrfrida -alias vrfrida \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=vrfrida" >/dev/null 2>&1
APK=vrfrida.apk; [ -n "${NOLIB:-}" ] && APK=vrfrida-emu.apk
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:vrfrida --key-pass pass:vrfrida --out "$APK" "$OUT/aligned.apk"
ls -la "$APK"

if [ "${1:-}" = install ]; then adb install -r "$APK"; fi
