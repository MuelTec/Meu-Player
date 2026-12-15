#!/bin/bash
set -e
mkdir -p www
cp index.html www/index.html
npx --yes esbuild cap-entry.js --bundle --minify --format=iife --outfile=www/cap.js
echo '{"appId":"com.meuplayer.app","appName":"Meu Player","webDir":"www"}' > capacitor.config.json
npx cap add android
D=$(dirname "$(find android/app/src/main/java -name MainActivity.java | head -n 1)")
echo "Pasta do app: $D"
cp MusicLibraryPlugin.java YouTubeDownloadPlugin.java MediaNotificationPlugin.java UpdaterPlugin.java PlaybackService.java MainActivity.java "$D/"
grep -q registerPlugin "$D/MainActivity.java"
grep -q YouTubeDownloadPlugin "$D/MainActivity.java"
grep -q MediaNotificationPlugin "$D/MainActivity.java"
grep -q UpdaterPlugin "$D/MainActivity.java"
# NewPipeExtractor (download do YouTube) + core library desugaring (minSdk < 33)
BG=android/build.gradle
grep -q jitpack "$BG" || printf '\nallprojects {\n    repositories {\n        maven { url "https://jitpack.io" }\n    }\n}\n' >> "$BG"
AB=android/app/build.gradle
grep -q NewPipeExtractor "$AB" || sed -i "s#dependencies {#dependencies {\\n    implementation 'com.github.teamnewpipe:NewPipeExtractor:v0.26.5'\\n    coreLibraryDesugaring 'com.android.tools:desugar_jdk_libs_nio:2.1.4'#" "$AB"
grep -q coreLibraryDesugaringEnabled "$AB" || sed -i 's#^android {$#android {\n    compileOptions {\n        sourceCompatibility JavaVersion.VERSION_1_8\n        targetCompatibility JavaVersion.VERSION_1_8\n        coreLibraryDesugaringEnabled true\n    }#' "$AB"
grep -q NewPipeExtractor "$AB"
grep -q coreLibraryDesugaringEnabled "$AB"
M=android/app/src/main/AndroidManifest.xml
sed -i 's#<uses-permission android:name="android.permission.INTERNET" />#&\n    <uses-permission android:name="android.permission.READ_MEDIA_AUDIO" />\n    <uses-permission android:name="android.permission.READ_EXTERNAL_STORAGE" android:maxSdkVersion="32" />#' "$M"
grep READ_ "$M"
# Mini player na notificacao: permissao 13+ e foreground service de midia (idempotente)
grep -q POST_NOTIFICATIONS "$M" || sed -i 's#<uses-permission android:name="android.permission.INTERNET" />#&\n    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />\n    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />\n    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK" />#' "$M"
grep -q PlaybackService "$M" || sed -i 's#</application>#    <service android:name=".PlaybackService" android:exported="false" android:foregroundServiceType="mediaPlayback" />\n</application>#' "$M"
grep foregroundServiceType "$M"
# Atualizador: instalar APK baixado (Android 8+ exige a permissao REQUEST_INSTALL_PACKAGES)
grep -q REQUEST_INSTALL_PACKAGES "$M" || sed -i 's#<uses-permission android:name="android.permission.INTERNET" />#&\n    <uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES" />#' "$M"
grep REQUEST_INSTALL_PACKAGES "$M"
pip install pillow
python3 make_icons.py
npx cap sync android
