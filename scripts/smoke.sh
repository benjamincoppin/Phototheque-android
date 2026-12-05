#!/bin/bash
# Démarre l'appli comme si l'utilisateur était connecté, puis récupère le journal d'erreurs.
set -x
APK=app/build/outputs/apk/debug/app-debug.apk
PKG=fr.phototheque.app
adb install -r -g "$APK"
# Faux serveur local, joignable depuis l'émulateur à l'adresse 10.0.2.2
php -S 0.0.0.0:8111 -t scripts/testsite scripts/fakeapi.php > fakeapi.log 2>&1 &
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
# ---- Tri en deux colonnes avec reconnaissance des visages ----
tap_text() {  # touche l'élément affichant ce texte
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
  B=$(adb shell cat /sdcard/ui.xml | tr '>' '\n' | grep -F "text=\"$1\"" | head -1 | grep -oE 'bounds="\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]"' | grep -oE '[0-9]+')
  set -- $B
  [ -n "$4" ] && adb shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 ))
}
tap_contains() {  # touche le premier élément dont le texte contient ce morceau
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
  B=$(adb shell cat /sdcard/ui.xml | tr '>' '\n' | grep -F "$1" | grep -oE 'bounds="\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]"' | head -1 | grep -oE '[0-9]+')
  set -- $B
  [ -n "$4" ] && adb shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 ))
}
adb shell mkdir -p /sdcard/Pictures/Test
for f in scripts/testsite/photos/*; do
  adb push "$f" /sdcard/Pictures/Test/
  adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d "file:///sdcard/Pictures/Test/$(basename "$f")" > /dev/null
done
sleep 5
adb shell content query --uri content://media/external/images/media --projection _display_name | tail -8
adb shell am start -W -n $PKG/.TriActivity
sleep 40
adb exec-out screencap -p > shot-8-tri-photo1.png
# Balayage vers la droite (garder)
adb shell input swipe $((W/4)) $((H*45/100)) $((W*95/100)) $((H*45/100)) 350
sleep 3
adb exec-out screencap -p > shot-9-tri-photo2.png
# Balayage vers la gauche (écarter)
adb shell input swipe $((W*3/4)) $((H*45/100)) $((W*5/100)) $((H*45/100)) 350
sleep 120
adb exec-out screencap -p > shot-10-tri-photo3.png
tap_contains "Trier automatiquement"
sleep 2
adb exec-out screencap -p > shot-10b-tri-auto.png
tap_text "Trier"
sleep 3
adb exec-out screencap -p > shot-10c-tri-resume.png
adb logcat -d -s PhotoTri:I | tail -20 > logcat-tri.txt || true
# Aperçu d'une vidéo dans le tri : on ouvre le tri sur la seule vidéo de test
adb shell am force-stop $PKG
VID=$(adb shell content query --uri content://media/external/video/media --projection _id:_display_name | grep VID_test | grep -oE '_id=[0-9]+' | head -1 | cut -d= -f2)
echo "vidéo de test : $VID"
if [ -n "$VID" ]; then
  adb shell am start -W -n $PKG/.TriActivity --ela ids $VID
  sleep 3
  adb exec-out screencap -p > shot-12-video-debut.png
  sleep 4
  adb exec-out screencap -p > shot-13-video-lecture.png
fi
# Album « À taguer » et sélection multiple
adb shell am start -W -n $PKG/.AlbumActivity --ei album_id 0 --ez album_untagged true --es album_name Taguer
sleep 6
tap_text "Sélectionner"
sleep 2
adb shell input tap $((W/4)) $((H*45/100))
adb shell input tap $((W*3/4)) $((H*45/100))
sleep 2
adb exec-out screencap -p > shot-11-selection.png
cp fakeapi.log logcat-fakeapi.txt || true
adb logcat -d -v time > logcat-complet.txt
grep -E "AndroidRuntime|FATAL|fr.phototheque" -A40 logcat-complet.txt > logcat-erreurs.txt || echo "aucune erreur" > logcat-erreurs.txt
exit 0
