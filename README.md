<p align="center">
  <img src="docs/assets/logo.svg" alt="Replaybox" width="320">
</p>

<p align="center">
  <a href="https://github.com/ouro84/replaybox/releases/latest"><img src="https://img.shields.io/github/v/release/ouro84/replaybox?label=version" alt="Dernière version"></a>
  <a href="https://github.com/ouro84/replaybox/actions/workflows/healthcheck.yml"><img src="https://img.shields.io/github/actions/workflow/status/ouro84/replaybox/healthcheck.yml?label=sant%C3%A9%20des%20API" alt="Santé des API"></a>
  <a href="LICENSE.md"><img src="https://img.shields.io/badge/licence-PolyForm%20Noncommercial-blue" alt="Licence PolyForm Noncommercial 1.0.0"></a>
  <img src="https://img.shields.io/badge/Android%20TV%2C%20t%C3%A9l%C3%A9phone%2C%20tablette-8.0%2B-3DDC84?logo=android&logoColor=white" alt="Android TV, téléphone, tablette 8.0+">
  <img src="https://img.shields.io/badge/Kotlin-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin">
</p>

# Replaybox

Replaybox regroupe le replay de TF1+, France TV, M6+, RMC+, Arte et TV5MONDE+ dans une seule app Android, sans pub, avec 24 Chaînes en direct, plus celles de ta région et de ton territoire. La même app tourne sur une TV, un téléphone ou une tablette.

Les diffuseurs n'intègrent pas leurs pubs dans les vidéos de replay : c'est leur lecteur qui les ajoute pendant la lecture. Replaybox lit directement les flux vidéo, donc aucune pub n'apparaît. Rien n'est bloqué ni sauté, il n'y a simplement rien à bloquer (constat fait en novembre 2026 : pas de marqueur de pub dans les flux, et des durées identiques à la diffusion TV). Le direct, lui, est la Chaîne telle qu'elle est diffusée, pubs comprises.

## Ce que fait l'app

- Le replay de 18 Chaînes : TF1, TMC, TFX, TF1 Séries Films, LCI, France 2, France 3, France 4, France 5, franceinfo, M6, W9, 6ter, Gulli, les programmes originaux M6+, RMC+, Arte et TV5MONDE+.
- Le direct de 24 Chaînes, avec le programme en cours : les cinq Chaînes de France TV, Arte, LCP, TV5MONDE, France 24, LCI, TF1, TMC, TFX, TF1 Séries Films, NOVO19, L'Équipe, M6, W9, 6ter, Gulli, BFM TV, RMC Story, RMC Découverte et RMC Life.
- Ta région de France 3 et ton territoire de La 1ère, en direct et en replay : chaque Profil choisit les siens dans Paramètres, puis Direct. Le direct d'un territoire n'apparaît que si France TV l'autorise là où tu es.
- Dans le lecteur du direct, on zappe avec Haut et Bas ou CH+ et CH−, on met en pause et on revient en arrière : jusqu'à 4 heures sur France TV, Arte, TV5MONDE, France 24, TF1, TMC, TFX et TF1 Séries Films, une ou deux minutes ailleurs. « Recommencer » reprend le programme à son début quand il est encore dans ce délai.
- Sur la TV, on ouvre une Chaîne en tapant son numéro TNT sur la télécommande, depuis un direct, l'Accueil ou l'écran « Direct ».
- Depuis un direct, on ajoute le Programme en cours aux Favoris et on marque l'Épisode comme vu, quand l'app le reconnaît avec certitude dans le replay. Un réglage, éteint au départ, le marque tout seul à 80 %.
- Un accueil par Chaîne et par Genre, avec en tête le rail « À suivre » (Épisodes en cours et nouveaux Épisodes des Programmes que tu as épinglés).
- Une recherche sur toutes les Chaînes à la fois, et une grille « Tout voir » par Genre.
- La reprise de lecture là où tu t'es arrêté, « Marquer comme vu » pour un Épisode ou une Saison entière (touche MENU ou OK appuyé longtemps sur la TV, bouton ⋮ sur téléphone et tablette) et l'enchaînement automatique sur l'Épisode suivant.
- Des badges sur les Épisodes : « Hier soir », « Nouveau », « Plus que N jours » avant expiration.
- Les sous-titres français activés par défaut, l'audiodescription quand le diffuseur la propose. L'app retient ensuite le dernier choix (activés ou non, et leur type).
- Un mode dégradé : si un diffuseur ne répond pas, l'app affiche le dernier catalogue connu, avec sa date.
- La pause automatique quand une autre app prend le son (un appel, une vidéo lancée ailleurs).
- Sur téléphone et tablette, la vidéo continue dans une petite fenêtre quand tu quittes l'app, et le son continue écran éteint, avec les commandes sur l'écran verrouillé.
- Sur téléphone et tablette, tu peux télécharger un Épisode ou une Saison (menu ⋮) et les regarder sans réseau, depuis « Téléchargements ». Un Épisode téléchargé s'efface seul une fois vu ou à la fin de son replay, et au bout de 72 heures pour Arte. RMC+ et TV5MONDE+ ne se téléchargent pas.
- Sur téléphone et tablette, tout se fait au doigt, en portrait comme en paysage. Un téléphone tenu droit a sa propre mise en page, avec une barre en bas. Dans le lecteur, la vidéo passe en haut, avec les Épisodes de la Saison ou les Chaînes dessous, et « Plein écran » tourne en paysage même si la rotation est verrouillée. Un tap met en pause ou relance la lecture (les contrôles s'affichent à la pause), un double-tap à gauche ou à droite recule ou avance de 10 s, et la barre de lecture se fait glisser. En direct, on change de Chaîne en balayant l'écran vers le haut ou vers le bas. La recherche passe par le clavier du téléphone, et débrancher le casque met la lecture en pause. Sur un téléphone couché, l'écran TV est mis à l'échelle pour tenir en entier ; une tablette garde la mise en page TV, sans les marges prévues pour les téléviseurs.

## Comptes

- France TV, Arte et TV5MONDE+ : aucun compte, en replay comme en direct. Le direct de France 24, de LCI et de BFM TV s'en passe aussi.
- TF1+ : un compte TF1+ (gratuit). TF1 l'exige pour la plupart des Programmes depuis début 2026, quelques-uns se lisent encore sans. Il ouvre aussi le direct de TF1, TMC, TFX, TF1 Séries Films, NOVO19 et L'Équipe.
- M6+ : un compte M6+ (gratuit), obligatoire pour lire, en replay comme en direct (M6, W9, 6ter et Gulli).
- RMC+ : un compte RMC+ (gratuit), obligatoire pour le replay et pour le direct de RMC Story, RMC Découverte et RMC Life. Sans lui, le replay de RMC+ n'apparaît pas.

Tu te connectes dans Paramètres, puis TF1+, M6+ ou RMC+. Tes identifiants sont stockés chiffrés sur l'appareil (Keystore Android) et ne partent que vers le diffuseur concerné. Les contenus que le diffuseur réserve à ses offres payantes restent inaccessibles.

## Paramètres

On y accède par le menu à gauche de l'accueil.

- Sous-titres : taille du texte (Normal, Grand, Très grand) et fond (Contour, Semi-opaque, Opaque), avec un aperçu en direct. Le même réglage existe dans les options du lecteur.
- Direct : ta région, ton territoire et le marquage automatique comme « vu ».
- TF1+, France TV, M6+, RMC+, Arte et TV5MONDE+ : le compte s'il en faut un (connexion, déconnexion) et la Santé du diffuseur. La Santé croise la vérification automatique de la nuit (le badge « santé des API » en haut de cette page) et ce que ton appareil a constaté lui-même.
- À propos : la version installée et la recherche de mise à jour.

## Installation

Il te faut un appareil Android 8.0 ou plus récent, TV, téléphone ou tablette (l'app est testée sur une Bbox Android TV 11 et un Pixel 7), et une connexion en France : les diffuseurs bloquent leurs flux depuis l'étranger.

### À la main

1. Télécharge le fichier `replaybox-X.Y.Z-release.apk` de la [dernière version](https://github.com/ouro84/replaybox/releases/latest).
2. Sur un téléphone ou une tablette, fais l'étape 1 depuis son navigateur, puis ouvre le fichier téléchargé.
3. Sur une TV, copie-le au choix avec :
   - une clé USB et un gestionnaire de fichiers sur la TV ;
   - l'app Downloader, avec le lien de l'APK ;
   - adb depuis un ordinateur : `adb install -r replaybox-X.Y.Z-release.apk`.
4. Android te demande d'autoriser l'app qui installe (navigateur, gestionnaire de fichiers, Downloader) à installer des applications inconnues : accepte.

Ensuite l'app se met à jour toute seule. À chaque lancement, elle regarde s'il existe une version plus récente et la télécharge. Un bandeau « Mise à jour X.Y.Z prête » apparaît alors en haut de l'accueil, avec un bouton « Installer ». La première fois, Android te demande d'autoriser Replaybox à installer des applications : accepte, relance l'app (Android la ferme à ce moment-là) et appuie à nouveau sur « Installer ».

### Si tu avais déjà Replaybox avant 1.1.2

Depuis 1.1.2, l'app s'appelle `io.github.ouro84.replaybox` pour Android, au lieu de `com.replaybox`. Android la voit comme une autre app et l'installe à côté de l'ancienne. Dès que la nouvelle est installée, l'ancienne n'affiche plus que « Replaybox a déménagé », avec un bouton pour la désinstaller. Ouvre la nouvelle avant : à son premier lancement, elle reprend tout de l'ancienne, sur l'appareil même (Profils, Progression, épingles, réglages et comptes TF1+ et M6+). Seule la Synchro est à reconnecter, dans Paramètres > Synchronisation.

L'ancienne doit être en 1.1.1 ou plus pour passer ses données. Si elle est plus ancienne, la nouvelle s'en charge : son accueil affiche « Pour tout reprendre ici : » et un bouton « Mettre à jour l'ancienne Replaybox · Installer ». Appuie dessus et accepte la mise à jour : la nouvelle reprend tout aussitôt et redémarre. Si le bouton n'apparaît pas (pas de réseau, par exemple), installe à la main par-dessus l'ancienne le fichier `replaybox-1.1.1-release.apk` de la [version 1.1.1](https://github.com/ouro84/replaybox/releases/tag/v1.1.1), puis rouvre la nouvelle.

### Avec un agent IA

Si tu as un agent de code sur ton ordinateur (Claude Code, Codex, Gemini CLI...), il peut faire l'installation sur ta TV à ta place avec adb. Il ne peut pas toucher la TV, donc cette partie-là est pour toi. Sur un téléphone, l'installation à la main va plus vite.

Sur la TV :

1. Active les options pour les développeurs : Paramètres > Préférences de l'appareil > À propos, puis appuie 7 fois sur « Build ».
2. Dans Options pour les développeurs, active « Débogage USB » (et « Débogage réseau » ou « Débogage sans fil » si ta TV le propose).
3. Note l'adresse IP de la TV (Paramètres > Réseau et Internet).
4. Vérifie que la TV et l'ordinateur sont sur le même réseau.

À la première connexion, la TV affiche « Autoriser le débogage USB ? » : accepte (en cochant « Toujours autoriser » si tu veux éviter la question la prochaine fois).

Puis donne ce prompt à ton agent, avec l'IP de ta TV :

```text
Installe l'application Android TV Replaybox sur ma TV.

- IP de la TV : 192.168.1.XX
- Vérifie qu'adb est installé. Sinon, installe les Android SDK Platform-Tools.
- Connecte-toi à la TV : adb connect 192.168.1.XX:5555
  Si la connexion est refusée, demande-moi de valider l'autorisation de débogage sur la TV, puis réessaie.
- Récupère la dernière version via l'API GitHub :
  https://api.github.com/repos/ouro84/replaybox/releases/latest
  Télécharge l'asset dont le nom finit par "-release.apk".
- Installe-le : adb install -r <fichier téléchargé>
- Lance l'app : adb shell monkey -p io.github.ouro84.replaybox -c android.intent.category.LEANBACK_LAUNCHER 1
- Ne modifie rien d'autre sur la TV.
```

### Depuis les sources

Il te faut le JDK 17 et le SDK Android (le plus simple : Android Studio).

```sh
./gradlew testDebugUnitTest   # tests
./gradlew assembleDebug       # APK dans app/build/outputs/apk/debug/
```

Ton APK est signé avec ta propre clé de debug, pas celle des versions publiées. Android refuse donc de l'installer par-dessus une version publiée (il faut désinstaller d'abord), et la mise à jour automatique ne pourra pas installer les versions publiées par-dessus la tienne.

## Documentation

- [CONTEXT.md](./CONTEXT.md) : le glossaire du projet (Chaîne, Programme, Saison, Épisode, Flux...).
- [SPEC.md](./SPEC.md) : le fonctionnement des API de chaque diffuseur, tel qu'il a été mesuré.
- [docs/adr/](./docs/adr/) : les décisions d'architecture.
- [PRD.md](./PRD.md) et [ROADMAP.md](./ROADMAP.md) : le produit et ses jalons.

## Avertissement

Replaybox est un projet perso, sans aucun lien avec TF1, France Télévisions, le groupe M6, Arte ou les autres Chaînes citées. Les marques citées appartiennent à leurs propriétaires.

L'app utilise tes propres comptes et lit les flux que les diffuseurs servent à leurs propres applications. Elle ne contourne aucune protection : les vidéos M6+ sont protégées par Widevine, et la licence de lecture est demandée au serveur de M6+ avec ton compte, comme le fait leur app.

Les API des diffuseurs ne sont pas documentées publiquement et peuvent changer du jour au lendemain. Une vérification tourne chaque nuit pour repérer une casse rapidement (badge « santé des API »).

## Licence

[PolyForm Noncommercial 1.0.0](LICENSE.md) : tu peux utiliser, modifier et partager le code à des fins non commerciales. Toute utilisation commerciale est interdite.
