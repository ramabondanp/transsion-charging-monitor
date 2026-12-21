#!/data/data/com.termux/files/usr/bin/sh
# Build charging-monitor.apk manual (tanpa Gradle):
# javac (JDK di $PREFIX/lib/jvm) + aapt2 + d8 + apksigner.
# Butuh: android.jar di ~/android-sdk/platforms/android-36, aapt2/d8/apksigner di PATH.
set -e
cd "$(dirname "$0")"

JAVA_HOME="${JAVA_HOME:-$PREFIX/lib/jvm/java-17-openjdk}"
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"
SDK_JAR="$HOME/android-sdk/platforms/android-36/android.jar"
OUT_APK="charging-monitor.apk"
KEYSTORE="debug.keystore"

rm -rf build
mkdir -p build/classes build/dex

echo "[1/5] aapt2 compile res + link (manifest -> apk kosong)"
aapt2 compile --dir res -o build/res.zip
aapt2 link -o build/app-unsigned.apk -I "$SDK_JAR" \
    --manifest AndroidManifest.xml \
    --min-sdk-version 24 --target-sdk-version 36 \
    build/res.zip

echo "[2/5] javac"
javac --release 8 -cp "$SDK_JAR" -d build/classes \
    src/com/charging/monitor/MainActivity.java

echo "[3/5] d8 (dex)"
d8 --lib "$SDK_JAR" --output build/dex $(find build/classes -name '*.class')

echo "[4/5] masukkan classes.dex ke apk"
( cd build/dex && "$JAVA_HOME/bin/jar" uf ../app-unsigned.apk classes.dex )

if [ ! -f "$KEYSTORE" ]; then
    echo "[5/5] buat debug keystore"
    keytool -genkeypair -keystore "$KEYSTORE" -alias debug -keyalg RSA \
        -keysize 2048 -validity 10000 -storepass android -keypass android \
        -dname "CN=Debug,O=ChargingMonitor,C=ID" >/dev/null 2>&1
else
    echo "[5/5] pakai keystore yang ada"
fi

echo "sign + verify"
apksigner sign --ks "$KEYSTORE" --ks-pass pass:android --key-pass pass:android \
    --out "$OUT_APK" build/app-unsigned.apk
apksigner verify --print-certs "$OUT_APK" | head -n 2
echo "OK -> $OUT_APK"
echo "Install (di HP ini, via root):  su -c \"pm install -r $PWD/$OUT_APK\""
