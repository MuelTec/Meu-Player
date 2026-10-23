#!/bin/bash
set -e
mkdir -p www
cp index.html www/index.html
npx --yes esbuild cap-entry.js --bundle --minify --format=iife --outfile=www/cap.js
echo '{"appId":"com.meuplayer.app","appName":"Meu Player","webDir":"www"}' > capacitor.config.json
npx cap add android
D=$(dirname "$(find android/app/src/main/java -name MainActivity.java | head -n 1)")
echo "Pasta do app: $D"
cp MusicLibraryPlugin.java MainActivity.java "$D/"
grep -q registerPlugin "$D/MainActivity.java"
M=android/app/src/main/AndroidManifest.xml
sed -i 's#<uses-permission android:name="android.permission.INTERNET" />#&\n    <uses-permission android:name="android.permission.READ_MEDIA_AUDIO" />\n    <uses-permission android:name="android.permission.READ_EXTERNAL_STORAGE" android:maxSdkVersion="32" />#' "$M"
grep READ_ "$M"
pip install pillow
python3 make_icons.py
npx cap sync android
