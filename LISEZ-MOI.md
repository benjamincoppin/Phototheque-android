# Photothèque — application Android

Elle te rappelle chaque soir de trier tes nouvelles photos et vidéos. Celles que tu gardes partent sur ton serveur o2switch, et tu peux leur ajouter des tags et des dossiers. Prévue pour Android 11 ou plus récent (ton Xiaomi de 2026 convient).

## Ce que fait l'appli

- **Rappel du soir** : une notification à l'heure choisie (20:30 par défaut) si de nouvelles photos sont à trier.
- **Tri** : un élément à la fois.
  - Glisse **à droite pour garder**, **à gauche pour ignorer**, ou utilise les boutons ✓ et ✕. ↺ annule le dernier choix.
  - Pendant le tri, tu peux cocher des **tags** (Jeanne…) et choisir un **dossier**. Le dossier reste sélectionné tant que tu ne le changes pas.
  - « Tout garder » envoie d'un coup tout ce qui reste.
- **Envoi** :
  - qualité originale, avec la date et la position GPS d'origine ;
  - découpé en morceaux, avec reprise automatique en cas de coupure ;
  - les doublons sont détectés par le serveur ;
  - Wi-Fi uniquement par défaut.
- **Suppression du téléphone** (option dans Paramètres) : seulement après confirmation de la réception par le serveur, et Android te demande de valider.
- **Galerie** : le site s'ouvre directement dans l'appli, déjà connecté. Tu y retrouves les filtres, les dossiers, les tags et la validation des visages (« Est-ce Jeanne ? »).

## Obtenir l'APK

Je n'ai pas pu compiler l'APK dans mon environnement : l'accès aux serveurs de Google était bloqué. Le projet est complet, et deux méthodes simples permettent de le générer.

### Méthode 1 : GitHub, sans rien installer (recommandée)

1. Crée un compte sur github.com si tu n'en as pas, puis un dépôt **privé** (par exemple `phototheque-android`). Il doit être privé, car il contient ta clé de signature.
2. Envoie le contenu du dossier (**Add file › Upload files**, glisse tout le contenu, y compris le dossier `.github`), puis valide (« Commit »).
   - Si le dossier `.github` n'apparaît pas (il est masqué sur certains ordinateurs), fais **Add file › Create new file**.
   - Nomme le fichier `.github/workflows/apk.yml` et colles-y le contenu du fichier du même nom.
3. Ouvre l'onglet **Actions** : la compilation démarre toute seule (environ 5 minutes).
4. Quand c'est vert, clique sur l'exécution, puis télécharge **Phototheque-apk** en bas de la page. C'est un ZIP qui contient le fichier `.apk`.

### Méthode 2 : Android Studio

1. Installe Android Studio (gratuit), puis fais **Open** et choisis ce dossier.
2. Attends la synchronisation, puis va dans **Build › Build App Bundle(s) / APK(s) › Build APK(s)**.
3. L'APK se trouve dans `app/build/outputs/apk/`.

## Installer sur le Xiaomi

1. Copie l'APK sur le téléphone (câble, Drive, e-mail…) et ouvre-le.
2. Autorise l'installation depuis cette source quand HyperOS le demande.
3. Ouvre **Photothèque** et connecte-toi avec l'adresse de ton site (par exemple `photos.tondomaine.fr`), ton identifiant et ton mot de passe.
4. Autorise l'accès aux **photos et vidéos** (choisis « Tout autoriser ») et les **notifications**.
5. **Important sur Xiaomi**, pour que le rappel du soir arrive :
   - Paramètres › Applications › Photothèque › **Économiseur de batterie › Aucune restriction** ;
   - et active **Démarrage automatique**.

Au premier lancement, seules les photos **à partir d'aujourd'hui** sont proposées. Pour trier aussi l'historique, utilise Paramètres › « Proposer aussi toutes les anciennes photos ».

## Mettre à jour l'appli

Si tu changes le code, refais la compilation avec l'une des deux méthodes. La signature reste la même (fichier `app/phototheque.keystore`), donc la nouvelle version s'installe par-dessus l'ancienne sans perdre tes réglages. **Ne perds pas ce fichier.**
