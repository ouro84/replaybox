# Prérequis Google de la Synchro (1.1.1)

Pas-à-pas pour Arnaud, à suivre après la sortie de 1.1.0. La Synchro (ADR 0003) a besoin d'un projet
Google Cloud à son nom, de deux identifiants OAuth et, si Google la demande, d'une page de politique
de confidentialité. L'enregistrement de l'app auprès de la vérification des développeurs Android est
indépendant de la Synchro, mais il utilise la même clé : il est regroupé ici.

Rien ici n'est payant. Aucune donnée ne passe par un serveur à nous : l'app écrit dans le dossier
caché `appDataFolder` du Drive de l'utilisateur.

## Empreintes de la clé de signature

La clé de release a été créée le 2026-12-15 (`scripts/create-signing-key.ps1`, kit dans
`%USERPROFILE%\.replaybox\signing\`). Elle signe les builds debug et release.

- SHA-1 : `DC:31:96:09:15:79:5B:04:C8:A7:F6:27:11:BC:41:38:53:88:D1:DE`
- SHA-256 : `B8:89:E7:EC:8C:97:B9:23:2D:C6:CE:20:65:C7:67:D5:ED:F5:07:7C:C4:6F:93:6D:68:8E:78:B4:60:6D:D7:86`

Pour les relire : `keytool -list -v -keystore %USERPROFILE%\.replaybox\signing\replaybox-release.jks -alias replaybox`.

## 1. Projet Google Cloud

1. Sur https://console.cloud.google.com, crée un projet « Replaybox » avec ton compte Google personnel.
2. Dans « API et services » > « Bibliothèque », active **Google Drive API**.

## 2. Écran de consentement (Google Auth Platform)

1. Ouvre « Google Auth Platform » (ou « Écran de consentement OAuth ») et configure-le.
2. **Branding** : nom « Replaybox », ton adresse e-mail d'assistance et de contact. Pas de logo : un
   logo déclenche une vérification de la marque par Google.
3. **Audience** : type **External**.
4. **Accès aux données** : ajoute le seul scope `https://www.googleapis.com/auth/drive.appdata`. Il
   est classé non sensible, donc sans vérification Google.
5. Si la console demande une page d'accueil ou une page de politique de confidentialité, note-le : je
   rédigerai la page pour GitHub Pages dans la première PR de la Synchro.

## 3. Identifiants OAuth

Crée deux clients dans « Clients » (ou « Identifiants » > « Créer des identifiants » > « ID client
OAuth ») :

1. **TV et appareils à saisie limitée**, nommé « Replaybox TV ». Il sert à la connexion par code sur la
   box. Google affiche un ID client et un code secret : garde-les dans ton gestionnaire de mots de
   passe et ne les colle pas dans le chat. On décidera dans la PR de connexion comment le build les lit.
   **Plus utilisé depuis le 2026-12-15** : Google refuse le scope `drive.appdata` à la connexion par
   code (mesure dans `SPEC.md` « Google (Synchro) ») ; la box utilise aussi le sélecteur de compte. Le
   client peut être supprimé, et les propriétés `replaybox.oauth.*` de ton `gradle.properties` aussi.
2. **Android**, nommé « Replaybox Android » : package `com.replaybox`, empreinte SHA-1 ci-dessus. Il
   sert au sélecteur de compte, sur la box et le téléphone. Les appareils en Android 8.0 / 8.1 (API
   26-27) voient l'ancienne clé debug : pour eux, un second client Android avec le SHA-1 de cette clé.

## 4. Passage « En production »

Dans « Audience », clique **Publier l'application** pour passer de « Test » à « En production ». En
mode Test, les jetons expirent au bout de 7 jours et la Synchro se déconnecterait chaque semaine
(ADR 0003). Avec le seul scope non sensible, la publication se fait sans revue.

## 5. Vérification des développeurs Android

1. Crée un compte « distribution limitée » (gratuit) sur la console de vérification des
   développeurs Android : validation en deux étapes et profil de paiement Google, sans pièce
   d'identité.
2. Enregistre le package `com.replaybox` avec l'empreinte **SHA-256** ci-dessus.
3. Ajoute la box, le Pixel et les autres appareils du foyer (QR code). Vérifie au moment de
   l'inscription le nombre d'appareils autorisés (20 ou 50 selon les pages de Google).

L'obligation s'applique en 2027. Cette étape ne bloque ni 1.1.0 ni 1.1.1.

## Quand c'est fait

Dis-le dans l'issue #70 ou à Claude : la Synchro (1.1.1) démarre dès que les étapes 1 à 4 sont faites.
