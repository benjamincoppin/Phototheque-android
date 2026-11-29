#!/bin/bash
# Démarre l'appli comme si l'utilisateur était connecté, puis récupère le journal d'erreurs.
set -x
APK=app/build/outputs/apk/debug/app-debug.apk
PKG=fr.phototheque.app
adb install -r -g "$APK"
adb logcat -c
# Réglages simulés (connexion déjà faite)
cat > /tmp/phototheque.xml <<'X'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="server">https://photos.example.invalid</string>
    <string name="token">test</string>
    <long name="baseline" value="0" />
</map>
X
adb push /tmp/phototheque.xml /data/local/tmp/phototheque.xml
adb shell run-as $PKG mkdir -p shared_prefs
adb shell "cat /data/local/tmp/phototheque.xml | run-as $PKG sh -c 'cat > shared_prefs/phototheque.xml'"
adb shell run-as $PKG ls -la shared_prefs
adb shell am start -W -n $PKG/.MainActivity
sleep 15
adb shell am start -W -n $PKG/.SettingsActivity
sleep 5
adb shell am start -W -n $PKG/.PickActivity
sleep 8
adb shell am start -W -n $PKG/.ViewerActivity
sleep 4
adb shell am start -W -n $PKG/.MainActivity
sleep 6
adb logcat -d -v time > logcat-complet.txt
grep -E "AndroidRuntime|FATAL|fr.phototheque" -A40 logcat-complet.txt > logcat-erreurs.txt || echo "aucune erreur" > logcat-erreurs.txt
exit 0
