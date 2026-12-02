#!/bin/bash
# Démarre l'appli comme si l'utilisateur était connecté, puis récupère le journal d'erreurs.
set -x
APK=app/build/outputs/apk/debug/app-debug.apk
PKG=fr.phototheque.app
adb install -r -g "$APK"
# Faux serveur local, joignable depuis l'émulateur à l'adresse 10.0.2.2
php -S 0.0.0.0:8111 scripts/fakeapi.php > fakeapi.log 2>&1 &
sleep 1
curl -s http://127.0.0.1:8111/api/stats || true
adb logcat -c
# Réglages simulés (connexion déjà faite)
cat > /tmp/phototheque.xml <<'X'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="server">http://10.0.2.2:8111</string>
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
# Captures d'écran : accueil (section Albums), tous les albums, un album
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.MainActivity
sleep 8
adb exec-out screencap -p > shot-1-accueil.png
SIZE=$(adb shell wm size | tail -1 | grep -oE '[0-9]+x[0-9]+'); W=${SIZE%x*}; H=${SIZE#*x}; echo "Écran $W x $H"
adb shell input swipe $((W/2)) $((H*8/10)) $((W/2)) $((H*3/10)) 700
sleep 3
adb exec-out screencap -p > shot-2-accueil-albums.png
adb shell input swipe $((W/2)) $((H*8/10)) $((W/2)) $((H*3/10)) 700
sleep 3
adb exec-out screencap -p > shot-3-accueil-bas.png
adb shell am start -W -n $PKG/.AlbumsActivity
sleep 6
adb exec-out screencap -p > shot-4-albums.png
adb shell am start -W -n $PKG/.AlbumActivity --ei album_id 1 --ez album_folder false --es album_name Jeanne
sleep 6
adb exec-out screencap -p > shot-5-album-jeanne.png
adb shell am start -W -n $PKG/.AlbumActivity --ei album_id 1 --ez album_folder true --es album_name "Vacances"
sleep 6
adb exec-out screencap -p > shot-6-dossier.png
adb shell am start -W -n $PKG/.AlbumActivity --ei album_id 3 --ez album_folder true --es album_name "Dossier vide"
sleep 4
adb exec-out screencap -p > shot-7-dossier-vide.png
cp fakeapi.log logcat-fakeapi.txt || true
adb logcat -d -v time > logcat-complet.txt
grep -E "AndroidRuntime|FATAL|fr.phototheque" -A40 logcat-complet.txt > logcat-erreurs.txt || echo "aucune erreur" > logcat-erreurs.txt
exit 0
