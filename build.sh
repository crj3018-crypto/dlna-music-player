#!/bin/bash
set -e
cd "$(dirname "$0")"
export JAVA_HOME=$(echo $PWD/toolchain/jdk-17*)
export PATH=$JAVA_HOME/bin:$PATH
AJ=toolchain/sdk/platforms/android-37.0/android.jar
BT=toolchain/sdk/build-tools/android-37.0
rm -rf build && mkdir -p build/classes build/dex
$BT/aapt2 compile --dir app/src/main/res -o build/res.zip
javac -encoding UTF-8 -source 8 -target 8 -classpath $AJ -d build/classes app/src/main/java/com/coach/he6dlna/*.java
$BT/d8 --lib $AJ --output build/dex build/classes/com/coach/he6dlna/*.class
$BT/aapt2 link -o build/unsigned.apk -I $AJ --manifest app/src/main/AndroidManifest.xml build/res.zip --min-sdk-version 29 --target-sdk-version 36
cd build/dex && zip -q ../unsigned.apk classes.dex && cd ../..
$BT/zipalign -f 4 build/unsigned.apk build/aligned.apk
if [ ! -f debug.keystore ]; then keytool -genkeypair -keystore debug.keystore -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -storepass android -keypass android -dname "CN=HE6 DLNA,O=Coach,C=CN"; fi
$BT/apksigner sign --ks debug.keystore --ks-pass pass:android --key-pass pass:android --out DLNA-Music-Player-v2.3.apk build/aligned.apk
$BT/apksigner verify --verbose DLNA-Music-Player-v2.3.apk
ls -lh DLNA-Music-Player-v2.3.apk
