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

L'ancienne clé debug (`debug-legacy.keystore`, alias `androiddebugkey`), qui signait jusqu'à 1.0.1 et
reste la première de la lignée de rotation :

- SHA-1 : `6F:E4:B3:BD:62:DC:EC:2E:0E:48:EB:03:6D:6E:62:15:26:35:D9:5F`

**C'est elle que Google voit.** Avec la rotation APK Signature Scheme v3, `PackageManager`
(`GET_SIGNATURES`), que Play services lit pour retrouver le client OAuth, renvoie le **plus ancien**
signataire de la lignée, pas la clé de release. Mesuré sur la Bbox le 2026-12-17 : avec les seuls
clients au SHA-1 de release, le sélecteur échoue en `UNREGISTERED_ON_API_CONSOLE` (« This android
application is not registered to use OAuth2.0 »).

## 1. Projet Google Cloud

Sur https://console.cloud.google.com, crée un projet « Replaybox » avec ton compte Google personnel.

## 2. Activer l'API Google Drive

**À faire avant de créer les identifiants.** Sans elle, la connexion passe mais chaque Synchro
échoue : Drive répond `403 accessNotConfigured` (vu sur la Bbox le 2026-12-17) et la page
Synchronisation dit que Replaybox n'est pas encore configurée chez Google.

1. Dans le projet « Replaybox », ouvre « API et services » > « Bibliothèque ».
2. Cherche **Google Drive API**, ouvre-la et clique **Activer**.
3. Vérifie dans « API et services » > « API et services activés » qu'elle y figure. Une activation
   toute fraîche peut mettre quelques minutes à prendre effet.

## 3. Écran de consentement (Google Auth Platform)

1. Ouvre « Google Auth Platform » (ou « Écran de consentement OAuth ») et configure-le.
2. **Branding** : nom « Replaybox », ton adresse e-mail d'assistance et de contact. Pas de logo : un
   logo déclenche une vérification de la marque par Google.
3. **Audience** : type **External**.
4. **Accès aux données** : ajoute le seul scope `https://www.googleapis.com/auth/drive.appdata`. Il
   est classé non sensible, donc sans vérification Google.
5. Si la console demande une page d'accueil ou une page de politique de confidentialité, note-le : je
   rédigerai la page pour GitHub Pages dans la première PR de la Synchro.

## 4. Identifiants OAuth

Crée deux clients dans « Clients » (ou « Identifiants » > « Créer des identifiants » > « ID client
OAuth ») :

1. **TV et appareils à saisie limitée**, nommé « Replaybox TV ». Il sert à la connexion par code sur la
   box. Google affiche un ID client et un code secret : garde-les dans ton gestionnaire de mots de
   passe et ne les colle pas dans le chat. On décidera dans la PR de connexion comment le build les lit.
   **Plus utilisé depuis le 2026-12-15** : Google refuse le scope `drive.appdata` à la connexion par
   code (mesure dans `SPEC.md` « Google (Synchro) ») ; la box utilise aussi le sélecteur de compte. Le
   client peut être supprimé, et les propriétés `replaybox.oauth.*` de ton `gradle.properties` aussi.
2. **Android** : il sert au sélecteur de compte, sur la box et le téléphone. Il en faut **quatre**, un
   par couple package × empreinte SHA-1 :

   | Client | Package | SHA-1 |
   |---|---|---|
   | « Replaybox Android (ancienne clé) » | `com.replaybox` | `6F:E4:…:D9:5F` (ancienne clé debug) |
   | « Replaybox Android » | `com.replaybox` | `DC:31:…:D1:DE` (release) |
   | « Replaybox Android io (ancienne clé) » | `io.github.ouro84.replaybox` | `6F:E4:…:D9:5F` (ancienne clé debug) |
   | « Replaybox Android io » | `io.github.ouro84.replaybox` | `DC:31:…:D1:DE` (release) |

   Les clients à l'ancienne clé sont ceux qui servent aujourd'hui (voir plus haut) : le SHA-1 de
   release seul ne suffit pas. Ceux à la clé de release restent pour le jour où Play services lirait
   le signataire courant. Depuis 1.1.2, l'app publiée est `io.github.ouro84.replaybox` : ce sont les
   clients « io » qui servent. Les clients `com.replaybox` servent encore à l'ancienne app 1.1.1 tant
   qu'un appareil ne l'a pas remplacée par la nouvelle. Sans client correspondant, la page
   Synchronisation affiche « Replaybox n'est pas encore configurée chez Google » (`SETUP`).

## 5. Passage « En production »

Dans « Audience », clique **Publier l'application** pour passer de « Test » à « En production ». En
mode Test, les jetons expirent au bout de 7 jours et la Synchro se déconnecterait chaque semaine
(ADR 0003). Avec le seul scope non sensible, la publication se fait sans revue.

## 6. Vérification des développeurs Android

1. Crée un compte « distribution limitée » (gratuit) sur la console de vérification des
   développeurs Android : validation en deux étapes et profil de paiement Google, sans pièce
   d'identité.
2. Enregistre le package `io.github.ouro84.replaybox` avec l'empreinte **SHA-256** ci-dessus
   (`com.replaybox` est déjà enregistré par quelqu'un d'autre : c'est la raison du changement de
   package en 1.1.2).
3. Ajoute la box, le Pixel et les autres appareils du foyer (QR code). Vérifie au moment de
   l'inscription le nombre d'appareils autorisés (20 ou 50 selon les pages de Google).

L'obligation s'applique en 2027. Cette étape ne bloque ni 1.1.0 ni 1.1.1.

## Quand c'est fait

Dis-le dans l'issue #70 ou à Claude : la Synchro (1.1.1) démarre dès que les étapes 1 à 5 sont faites.
