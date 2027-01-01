# ROADMAP — Replaybox

Les jalons, chacun livré en APK installable et testable sur la Bbox. Un jalon n'est pas « fait »
tant que son critère d'acceptation n'est pas observé sur le vrai boîtier.

## M0 — « Ça marche »

Squelette Compose for TV booté sur la Bbox, interface `Provider`, **provider TF1 complet** :
catalogue → Programme → Saison → Épisode → Flux → lecture Media3.

- [x] APK sideloadé et lancé sur la Bbox
- [x] Parcours TF1 complet joué ce soir-là, sans pub
- [x] Fixtures de parsing TF1 en place

**Critère** : Arnaud a regardé un programme TF1 depuis Replaybox.

## M1 — « Utile tous les soirs »

- [x] Provider France TV complet
- [x] Cache Room + TTL 12 h + mode dégradé (bannière datée)
- [x] Recherche cross-chaînes (debounce, fusion titre normalisé)
- [x] Favoris + reprise de lecture (Progress)
- [x] Genres canoniques (mapping TF1 GT/SGT + FTV sub_categories)
- [x] **Sous-titres FR activés par défaut**, toggle un appui

**Critère** : une semaine d'usage réel sans ouvrir une app officielle.

## M2 — « Produit »

- [x] Auto-update depuis les GitHub Releases
- [x] Health-check nightly en CI + alerte d'échec
- [x] Polish UX (états d'erreur, spinner de résolution de Flux, écrans vides)
- [x] Releases taggées

**Critère** : Definition of Done du PRD vérifiée en conditions réelles.

## M3 — « Plus de catalogue »

Provider M6+ (sorti de V2) et Index local du catalogue, partagé par TF1 et M6+. Décisions du grilling
du 2026-11-07. L'Index suit l'ADR 0002 : TTL 12 h, ancien Index servi si le refresh échoue. La
nouvelle UI d'exploration (grille « Tout voir », filtres) reste en M4 et s'appuiera sur l'Index.

- [x] **Spike DRM M6+** sur la box, avec le compte d'Arnaud, plateforme `m6group_web` : un Épisode M6
  lu de bout en bout (Gigya → JWT → upfront-token → licence drmtoday) et niveau Widevine confirmé.
  Lecture plafonnée à 720p ou moins : on continue. Aucune licence ou connexion bloquée : M6+ repart
  en V2 (mesures consignées au SPEC) et M3 se réduit à l'Index TF1 et aux Paramètres par Provider.
- [x] **Index générique + TF1** : un seul indexeur Room + FTS (page de catalogue et mapping de Genres
  fournis par chaque Provider), refresh en arrière-plan par pages de 500. Périmètre TF1 : les 5
  Chaînes du groupe (TF1, TMC, TFX, TF1 Séries Films, LCI), Programmes sans replay exclus,
  partenaires exclus. `shows()` TF1 lit l'Index (rangées d'accueil courtes, ordre éditorial TF1).
  Genres fins par SGT_, « Policier & Thriller » par mots-clés sur titre et description (fixture de
  vrais positifs et de pièges). Recherche TF1 locale (préfixe du titre, puis contient, puis replays
  récents), `searchPrograms` en secours tant que l'Index est vide.
- [x] **Paramètres par Provider** : une page par Provider avec son compte quand il en faut un
  (credentials génériques au Keystore Android) et sa Santé. Santé = vérification CI de la nuit
  (`healthcheck.json` sur la branche `status`, lu via `raw.githubusercontent.com`, « inconnue »
  au-delà de 48 h) + état observé sur la box ; le badge prend la pire des deux. Badge dans les
  Paramètres uniquement.
- [x] **Provider M6+ complet** : M6, W9, 6ter, Gulli et originaux M6+ (Paris Première, Téva,
  M6+ Max et podcasts exclus), branché sur l'Index, recherche locale uniquement, intégrales (`vi`)
  seulement, lecture Widevine drmtoday, sonde anonyme dans le health-check nightly.

**Critère** : un soir, depuis la Bbox, Arnaud lit un Épisode M6 ou W9 avec son compte, sous-titres en
place et sans pub ; il trouve par la recherche un Programme TF1 absent des 40 d'avant ; le Genre
« Policier & Thriller » liste des séries TF1 et M6 ; les Paramètres affichent la Santé des trois
Providers.

## M4 — « Design »

Refonte visuelle à partir des maquettes Stitch, cadrée par `PRODUCT.md` (TV 55" à 3 m, WCAG AA avec
contraste texte AAA, voix discrète). Toute donnée affichée (expiration, pistes audio, qualités) doit
d'abord exister dans le `SPEC.md` du Provider concerné.

Décisions du grilling du 2026-11-07 :

- **Fondations d'abord.** Le design system est fait quand `DESIGN.md` n'a plus de section « Not yet
  specified », que tous les écrans (connexions TF1+ et M6+ comprises) lisent les tokens du thème et
  que l'UI tutoie partout. Le focus se prouve par une checklist par écran dans `DESIGN.md` (focus
  initial, cible du Back, focus au retour) vérifiée sur la box, sans tests instrumentés.
- **Sous-titres** : réglage global de l'app, prioritaire sur le style système. Taille (Normal, Grand,
  Très grand) et fond (Contour seul, Bandeau semi-opaque, Bandeau opaque), Grand + semi-opaque par
  défaut. Réglable dans Paramètres > Sous-titres (aperçu en direct) et dans les Options du lecteur.
- **Paramètres** : liste puis page, dans l'ordre Sous-titres, TF1+, France TV, M6+, À propos
  (version, mise à jour, logo).
- **Genres** : entrée du rail de navigation vers une grille 3 × 3 de tuiles texte ; chaque tuile
  ouvre la grille « Tout voir » (6 affiches par ligne, récence puis titre, chips de groupe de
  Chaîne). Carte « Tout voir » au bout des rails d'accueil tronqués seulement. France TV y figure
  avec son cache, sans Index dédié. Jeunesse devient exclusif (aucun autre Genre), son rail reste à
  l'accueil. Policier & Thriller TF1 : SGT natifs seuls pour les films ; pour les séries, un
  mot-clé dans le titre ou deux dans le synopsis.
- **Badges de fraîcheur** : un seul par Épisode, par priorité « Dernier jour » / « Plus que N
  jours » (≤ 7 j), « Hier soir » (veille, à partir de 18 h), « Nouveau » (< 48 h). « Inédit » est
  abandonné tant qu'aucun Provider ne l'expose. Pastille texte sans ambre. Un badge n'existe pour
  un Provider qu'après mesure au `SPEC.md`, sans requête supplémentaire par Épisode. Sur une carte
  « À suivre » en cours, seule l'expiration s'affiche ; un nouvel Épisode porte son badge. Un Épisode expiré sort d'« À suivre » et des listes.
- **« À suivre »** remplace Reprendre : Épisodes en cours et prochain Épisode non vu de chaque
  Programme épinglé, par événement le plus récent. Les épinglés se rafraîchissent en arrière-plan
  au-delà de 12 h. La fiche Programme propose Reprendre, sinon le prochain non vu, sinon le premier
  Épisode. Épisode suivant s'affiche à 10 s de la fin et passe d'une Saison à la suivante.
- **Recherche** : clavier alphabétique intégré à gauche, résultats à droite (requête, chips Chaîne
  et Genre, meilleur résultat sur titre exact ou préfixe, grille de 4). Recherche dès 1 caractère,
  filtres seuls possibles, état complet restauré au retour.
- **Logo** : bannière launcher et icône adaptative, choisies sur trois pistes ; dans l'app, le logo
  n'apparaît que sur « À propos ».
- Release intermédiaire après les sous-titres, release finale en fin de jalon. Les cases se cochent
  après vérification sur la box ; le critère se valide par Arnaud, sur le canapé.

Fondations :

- [x] Design system Compose for TV (couleurs, typo, formes, focus) documenté dans `DESIGN.md`
- [x] États de focus D-pad lisibles à 3 m sur tous les écrans, focus initial défini partout
- [x] Lisibilité des sous-titres réglable (taille, fond)
- [x] Logo et bannière launcher

Accueil & navigation :

- [x] Rail de navigation latéral (Accueil, Genres, Recherche, Paramètres)
- [x] Billboard « à la une » avec action Reprendre
- [x] Rail « À suivre » en tête d'accueil (Épisodes en cours et nouveaux Épisodes des Programmes épinglés)
- [x] Fond dynamique tiré du visuel focalisé
- [x] Grille « Tout voir » par Genre

Catalogue (dettes M3) :

- [x] Genres TF1 corrigés (Policier & Thriller sans faux positifs connus)
- [x] Jeunesse exclusif (plus de programmes enfants dans Séries)
- [x] Images M6 mesurées sur la box (rail affiché en moins de 1 s, cache chaud)

Épisodes enrichis :

- [x] Badges de fraîcheur (Hier soir, Nouveau, J-n avant expiration)
- [x] État de Progression sur chaque Épisode (non commencé, % vu, vu)
- [x] « Marquer comme vu »
- [x] Prochain Épisode non vu proposé sur la fiche Programme

Lecteur complet :

- [x] −10 s / +10 s, recommencer
- [x] Épisode suivant, avec enchaînement automatique
- [x] Épisode suivant annoncé avant la fin, d'une Saison à la suivante
- [x] Choix de la piste audio et de la qualité
- [x] Vitesse de lecture

Recherche guidée :

- [x] Clavier à l'écran pensé pour le D-pad
- [x] Filtres rapides par Chaîne et par Genre
- [x] Meilleur résultat mis en avant

**Critère** : une soirée complète sur la Bbox (accueil → reprise → Épisode suivant → recherche)
sans focus perdu, et sous-titres lus confortablement depuis le canapé.

## Dettes M4

Relevées pendant la livraison de M4 (2026-11-07), à traiter avant M5. Mêmes règles : une case se coche
quand le correctif est vérifié sur la box.

- [x] Démarrage à froid : environ 10 s de skeleton avant l'Accueil, 138 frames sautées sur le thread
  principal. Viser l'Accueil affiché en moins de 3 s depuis le cache.
- [x] Avant-premières TF1 (offre payante) listées parmi les Épisodes : les écarter tant que le compte
  n'y donne pas accès.
- [x] Faux négatifs « Policier & Thriller » TF1 après la règle M4 (Sauveur Giordano, Intraçables, Le
  Rebelle…) : relire les cas et compléter la liste d'inclusion.
- [x] Tri de « Tout voir » : la date de première apparition sur la box rend la grille alphabétique au
  premier jour ; trouver un signal de récence mesuré chez les Providers.

## Mobile et tablette (1.0.0)

Décision d'Arnaud du 2026-11-10 : la V1 est livrée, mobile et tablette entrent dans le périmètre (voir
PRD). Une seule APK ; un appareil est « mobile » quand le système ne le déclare pas comme une TV.

**Critère** : une soirée au doigt sur le Pixel (accueil → recherche → Programme → lecture), et la box
inchangée.

- [x] (i) Entrée tactile et navigation : défilement au doigt, appui long = options, menu de gauche sur
  les écrans principaux, recherche au clavier natif, plein écran immersif, paysage (`sensorLandscape`)
  avec l'écran « Tourne l'appareil » en filet (pas observé sur le Pixel : Android 17 y garde l'app en
  paysage, même en écran partagé ; à vérifier sur une tablette qui ignore l'orientation).
- [x] (ii) Player tactile : un tap affiche ou masque les contrôles, double-tap à gauche ou à droite
  pour −10 s / +10 s. Focus audio, box comprise : un appel ou une autre app met en pause et affiche
  les contrôles ; débrancher le casque met en pause sur mobile.
- [x] (iii) Layouts : une classe compacte sous 480 dp de haut (l'écran TV mis à l'échelle sur 540 dp,
  texte à 90 % de sa taille TV) ; la tablette garde le layout TV sans les marges d'overscan.

## Optimisations UX (1.0.1)

Issue #69 (2026-11-10), grilling du 2026-11-11. Des optimisations, pas de nouvelle fonction : livrées
en 1.0.1. Une case se coche quand l'item est vérifié sur la box (et sur le Pixel pour le mobile).

- [x] Mobile : menu de gauche visible sur tous les écrans sauf le player, icônes agrandies (48 dp réels).
- [x] Mobile : flèche retour en haut du menu, et dans les contrôles du player.
- [x] Box et mobile : confirmation « Quitter Replaybox ? » avant de quitter avec Retour.
- [x] Mobile : un tap met en pause ; icône pause/lecture au centre (box aussi) ; bouton Pause/Lecture retiré de la barre (box aussi).
- [x] Mobile : barre de lecture glissable.
- [x] Box et mobile : les sous-titres suivent le dernier choix (activés ou non, et leur type).
- [x] Box et mobile : une image de Programme sur chaque tuile Genre.

## Profils (1.1.0)

Issue #70, grillings du 2026-11-13 et du 2026-12-15. La cible du 2026-12-08 est passée : le repli
s'applique. 1.1.0 livre la clé de signature et les Profils, taguée le 2026-12-19 au soir (le 20 sert
de marge) ; la Synchro passe en 1.1.1. Prérequis : ADR 0003.

Décisions :

- **Profils** : les données actuelles deviennent le Profil « Foyer » (renommable), d'identifiant fixe
  sur tous les appareils pour que la Synchro fusionne les « Foyer » sans doublon ; 5 Profils au plus ;
  avatar = initiale du nom sur une couleur tirée au hasard dans la palette de `DESIGN.md`, sans PIN ni
  restriction de contenu (profils enfants : V2). Écran de choix « Qui regarde ? » (grille d'avatars
  avec leur nom) au démarrage à froid, seulement à partir de deux Profils, focus sur le dernier Profil
  utilisé ; changement depuis l'avatar en tête du menu de gauche ; chaque appareil retient son dernier
  Profil, sans le synchroniser. Par Profil : Progression et vus, épingles, retraits de « À suivre »,
  sous-titres (activés, type, taille, fond), piste audio. Communs à l'appareil : qualité max,
  identifiants des diffuseurs, Téléchargements, Santé.
- **Paramètres > Profils** : créer, renommer (20 caractères au plus ; clavier intégré sur la box,
  clavier natif sur mobile), supprimer avec confirmation, sauf le dernier Profil.
- **Données** : les tables par Profil portent la date de dernière modification et une trace datée des
  suppressions dès 1.1.0, pour que la Synchro n'ait pas à les migrer une seconde fois. La migration Room
  est testée en test unitaire avant d'atteindre la box.
- **Paramètres** : Sous-titres, Profils, Synchronisation, TF1+, France TV, M6+, À propos.
- **Vérification des développeurs Android** : vraie clé de release avec rotation (APK Signature
  Scheme v3) depuis la clé debug actuelle, keystore hors du repo ; builds debug et release signés par
  la nouvelle clé ; `com.replaybox` enregistré sur un compte « distribution limitée » quand ce compte
  existe (obligation en 2027) ; appareils autorisés par QR code.
- Toute UI passe par impeccable et une passe de finition avant d'être poussée. Si l'échéance serre,
  on coupe dans l'ordre : vérification tablette, accents du clavier, finition au-delà de la checklist
  focus.

- [x] Clé de signature de release, rotation depuis la clé debug, mise à jour sans désinstaller sur la
  box et le Pixel (box vérifiée le 2026-12-15, Pixel le 2026-12-17)
- [x] Données des Profils et migration Room (Profil « Foyer »)
- [x] Écran de choix du Profil et Paramètres > Profils (focus D-pad vérifié sur la box)

**Critère** : sur la box, deux Profils gardent chacun leur Progression, leurs épingles et leurs
sous-titres ; la box et le Pixel passent de 1.0.1 à 1.1.0 sans désinstaller.

## Synchro (1.1.1)

Issue #70, ADR 0003. Démarre quand les prérequis Google d'Arnaud sont faits : projet Google Cloud,
client OAuth publié « En production », page de politique de confidentialité si elle est demandée,
compte Android Developer Console (pas-à-pas dans `docs/setup/google-sync.md`).

- **Synchro** : opt-in, un compte Google par foyer, un fichier dans `appDataFolder` (scope
  `drive.appdata`) qui contient tous les Profils, format versionné. La dernière modification gagne
  (`updatedAt`), avec des traces datées pour désépingler, « non vu » et la suppression d'un Profil.
  Lecture au démarrage et au retour au premier plan ; écriture en sortant du lecteur, à chaque épingle
  ou retrait et à chaque réglage ; rien pendant la lecture ; hors réseau, l'écriture attend. Première
  connexion = fusion sans rien effacer ; se déconnecter garde les données locales ; bouton « Effacer
  les données synchronisées ». Connexion : sélecteur de compte Google sur tous les appareils, box
  comprise, avec le même compte. Les identifiants des diffuseurs ne se synchronisent jamais.
  Supprimer un Profil le supprime aussi dans le Drive.
- **Transfert local** (décision Q28) : l'app passera de `com.replaybox` à
  `io.github.ouro84.replaybox` (nom pris dans la vérification des développeurs Android). Android y
  voit une autre app, vide. 1.1.1 apprend à l'ancienne à tout passer à la nouvelle, sur l'appareil
  même : Profils, Progression, épingles, retraits, réglages, Profil courant, qualité max et comptes
  TF1+ / M6+. Jamais par le Drive : la migration repose sur ce transfert, pas sur la Synchro. Chaque
  appareil doit donc passer par 1.1.1 ou plus avant d'installer le nouveau package (SPEC « Transfert
  local »).

- [x] Transfert local vers `io.github.ouro84.replaybox` (permission signature, note sur l'accueil)
- [x] Connexion Google (sélecteur de compte Google sur tous les appareils)
- [x] Client Drive `appDataFolder`
- [x] Moteur de fusion (fixtures de conflits et de suppressions)
- [x] Paramètres > Synchronisation (box et Pixel vérifiés le 2026-12-17)

**Critère** : un Épisode commencé sur la box reprend à la bonne position sur le Pixel, et inversement,
dans deux Profils distincts qui ne se mélangent pas.

## Bascule vers io.github.ouro84.replaybox (1.1.2)

Grilling du 2026-12-17. À partir de 1.1.2, les APK publiés sont `io.github.ouro84.replaybox`.
L'auto-update de `com.replaybox` 1.1.1 télécharge le `-release.apk` de 1.1.2, qu'Android installe à
côté de l'ancienne app. Dès que la nouvelle est installée, l'ancienne n'affiche plus que « Replaybox
a déménagé » et se désinstalle depuis cet écran ; la nouvelle reprend tout à son premier lancement
(transfert local). Le code du transfert
reste dans l'app jusqu'à 2.0 (SPEC « Transfert local »).

- [x] Release de bascule : build par défaut `io.github.ouro84.replaybox`, contrôle du package dans
  `release.ps1`
- [x] Ancienne → nouvelle par l'auto-update (transfert local et « Replaybox a déménagé » vérifiés sur
  la box et le Pixel)
- [x] Repli dans la nouvelle pour une ancienne app d'avant 1.1.1 (proposer sa mise à jour en 1.1.1)
- [x] Note « Reconnecte la Synchro » après le transfert

**Critère** : sur la box et le Pixel, la nouvelle app garde les comptes TF1+ et M6+, les Profils et la
Progression, la Synchro repart sur le nouveau package, et l'ancienne se désinstalle depuis la télé.
Vérifié le 2026-12-21 sur la box (Android TV 11) et le Pixel 7 avec le build de main 26ac4b8 ; le
repli d'avant 1.1.1 (pastille, installeur qui revient dans la nouvelle, transfert) sur un émulateur
Android 14.

## Arte et Direct (1.2.0)

Issues #89 et #90, grillings du 2026-12-15 et du 2026-12-21. Après la bascule (1.1.2). Promesse : zéro
pub ajoutée au replay ; le Direct est la Chaîne telle que diffusée, pubs comprises. Critères d'entrée
d'un Provider : voir `PRD.md`. Plan : `docs/superpowers/plans/2026-12-22-arte-direct.md`.

- **Obligatoire** : replay Arte, lecteur du Direct et huit Chaînes sans compte (France 2, 3, 4, 5,
  franceinfo, Arte et LCP-Public Sénat par France TV ; LCI par TF1+).
- **Si le spike réussit**, chaque Provider jugé séparément : TF1, TMC, TFX, TF1 Séries Films, NOVO19 et
  L'Équipe avec un compte TF1+ ; M6, W9, 6ter et Gulli avec un compte M6+. Réussi = 30 min sans
  coupure sur la box, une pause courte et le zapping ; la SD suffit. Sinon ces Chaînes sont absentes.
- **Direct** : rangée « En direct » sous « À suivre » (masquée si elle est vide) et écran « Direct »
  dans le menu de gauche. Chaînes lisibles seulement, dans l'ordre de la TNT : logo, programme en
  cours, heures et barre d'avancement ; ni grille de programmes ni aperçu vidéo.
- **Lecteur du Direct** : contrôles masqués, Haut/Bas zappent, OK met en pause, Gauche recule de 10 s,
  MENU ouvre les Options ; contrôles affichés, Haut/Bas naviguent. CH+/CH− zappent toujours, balayage
  vertical sur téléphone. La liste boucle ; pendant un zapping rapide seul le bandeau change. Pause et
  retour dans la fenêtre du Flux, sans message ; au-delà, reprise au plus ancien point. « Revenir au
  direct » dès qu'on est en retard. « Recommencer » (#90) quand le début du programme est encore dans
  la fenêtre. Quitter l'app arrête la lecture ; au retour, la Chaîne repart au direct.
- **Profil** : ni Progression, ni « vu », ni « À suivre », ni Synchro. Seule la dernière Chaîne est
  retenue, par Profil et sur l'appareil : le focus y revient, même après un redémarrage.
- **Santé** : la sonde CI de la nuit donne un résultat par Chaîne, à part du replay. Une Chaîne est
  masquée si la sonde a échoué et qu'aucune lecture n'a réussi depuis sur l'appareil ; un statut de
  plus de 48 h ne masque rien.
- **Arte** : une seule Chaîne, Arte Concert compris, dans le nouveau Genre « Concerts & Spectacles ».
  Pas d'Index : premières pages de chaque catégorie en cache, recherche en ligne. Extraits,
  regroupements éditoriaux et festivals exclus. Une page Arte dans Paramètres.
- **Sous-titres** : activés, français complet, sinon sourds et malentendants ; désactivés, les
  sous-titres forcés s'affichent seuls. Les forcés n'apparaissent pas dans les Options.
- **Plus de Chaînes, ensuite** : voir 1.5.0 (touches numériques), 1.6.0 (Chaînes gratuites) et « Après
  la 2.0 » (bouquets payants, Pluto TV et Chaînes FAST).

- [x] Spike Direct TF1 et M6 avec compte, consigné au `SPEC.md`
- [x] `LiveSource`, Direct France TV et LCI
- [x] Lecteur du Direct (zapping, bandeau, fenêtre, « Recommencer »)
- [x] Rangée « En direct », écran et entrée « Direct »
- [x] Sonde CI du Direct et masquage d'une Chaîne en panne
- [x] Provider Arte (catalogue, recherche, Genre « Concerts & Spectacles »)
- [x] Sous-titres et audio Arte, page Paramètres
- [x] Reprise automatique du Direct après une coupure réseau
- [x] Direct TF1 avec compte
- [x] Direct M6 avec compte

**Critère** : sur la box, on zappe France 2, Arte, LCI ; France 2 mise en pause 10 min reprend où elle
s'était arrêtée ; un Épisode Arte se lit avec les sous-titres sourds et malentendants. Même chose sur le
Chromecast avec Google TV des beaux-parents, sinon sur le Pixel.
Vérifié le 2026-12-22 sur la box (Android TV 11) et le Pixel 7 : les 18 Chaînes sur le Pixel, le zapping
et CH+/CH− à la télécommande sur la box, France 2 reprise après 10 min de pause sur la box, un
documentaire Arte avec ses sous-titres malentendants et la reprise après une coupure réseau sur le Pixel.

## Lecteur mobile (1.3.0)

Issues #59 et #60, grilling du 2026-11-13 ; #114, #115 et #119, grilling du 2026-12-23. Le portrait, le
PiP et le son écran éteint ne concernent que le téléphone et la tablette ; #114 et #115 touchent aussi la
box. Ordre : SDK, portrait, PiP, son écran éteint ; #114 en parallèle.

- **SDK d'abord** (#115) : `compileSdk` et Media3 montent dans une PR à part, avant le reste. `minSdk`
  reste à 26 (Android 8) et `targetSdk` à 34 : les vieilles TV et tablettes restent acceptées, et une
  bibliothèque qui exige plus est refusée.
- **Portrait** (#119) : toute l'app suit la rotation et le verrouillage du système, sur téléphone et
  tablette. Revient sur le paysage forcé de la 1.0.0 ; l'écran « Tourne l'appareil » disparaît. Sous
  600 dp de large, une barre en bas (Accueil, Direct, Genres, Recherche) remplace le menu de gauche, et
  Paramètres et Profil passent en haut à droite. Lecteur : vidéo en haut, titre et contrôles dessous, puis
  les Épisodes de la Saison ou les autres Chaînes ; un bouton plein écran passe en paysage, même rotation
  verrouillée. Maquettes impeccable de l'Accueil, du Programme, du lecteur et de la Recherche validées par
  Arnaud avant le code.
- **Marquer comme vu** (#114) : « Marquer la Saison comme vue » et « non vue », avec confirmation, et un
  accès visible pour marquer un Épisode sans connaître la touche MENU ni l'appui long.
- **PiP** : entrée automatique en quittant l'app pendant la lecture (`setAutoEnterEnabled` sur Android
  12+, `onUserLeaveHint` sur Android 8 à 11) et bouton PiP dans les contrôles. Actions lecture/pause et
  ±10 s ; pour le Direct, −10 s, lecture/pause et « Revenir au direct ». Progression sauvegardée sur `ON_STOP` et à la fermeture du PiP. Pas de réglage dans l'app.
- **Son écran éteint** : le player passe dans un `MediaSessionService` (service foreground) avec une
  notification média système, seule exception mobile à la règle « jamais de notification système ».
  Actif par défaut. Fermer le PiP arrête la lecture.
- Un Provider qui refuse l'audio sans surface vidéo est exclu du son écran éteint, sans message.

- [x] SDK de compilation et Media3 à jour, sans changer les Android acceptés
- [x] Maquettes du portrait validées
- [x] Mode portrait : navigation, écrans et lecteur
- [x] Spike DRM consigné au `SPEC.md` : audio sans surface (TF1+, M6+), licence persistante (TF1+,
  M6+), champ `downloadable` de France TV
- [x] Picture-in-picture et bouton PiP
- [x] Player dans un `MediaSessionService`, notification média et son écran éteint
- [x] Marquer une Saison comme vue ou non vue, et accès visible pour un Épisode

Vérifié le 2026-12-30 sur la box (Android TV 11), avec l'APK de publication ou celui de test qui le précède :
installation par-dessus la 1.2.0 avec les données conservées, démarrage à froid inchangé, Direct et replays France TV, TF1+,
M6+ et Arte, menus d'un Épisode, d'une Saison et d'une carte « À suivre », et la dernière case ouverte de M4,
« Épisode suivant annoncé avant la fin », de la Saison 8 à la Saison 9 d'« Un si grand soleil ». Une Saison
marquée vue sur le téléphone l'est aussi sur la box après la Synchro. L'OK long ouvre le menu à la télécommande.

**Critère** : sur le Pixel tenu en portrait, on va de l'Accueil à la lecture d'un Épisode, puis au zapping
du Direct, sans tourner le téléphone, et le plein écran ne coupe pas la lecture ; un Épisode passe en PiP
au bouton Home, puis continue au son écran éteint ; une Saison marquée vue sur le Pixel l'est aussi sur
la box après la Synchro ; l'app démarre et lit un Épisode sur Android 8 ; sur la box, la lecture est
inchangée.

## Hors-ligne (1.4.0)

Issue #62, grilling du 2026-11-13. Téléphone et tablette seulement.

- **Les quatre Providers en hors-ligne complet** (grilling et essai du 2026-12-28) : France TV et Arte en
  clair, TF1+ (24 h) et M6+ avec leur licence persistante. Aucune licence n'est contournée. France TV :
  tous les Épisodes, même ceux qu'elle marque non téléchargeables. Arte : 72 h au plus.
- **Licence TF1+ expirée** : le fichier reste, « Connexion requise » ; nouvelle licence demandée à la
  lecture, et à l'ouverture de « Téléchargements » s'il reste moins de 12 h.
- **File** : un Téléchargement à la fois, repris après une coupure ; 500 Mo gardés libres, jamais de
  suppression pour faire de la place. Une Saison entière se télécharge aussi, après confirmation.
- **Profils** : un seul fichier par Épisode, une liste par Profil qui l'a demandé.
- **Notification** : autorisation Android demandée au premier Téléchargement ; avancement seul, silencieux.
- `DownloadService` Media3, stockage privé de l'app, 720p, Wi-Fi et réseau mobile sans confirmation
  (taille estimée sur le bouton), sous-titres français, pistes française et VO téléchargés avec
  l'Épisode, entrée « Téléchargements » dans le menu mobile.
- Suppression automatique à l'expiration du replay, ou quand l'Épisode devient « vu » pour tous les
  Profils qui l'ont demandé, par la lecture, un marquage ou la Synchro, jamais pendant qu'il est lu. Sans
  date de fin connue (M6+), il reste jusqu'à « vu ».
- **Sans réseau** : l'Accueil et son cache, avec une pastille « Pas de réseau » vers « Téléchargements ».

- [x] Téléchargement France TV (`DownloadService`, sous-titres)
- [x] Téléchargement Arte (72 h)
- [x] Téléchargement TF1+ et M6+, licences persistantes
- [x] Écran « Téléchargements » et suppression automatique

**Critère** : un Épisode France TV lu en mode avion sur le Pixel ; un Épisode TF1+ ou M6+ lu selon son
niveau ; un Épisode vu disparaît des Téléchargements.

Vérifié sur le Pixel : le 2026-12-30, avec l'APK de publication, un Épisode de France TV, de TF1+ et de M6+ lus sans
réseau par Arnaud ; le 2026-12-28, Arte et la suppression automatique, réseau coupé pour Replaybox seul. Vérifié sur la
box le 2026-12-30, avec le même APK : rien n'y change, aucun Téléchargement proposé. Une vraie tablette n'a pas été
essayée.

## Direct, suite (1.5.0)

Issues #102 et #110, grillings du 2026-12-23 et, pour #110, du 2026-12-29.

- **Touches numériques** (#102) : taper le numéro TNT d'une Chaîne l'ouvre, pendant un Direct, sur
  l'Accueil et sur l'écran Direct. Mesuré le 2026-12-31 : la télécommande de la box transmet bien les
  chiffres à l'app (`SPEC.md`, Lecteur du Direct).
- **Favoris et « vu » depuis le Direct** (#110) : ajouter aux Favoris le Programme en cours et marquer
  l'Épisode comme vu, seulement quand le rapprochement avec le replay est sûr. Le marquage automatique
  est proposé dans les Paramètres si ce rapprochement est fiable. C'est une exception à la règle 1.2.0
  « le Direct n'écrit rien dans le Profil ».
  - Sûr : l'identifiant du diffuseur, ou le même Programme à la même heure de début ; jamais le titre seul.
    Mesures au `SPEC.md` : France TV et Arte sûrs, M6+ sûr en première diffusion, TF1+ sûr pour le
    Programme et partiel pour l'Épisode ; LCP, NOVO19 et L'Équipe impossibles.
  - « Vu » : un bouton, plus un réglage automatique par Profil et par appareil, éteint au départ, à 80 %
    du programme regardés. Un Épisode pas encore en replay est retenu 7 jours.
  - Un Favori absent des listes de France TV reste visible, sur tous les appareils.

- [x] Mesure des touches 0 à 9 sur la box, puis zapping par numéro
- [x] Rapprochement du Direct avec le replay, consigné au `SPEC.md` par diffuseur
- [x] Favoris et « vu » depuis le lecteur du Direct

**Critère** : sur la box, taper 1 puis 5 ouvre LCI, depuis un Direct, l'Accueil et l'écran Direct ; une
série en cours de Direct sur France TV s'ajoute aux Favoris et se retrouve sur sa fiche Programme.

Vérifié le 2026-12-31 pour #110, avec des builds de test. Sur la box (Android TV 11) : « Mystery Lane », en
cours sur France 4, ajoutée aux Favoris depuis Options, première des Favoris sur l'Accueil, fiche ouverte sur ses
Épisodes. Sur le Pixel 7 : les deux actions en portrait (France TV, Arte, TF1+ et M6+) et en paysage, rien
pour un film de France TV, un Épisode retenu puis annulé, et le marquage automatique à 80 % d'un Épisode de
France 4 suivi en partie dans la fenêtre réduite. Tablette : sur émulateur seulement. L'arrivée en replay d'un
Épisode retenu n'est vérifiée que par les tests.

Vérifié le 2026-12-31 pour #102 sur la box, avec un build de publication encore numéroté 1.4.0 et des touches envoyées par
adb : 1 puis 5 ouvre LCI depuis un Direct, l'Accueil et l'écran Direct ; 1 seul, 3, 13, OK, Retour et les chiffres
sous Options font ce que dit le `SPEC.md`. Le même jour, Arnaud a validé
les touches numériques avec la télécommande, depuis les trois endroits.

## Plus de Chaînes (1.6.0)

Issue #116, grillings du 2026-12-23 et du 2026-12-31. Chaque diffuseur commence par une mesure au `SPEC.md`
et se juge séparément : celui qui ne remplit pas les critères du `PRD.md` sort du jalon sans le retarder.
La version attend les autres, replays compris. CNews, CStar et T18 sont sortis le 2026-12-31 : leur seul
direct officiel ouvert est sur Dailymotion, qui réserve son flux.

- [x] TV5MONDE en Direct
- [x] France 24 en Direct
- [x] France 3 régions, Direct et replay : une région par Profil
- [x] La 1ère, Direct et replay : un territoire par Profil
- [x] RMC/BFM en Direct
- [x] Replay de RMC+
- [x] Replay de TV5MONDE+

**Critère** : au moins deux nouveaux diffuseurs tiennent 30 min de lecture sur la box, avec leur sonde CI
de nuit.

Vérifié le 2026-12-31 et le 2027-01-01, avec des builds de test. Sur la box (Android TV 11) : TV5MONDE, France 24 et
RMC Story tiennent 30 min, leurs sondes CI passent ; RMC Découverte, RMC Life et le zapping ; Midi-Pyrénées,
arrivée du Pixel par la Synchro et ouverte par 2 puis 8 ; un film de TV5MONDE+, un documentaire et « Castle » de
RMC+. Sur le Pixel 7 : BFM TV 30 min sans compte, Midi-Pyrénées en Direct et en replay, la Nouvelle-Calédonie
en Direct, un Épisode de RMC+, et un Épisode commencé qui disparaît d'« À suivre » sans son compte puis revient
avec lui. Pas essayés : La 1ère lue sur la box, son replay, l'accès depuis l'outre-mer, TV5MONDE+ sur le téléphone,
30 min d'un replay, une tablette.

## Tout le foyer (2.0.0)

Issue #117, grilling du 2026-12-23.

- **Profils enfants** : un Profil enfant ne voit que le Genre Jeunesse ; un code protège la sortie du
  Profil et l'accès aux Paramètres. Un filtre par âge ne suffirait pas : les réponses enregistrées de M6+
  n'en portent pas. Grilling dédié avant de commencer (Direct, recherche, code oublié, Synchro).
- **Fin du transfert local** : le code qui reprend les données de `com.replaybox` est retiré. Aucun
  appareil du foyer n'utilise plus l'ancienne app (confirmé par Arnaud le 2026-12-23).

- [ ] Profils enfants
- [ ] Retrait du transfert local depuis `com.replaybox`

**Critère** : sur la box, un enfant ne peut ni ouvrir un Programme hors Jeunesse, ni changer de Profil
sans le code.

## Après la 2.0

- Chaînes de bouquets payants qui publient un flux gratuit officiel (Canal J, MTV…), Pluto TV et Chaînes
  FAST : à trancher.

Non retenu : Fire TV (décision du 2026-12-23). La Synchro passe par les services Google Play, absents de
ces appareils, et Google refuse la connexion par code pour `drive.appdata`.
