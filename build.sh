#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
export JAVA_HOME="${JAVA_HOME:-$HOME/workspace/tools/jdk-21.0.13.1+2}"
export PATH="$JAVA_HOME/bin:$PATH"
SDK="${ANDROID_SDK_ROOT:-$HOME/workspace/tools/android-sdk}"
BT="$SDK/build-tools/35.0.0"
JAR="$SDK/platforms/android-35/android.jar"
OUT_APK="${OUT_APK:-$HOME/workspace/your_files/kevin-aviao.apk}"
rm -rf out && mkdir -p out/classes out/dex "$(dirname "$OUT_APK")"
javac -encoding UTF-8 -source 17 -target 17 -cp "$JAR" -d out/classes src/br/kevin/aviao/MainActivity.java
"$BT/d8" --min-api 26 --output out/dex out/classes/br/kevin/aviao/*.class
"$BT/aapt2" compile --dir res -o out/res.zip
"$BT/aapt2" link -o out/unsigned.apk -I "$JAR" --manifest AndroidManifest.xml out/res.zip
(cd out/dex && zip -q ../unsigned.apk classes.dex)
"$BT/zipalign" -f 4 out/unsigned.apk out/aligned.apk
# Assinatura: a chave privada nunca fica no repositório.
# Para instalar por cima de uma versão anterior, use a mesma chave dela:
# KEYSTORE=/caminho/privado/kevin-aviao.keystore KEYSTORE_PASS=... KEY_PASS=... ./build.sh
if [ -n "${KEYSTORE:-}" ]; then
  : "${KEYSTORE_PASS:?Defina KEYSTORE_PASS}"
  KEY_PASS="${KEY_PASS:-$KEYSTORE_PASS}"
  "$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass "pass:$KEYSTORE_PASS" \
    --key-pass "pass:$KEY_PASS" --out "$OUT_APK" out/aligned.apk
else
  echo "Sem KEYSTORE: gerando APK não assinado em out/aligned.apk (não instala)."
  cp out/aligned.apk "$OUT_APK"
fi
"$BT/aapt2" dump badging "$OUT_APK" | sed -n '1,8p'
"$BT/aapt2" dump permissions "$OUT_APK"
ls -l "$OUT_APK"
sha256sum "$OUT_APK"
