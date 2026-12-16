#!/bin/bash
set -e
mkdir -p www
cp index.html www/index.html
cp splash-logo-white.png www/
npx --yes esbuild cap-entry.js --bundle --minify --format=iife --outfile=www/cap.js
echo '{"appId":"com.meuplayer.app","appName":"Meu Player","webDir":"www"}' > capacitor.config.json
npx cap add android
D=$(dirname "$(find android/app/src/main/java -name MainActivity.java | head -n 1)")
echo "Pasta do app: $D"
cp MusicLibraryPlugin.java YouTubeDownloadPlugin.java MediaNotificationPlugin.java UpdaterPlugin.java DownloadService.java PlaybackService.java MainActivity.java "$D/"
grep -q registerPlugin "$D/MainActivity.java"
grep -q YouTubeDownloadPlugin "$D/MainActivity.java"
grep -q MediaNotificationPlugin "$D/MainActivity.java"
grep -q UpdaterPlugin "$D/MainActivity.java"
grep -q "class DownloadService" "$D/DownloadService.java"
# NewPipeExtractor (download do YouTube) + core library desugaring (minSdk < 33)
BG=android/build.gradle
grep -q jitpack "$BG" || printf '\nallprojects {\n    repositories {\n        maven { url "https://jitpack.io" }\n    }\n}\n' >> "$BG"
AB=android/app/build.gradle
grep -q NewPipeExtractor "$AB" || sed -i "s#dependencies {#dependencies {\\n    implementation 'com.github.teamnewpipe:NewPipeExtractor:v0.26.5'\\n    coreLibraryDesugaring 'com.android.tools:desugar_jdk_libs_nio:2.1.4'#" "$AB"
grep -q coreLibraryDesugaringEnabled "$AB" || sed -i 's#^android {$#android {\n    compileOptions {\n        sourceCompatibility JavaVersion.VERSION_1_8\n        targetCompatibility JavaVersion.VERSION_1_8\n        coreLibraryDesugaringEnabled true\n    }#' "$AB"
grep -q NewPipeExtractor "$AB"
grep -q coreLibraryDesugaringEnabled "$AB"
# Assinatura fixa: no CI (MP_FIXED_KEYSTORE) o debug usa o keystore do segredo,
# ignorando o resolvedor de paths do AGP (que no runner aponta pra outra pasta)
grep -q MP_FIXED_KEYSTORE "$AB" || sed -i 's#^android {$#android {\n    signingConfigs {\n        debug {\n            def ksFixo = new File(System.getProperty("user.home"), ".android/debug.keystore")\n            if (System.getenv("MP_FIXED_KEYSTORE") != null \&\& ksFixo.exists()) {\n                storeFile ksFixo\n                storePassword "android"\n                keyAlias "androiddebugkey"\n                keyPassword "android"\n            }\n        }\n    }#' "$AB"
grep -q MP_FIXED_KEYSTORE "$AB"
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
# Downloads em segundo plano: servico em primeiro plano (dataSync) + wake lock
grep -q 'android.permission.WAKE_LOCK' "$M" || sed -i 's#<uses-permission android:name="android.permission.INTERNET" />#&\n    <uses-permission android:name="android.permission.WAKE_LOCK" />#' "$M"
grep -q 'android.permission.FOREGROUND_SERVICE" />' "$M" || sed -i 's#<uses-permission android:name="android.permission.INTERNET" />#&\n    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />#' "$M"
grep -q FOREGROUND_SERVICE_DATA_SYNC "$M" || sed -i 's#<uses-permission android:name="android.permission.INTERNET" />#&\n    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />#' "$M"
grep -q '\.DownloadService' "$M" || sed -i 's#</application>#    <service android:name=".DownloadService" android:exported="false" android:foregroundServiceType="dataSync" />\n</application>#' "$M"
grep -q DownloadService "$M"
# FileProvider: o template do Capacitor NAO traz, e o atualizador precisa dele
grep -q "FILE_PROVIDER_PATHS" "$M" || sed -i 's#</application>#    <provider android:name="androidx.core.content.FileProvider" android:authorities="${applicationId}.fileprovider" android:exported="false" android:grantUriPermissions="true"><meta-data android:name="android.support.FILE_PROVIDER_PATHS" android:resource="@xml/file_paths"></meta-data></provider>\n</application>#' "$M"
grep FILE_PROVIDER_PATHS "$M"
mkdir -p android/app/src/main/res/xml
if [ ! -f android/app/src/main/res/xml/file_paths.xml ]; then
cat > android/app/src/main/res/xml/file_paths.xml <<'XMLEOF'
<?xml version="1.0" encoding="utf-8"?>
<paths xmlns:android="http://schemas.android.com/apk/res/android">
    <cache-path name="my_cache_images" path="." />
    <files-path name="music" path="music/" />
</paths>
XMLEOF
fi
grep -q cache-path android/app/src/main/res/xml/file_paths.xml
pip install pillow
python3 make_icons.py
npx cap sync android
