# SPEC — Replaybox V1

Spécification technique du MVP. Le produit : PRD.md. Le vocabulaire : CONTEXT.md (obligatoire).
Les décisions structurantes : docs/adr/.

## Stack

Kotlin, Jetpack Compose for TV, Media3/ExoPlayer, Room, OkHttp + kotlinx.serialization.
minSdk 26 (Android TV 8.0) — appareil de référence : Bbox Android TV 11 (build CALIFORNIE).
Un seul module Gradle, packages sous `com.replaybox.*`.

## Architecture

```
app.ui          Compose for TV (home en rangées, catalogue, player, recherche)
core.model      types du glossaire: Channel, Show, Season, Episode, Stream, Progress, Genre,
                LiveChannel, LiveChannelId, LiveProgramme
core.data       Room: cache catalogue (TTL 12 h) + Progress + Favorites ; LiveCatalog (Direct)
provider.api    interfaces Provider et LiveSource (les seams de test)
provider.tf1    implémentation TF1+
provider.francetv  implémentation France TV
provider.m6     implémentation M6+ (listée seulement avec un compte M6+)
provider.arte   implémentation Arte (anonyme)
provider.rmc    RMC/BFM en Direct, compte RMC+ et replay (listé seulement avec ce compte)
provider.tv5monde  implémentation TV5MONDE+ (session anonyme)
```

```kotlin
interface Provider {
    val channel: Channel
    val listingMaxAgeMs: Long                                // 0 : relu à chaque lancement ; Arte : 12 h ; RMC+, TV5MONDE+ : 24 h
    val listsRecentOnly: Boolean                             // shows() ne donne que le récent (Arte)
    val searchesRemotely: Boolean                            // search() interroge le serveur (Arte, TV5MONDE+)
    suspend fun shows(genre: Genre?): List<Show>
    suspend fun listing(): Listing                           // shows(null) + « complet ? » (Arte, TV5MONDE+)
    suspend fun refineListing(): Listing?                    // le même, mieux regroupé, plus tard (Arte)
    suspend fun currentId(show: ShowId): ShowId              // l'id actuel d'un Programme (Arte)
    suspend fun show(id: ShowId): Show?                      // un épinglé absent du listing (Arte)
    suspend fun seasons(show: ShowId): List<Season>
    suspend fun episodes(season: SeasonId?): List<Episode>   // null = tous
    suspend fun search(query: String): List<Show>
    suspend fun stream(episode: EpisodeId): Stream           // manifest + sous-titres
}

interface LiveSource {                                       // le Direct d'un diffuseur
    val groupId: String                                      // id de ProviderGroups
    suspend fun liveChannels(): List<LiveChannel>            // lisibles seulement, programme en cours compris
    suspend fun liveStream(channel: LiveChannelId): Stream   // une nouvelle signature à chaque appel
}
```

## Provider TF1+

Listing — graphql web à persisted IDs (GET, headers : `referer: https://www.tf1.fr/programmes-tv`
+ UA navigateur). Mesuré le 2026-11-05 : les préfixes courts d'ID sont acceptés ; le client web
envoie aussi la forme complète `id=sha256:<hex>` :
- `id=909c68c0` variables `{}` → catégories racine (GT_SERIES_AND_FICTIONS, GT_MOVIES,
  GT_ENTERTAINMENT, GT_INFOS_MAG_AND_SPORT, GT_YOUTH ; `event: null` avec erreur
  « category MAIN_EVENT not found » est une réponse normale)
- `id=483ce0f` variables `{"context":{"persona":"PERSONA_2","application":"WEB","device":"DESKTOP",
  "os":"WINDOWS"},"filter":{"channel":"tf1"},"offset":N,"limit":N}` → `programs.items[]` (listing
  catalogue, découvert/mesuré 2026-11-05). **Sans `filter`** → le catalogue complet, toutes chaînes
  (mesuré 2026-11-07 : `data.programs.total` = 4685). Comme pour `a6f9cf0e`, **`offset` est un
  index de page** : `limit=500` → pages 0..8 pleines, page 9 = 185 items, page 10 vide (~3,3 Mo
  décompressé par page). Fixture : `tf1_programs_index_page.json`
- `id=e78b188` variables `{"query":…}` → searchPrograms
- `id=b2dc9439` variables `{"query":…}` → searchVideos
- vidéos d'un programme : `id=a6f9cf0e` (mesuré 2026-11-05) variables `{"programSlug":…,"offset":N,
  "limit":20,"types":["REPLAY"],"sort":{"type":"DATE","order":"DESC"}}` → `programBySlug.videos`
  {items, total} (pagination par 20). **`offset` est un index de page, pas d'item** (mesuré
  2026-11-06 sur `profilage`, total 102 : `offset=1,limit=20` → items 20..39 ; `offset=20` → vide).
  Fixture : `tf1_program_by_slug_profilage_last_page.json` (`offset=5`, 2 items)
- détail d'une vidéo + id média interne : hash yt-dlp
  `9b80783950b85247541dd1d851f9cc7fa36574af015621f853ab111a679ce26f` variables
  `{"programSlug":…,"slug":…}` → `videoBySlug.streamId` (id numérique wat)

Fraîcheur des Épisodes (mesuré le 2026-11-07 sur `a6f9cf0e` : jt-20h, les-feux-de-l-amour,
demain-nous-appartient, koh-lanta, profilage, the-voice, sept-a-huit) — `date` (ISO UTC) = début
de la diffusion TV, heure comprise (JT 19:57:51 heure de Paris, Demain nous appartient 19:13, Les
feux de l'amour 10:57) → `Episode.broadcastAt` ; le fonds ancien porte des bouche-trous (Profilage
`2023-09-01T07:00:00Z`). `published` (ISO UTC) = mise en ligne → `publishedAt` (JT : ~40 min après
le début ; feuilletons : égal à `date` ; avant-premières : des jours avant `date`). **Pas de date de
fin** : `playingInfos.remainingDays` est un nombre entier de jours restants, compté par le serveur
au moment de la réponse et arrondi au supérieur (Les feux de l'amour, disponibles 30 jours après
diffusion : 29 pour l'Épisode du 06/11, 7 pour celui du 15/10, à 14 h 48) ; la page tf1.fr et
`videoBySlug` ne portent que ce même compteur. `availableUntil` = `extensions.report.execution.start`
(instant serveur, epoch ns ; à défaut l'horloge de la box) + `remainingDays` × 24 h : **borne
haute**, la fin réelle tombe dans les 24 h qui précèdent (le dernier jour TF1 s'affiche « 1 jour »
et non « dernier jour », mais aucun Épisode n'est masqué trop tôt). `freeRemainingDays` vaut la même
chose, sauf sur les avant-premières (0 : offre payante). `remainingPlayingHours` n'existe que sur la
page web, pas dans le listing. Fixtures : `tf1_program_by_slug_jt_20h_freshness.json`,
`tf1_program_by_slug_feux_de_l_amour_freshness.json`.

Avant-premières (mesuré le 2026-11-07 sur `a6f9cf0e`, 5 846 Épisodes de 13 Programmes :
les-feux-de-l-amour, demain-nous-appartient, ici-tout-commence, plus-belle-la-vie, hpi, jt-20h,
koh-lanta, profilage, the-voice, sept-a-huit, camping-paradis, section-de-recherches, star-academy ;
au plus les 1 200 plus récents par Programme) — les feuilletons quotidiens publient les deux
prochains Épisodes en avant-première (« Avant-première - Les feux de l'amour du 10 novembre 2026 -
Episode 9603 », `date` dans le futur). Le marqueur est le champ **`rights`** : `["BASIC","MAX"]` sur
un Épisode ordinaire, `["MAX"]` seul sur une avant-première (`BASIC` = offre gratuite TF1+,
`accessKey: "basic"`, `type: "FREE"` dans les offres de la page tf1.fr ; `MAX` = offre payante).
`freeRemainingDays == 0` l'accompagne toujours. 9 vidéos sans `BASIC` : les 8 avant-premières des 4
feuilletons (2 chacun) et HPI S04E04 « Cheval de Troie », ancienne avant-première renommée (slug
`avant-premiere-hpi-s04-e04-…`, titre sans le préfixe) restée réservée à l'offre payante : le
préfixe du titre n'est donc pas fiable. Les 5 837 autres portent toutes `["BASIC","MAX"]` et un
`freeRemainingDays` égal à `remainingDays`. En anonyme, `mediainfocombo` répond 403
`PERMISSION_DENIED` à l'avant-première comme à l'Épisode ordinaire (seule différence : la mesure
Médiamétrie `estatS3` vaut `preview` contre `catch-up`) ; `duration` est la durée complète (2 105
s), pas un extrait. La lecture avec le compte gratuit du foyer n'a pas pu être mesurée depuis ce
poste. Le compte du foyer étant gratuit, le parser écarte des listes d'Épisodes toute vidéo dont
`rights` ne contient pas `BASIC` (une vidéo sans champ `rights` est gardée) ; `total` et la
pagination suivent toujours les comptes de TF1. Fixture :
`tf1_program_by_slug_demain_nous_appartient_avant_premiere.json` (une avant-première, un Épisode
ordinaire).

Règle d'affichage (décision d'Arnaud, 2026-11-07) : un Épisode n'est écarté que s'il est réservé à
l'offre payante (`rights` sans `BASIC`) **et** que sa `date` de diffusion est encore à venir, ce qui
est exactement une avant-première. Une ancienne avant-première déjà diffusée mais restée sur `["MAX"]`
(HPI S04E04 « Cheval de Troie », diffusé le 17/09) reste listée.

Ne garder que `type: REPLAY` (les `EXTRACT`/`BONUS` sont hors périmètre). La taxonomie
`GT_*`/`SGT_*` de `program.categories[]` mappe vers les Genres canoniques (table en code ;
chaque programme porte exactement un `GT_` et un `SGT_`, ids `SGT_` en anglais : `SGT_COMEDY`,
`SGT_DRAMA`, `SGT_DOCUMENTARY`… ; Genres = union des deux). Pas de policier/thriller natif TF1 pour
les séries → retombe sur Séries ; `SGT_THRILLER`/`SGT_DETECTIVE` n'existent que sur les films
(`GT_MOVIES`), mesuré 2026-11-07 sur le catalogue complet. « Policier & Thriller » (règle du
grilling M4 du 2026-11-07) : les films ne le reçoivent que de `SGT_THRILLER`/`SGT_DETECTIVE` ; les
séries (`GT_SERIES_AND_FICTIONS`) le reçoivent d'une heuristique de mots-clés sur titre et synopsis
normalisés (`Tf1CrimeKeywords`) : un mot-clé dans le titre, ou au moins deux mots-clés distincts
dans le synopsis (les flexions d'un mot-clé comptent une fois). Deux listes de slugs commentées
corrigent les ratés connus : l'inclusion porte HPI, les séries policières que la règle à deux
mots-clés écartait (Julie Lescaut, Les Experts : Miami, Elsbeth…) et celles de la revue des faux
négatifs ; l'exclusion porte Plus belle la vie (fixture `tf1_crime_cases.json`, avec les pièges vus
sur la box : La desalmada, Twilight, La Ligne verte). Mesuré le 2026-11-07 sur la capture complète
(4687 programmes, 2448 fictions/films du groupe avec replay) : 562 « Policier & Thriller » avec
l'ancienne règle (un seul mot-clé suffisait, films compris ; la mesure M3 du même jour donnait 555
des 2446) → 278 avec la règle M4 (268 séries dont 31 par la liste d'inclusion, 10 films par SGT
natif). Les téléfilms d'un seul Épisode à un seul mot-clé (« Piégée par mon mari »…) sortent du
Genre.

Revue des faux négatifs (mesuré le 2026-11-07, même capture) : les 207 séries du groupe à un seul
mot-clé dans le synopsis et aucun dans le titre, relues une à une. Aucun mot-clé seul n'est assez
fort pour compter double (« enquête » ramène Infidèle, Spirou et Fantasio, Petits secrets en
famille ; « meurtre » La desalmada et Nazaré ; « commissaire » un commissaire-priseur). Deux
mots-clés s'ajoutent, chacun n'ayant ramené que de la fiction policière ou judiciaire : « flic »
(Le Rebelle, Flics, Mercato, Jailbreak, The Fatal Raid) et « juge d'instruction » (À tort ou à
raison, Le Juge, L'Affaire Bruay-en-Artois, Le Prix de la vérité). Écartés après mesure : « police »
(Le Gendre idéal et 14 téléfilms), « traque » (La desalmada), « coupable » (Amours coupables),
« disparition » (Grand Hotel, Sous le soleil de Saint-Tropez), « investigation », « juge » seul
(Clara et son juge), « avocat » (Leverage : Redemption). Vingt séries entrent par la liste
d'inclusion : Sauveur Giordano, Intraçables, Une chance de trop, Noces rouges, Le Mystère de la
chambre jaune, Psycho-Pass, Menace imminente, Norskov, Rien ne t'efface, Carpe Diem, La part du
soupçon, Nightsleeper, Ransom, Mon ange, Au-delà des apparences, Accusé, Indéfendable, Les Liens du
sang, Mammon et Florence Larrieu (juge d'instruction, hors revue : « juge » n'est que dans son
titre). Alice Nevers, Boulevard du Palais, Deux flics sur les docks, La loi selon Bartoli, Panda et
Un flic quittent la liste, la règle les trouve désormais. Restent hors du Genre, jugés limites :
Louis la Brocante, Avocats et Associés, Manipulations, High Class, Le parfum du mensonge, Grand
Hotel, Leverage : Redemption, Return Man, Le JAP, et les téléfilms d'un seul Épisode. Résultat :
268 → 297 séries (252 par la règle, 45 par la liste d'inclusion), soit 307 « Policier & Thriller »
avec les 10 films ; aucune série ne sort.

Jeunesse (`GT_YOUTH`, sous-genres `SGT_THREE_TO_SIX_YEARS`/`SGT_SIX_TO_TEN_YEARS`) : 79
Programmes du groupe, tous sans autre Genre. TF1 range quelques dessins animés en fiction pure
(`GT_SERIES_AND_FICTIONS` + `SGT_SERIES`, aucun signal jeunesse dans le programme) : `pokemon`,
`yu-gi-oh`, `miraculous-chibi` reçoivent Jeunesse par une liste de slugs commentée dans
`Tf1Genres` (fixture `tf1_youth_cases.json`), mesuré le 2026-11-07. Les animés ados (Naruto,
Boruto, One Piece) restent en fiction.

Index TF1 (`CatalogueIndex`, mesuré 2026-11-07) — le listing d'une Chaîne TF1 est sa part de
l'Index : crawl de `483ce0f` sans filtre, 500 par page, offset = index de page, jusqu'à
`data.programs.total` (ou une page vide). Chaque page est tentée 3 fois ; une page en échec fait
échouer tout le crawl (rien n'est écrit, l'ancien Index reste servi). Un doublon entre pages
(dérive d'offset) est gardé une fois. Le crawl est mémorisé 10 min : les 5 Chaînes rafraîchies
d'affilée ne font qu'un crawl. Chaînes du groupe, clé `initialChannel.slug` : `tf1` « TF1 »,
`tmc` « TMC », `tfx` « TFX », `tf1-series-films` « TF1 Séries Films », `lci` « LCI » (2881
Programmes) ; tout autre `initialChannel` (arte, novo19, public-senat…) est écarté, de même que les
programmes à `replay.total == 0`. `replayRecent.total` alimente `Show.recentEpisodeCount`
(départage de la recherche). Saisons, Épisodes et Flux ne dépendent pas de la Chaîne.

Récence de l'Index (tri de « Tout voir », mesuré le 2026-11-07) — **aucune date** dans les items de
`483ce0f` : les seuls champs sont `id`, `slug`, `name`, `editor`, `isFullyDigital`, `mainChannel`,
`initialChannel`, `categories`, `freemium`, `decoration`, `releaseYear` (films seulement),
`replay`/`replayRecent`/`allVideos`/`allVideosRecent` (`total`, des compteurs). La requête persistée
ignore une variable `sort` (`{"type":"DATE","order":"DESC"}`, `ALPHABETICAL`, valeur absurde : même
ordre, aucune erreur), et l'**ordre du listing n'est pas une récence** : éditorial/popularité (Star
Academy, Ici tout commence, Demain nous appartient… puis Doc Martin, dont les Épisodes datent de
2014 ; 18 Programmes à `replayRecent > 0` sur les 50 premiers, 3 sur les 50 suivants). La page
tf1.fr/programmes-tv rend son catalogue côté serveur avec d'autres champs (badge `NEWLY_ADDED`),
hors des requêtes connues. Seul signal : `replayRecent.total` = nombre d'Épisodes replay marqués
`isRecent` dans `a6f9cf0e` (diffusés dans les dernières 24 h environ : sur 13 Programmes, `isRecent`
tombe pile sur les vidéos de moins de 24 h), mais calculé quand TF1 rafraîchit la fiche du
Programme, donc en retard d'un ou deux jours (Le grand concours du jeudi 21:25 et Noël dans les
Alpes du jeudi 13:31 comptent encore le samedi à 17:29 ; une avant-première en ligne compte : Cat's
Eyes). Koh-Lanta (dernier Épisode le mardi) compte 0. `Show.recencyAt` = instant serveur de la
réponse (`extensions.report.execution.start`) quand `replayRecent.total > 0`, sinon null (sans
instant serveur : null) ; le cache garde la plus récente valeur vue, si bien qu'un Programme
reste daté du dernier rafraîchissement où TF1 l'a vu récent. Fixture :
`tf1_programs_index_recency.json` (page 0, 6 Programmes, `extensions` gardé).

Flux — résoudre l'id média interne (`videoBySlug.streamId`) puis suivre la chaîne de
l'**extracteur `wat` de yt-dlp** : `GET https://mediainfo.tf1.fr/mediainfocombo/<streamId>?pver=5010000`
(source de vérité : `yt_dlp/extractor/wat.py`, master @ bc6ff877dd). Sortie : manifest DASH sans
DRM (host `vod-das.cdn-*.diff.tf1.fr` ou `das-q1(-ssl).tf1.fr`, MPD statique à 1 Period, zéro
marqueur pub) + sous-titres dans le manifest. Porter fidèlement, ne pas réinventer.

**⚠️ Dérive mesurée le 2026-11-05** : TF1 exige un compte connecté (token Gigya) pour le replay
depuis ~janvier 2026 — en anonyme, `mediainfocombo` répond `delivery.code=403` avec
`media.error_code=DELIVERY_ERROR` (« Contenu non disponible sur le site », cf. yt-dlp #15647) ou
`PERMISSION_DENIED` (« Permission insuffisante ») selon les paramètres. Le player web affiche
« il vous suffit de vous connecter ». Seule une partie du catalogue reste jouable anonymement
(vérifié : « Les 12 coups de midi », « Le 20h », flux DASH nodrm 200, MPD à 1 Period). Décision
produit du 05/11 : sign-in TF1+ embarqué (M0.5). Les erreurs se mappent : `GEOBLOCKED` → zone,
`PERMISSION_DENIED` / `DELIVERY_ERROR` 403-500 → compte requis, autre → indisponible. En replay, un
blocage de zone ne coûte qu'une demande de Flux : ni nouveau jeton, ni second essai du lecteur.

Chaîne authentifiée (mesurée, validée en lecture réelle le 05/11) :
1. `GET https://compte.tf1.fr/accounts.webSdkBootstrap?apiKey=<gigya key du login web>&pageURL=…
   &sdk=js_latest&sdkBuild=13987&format=json` — dépose les cookies `gmid`/`ucid`, **obligatoires** :
   sans eux `accounts.login` répond `400006 Invalid parameter value` (fixtures
   `tf1_login_missing_cookies.json` / `tf1_login_invalid_credentials.json`).
2. `POST https://compte.tf1.fr/accounts.login` (form Gigya standard : loginID, password,
   sessionExpiration, targetEnv=jssdk, include, APIKey, authMode=cookie…) → `userInfo`
   {UID, UIDSignature, signatureTimestamp}.
3. `POST https://www.tf1.fr/token/gigya/web` {UID, signature, timestamp, **consent_ids**} →
   {token (JWT), ttl}. **Les `consent_ids` sont obligatoires** : liste vide = équivalent
   « cookies refusés » sur le web et le Flux reste verrouillé malgré le compte. Les ids sont
   ceux du registre Didomi du bundle web : `technique-HWZ9HRWz`, `publicite-cidJFbya`,
   `personnali-yf2njgbr`, `mesureda-mn4zfWU6` (Replaybox envoie les 4, état « TOUT ACCEPTER »).
4. `mediainfocombo` avec **le jeu complet de paramètres du player web**
   (context=MYTF1, platform=web, device=desktop, os=linux, osVersion, topDomain, playerVersion,
   productName=mytf1, productVersion) + `Authorization: Bearer <token>` → `delivery.code=200`,
   manifest DASH + `delivery.drms[]` (widevine : license url + headers) quand le contenu est DRM.
   Re-login silencieux à l'expiration du JWT ; sur un refus, régénérer le token une fois. Règles de
   connexion communes à TF1+ et M6+ : voir « Comptes ».

### Comptes (TF1+, M6+ et RMC+)

`AccountSession` porte les règles des trois connexions, pour le replay comme pour le Direct :
- **Enregistrement** : e-mail et mot de passe ne sont enregistrés qu'une fois la connexion réussie. Une
  faute de frappe laisse le compte en place, et n'en crée pas. Quitter la page pendant la connexion
  l'abandonne.
- **Une seule connexion à la fois** : tous les appelants attendent la même, qui continue quand l'un d'eux
  part (zapping). Son résultat est jeté si le compte a changé entre-temps.
- **Refus retenu** : un mot de passe refusé n'est plus renvoyé avant une connexion ou une déconnexion
  dans Paramètres ; un compte bloqué est laissé tranquille 15 min ; tout autre refus de la connexion
  (`REJECTED`), 5 min. La même erreur revient sans réseau, et ne compte qu'une fois dans la Santé. Se
  connecter dans Paramètres interroge toujours le serveur. La mémoire dure autant que le processus.
- **Codes Gigya** (`Tf1Parsers.gigyaFailure`, pour TF1+ et M6+). Seul 403042 est mesuré, sur TF1+. Les
  autres viennent de sources tierces, **non mesurés** ; ne jamais les provoquer sur un vrai compte, il
  finirait bloqué.

  | Code | Sens | Refus |
  |---|---|---|
  | 403042 | e-mail ou mot de passe incorrect | `INVALID_CREDENTIALS` |
  | 401030 (non mesuré) | ancien mot de passe du compte | `INVALID_CREDENTIALS` |
  | 403047 (non mesuré) | identifiant inconnu | `INVALID_CREDENTIALS` |
  | 403120 (non mesuré) | compte bloqué un moment | `ACCOUNT_LOCKED` |
  | 401020, 401021 (non mesurés) | captcha après trop d'échecs | `ACCOUNT_LOCKED` |
  | autre | inconnu | `REJECTED` |

- **Codes RMC+** : voir « Compte RMC+ ».
- **Renouvellement** : l'appelant donne le jeton refusé. Si un autre l'a déjà remplacé, il reçoit le
  nouveau ; un jeton de moins d'une minute n'est pas renouvelé. Limite acceptée : un jeton vraiment
  révoqué dans sa première minute donne `NOT_ALLOWED` ou `REJECTED` jusqu'à la fin de cette minute.
- **Durée** : `exp - iat` comptés depuis la réception sur une horloge monotone, moins une minute. Sans
  `iat` : `exp` contre l'heure de l'appareil. Jeton illisible, ou heure de l'appareil qui ne lui laisse
  pas plus d'une minute : 15 min.

## Provider France TV

Listing — `GET https://api-mobile.yatta.francetv.fr/apps/channels/<slug>?platform=apps`
(france-2, france-3, france-4, france-5, franceinfo) → collections `playlist_program`/
`playlist_mixed` → `items[]` **plats** (label, description, `program_path`, images) — pas de
`items[].item` (corrigé après mesure 2026-11-05). Détail programme :
`GET /apps/program/<program_path>?platform=apps&size=250&page=N` (N = 0, 1, … — voir « Plafond
250 ») → collections étiquetées « Saison N »
(type `playlist_video`) → `items[]` plats avec `si_id`, `season`, `episode`, `duration`,
`type: integrale` ; `/apps/program/meta/<path>` donne `category` + `sub_categories` (→ Genres
canoniques ; mapping natif riche : séries-policieres, thriller, comédie, drame, doc histoire…).
Jeunesse = catégorie `enfants`, exclusive (aucun autre Genre) : 46 Programmes sur les 238 des cinq
listings de Chaîne, aucun ne portait un autre Genre (mesuré le 2026-11-07).

Récence des listings de Chaîne (tri de « Tout voir », mesuré le 2026-11-07 sur les cinq Chaînes) —
les items `program` ne portent **aucune date** (ni `begin_date`, ni date dans `marker_piano`). Les
pages mettent aussi en avant des Épisodes : items `integrale` (et `unitaire`, des films sans
`program_path`) avec `begin_date` (mise en ligne, secondes unix), `broadcast_begin_date`, et le
Programme sous `program.program_path` (jamais de `program_path` au premier niveau). Ils datent
28 des 238 Programmes listés (France 2 5/56, France 3 4/59, France 4 2/50, France 5 8/41,
franceinfo 9/32). `Show.recencyAt` = la plus récente `begin_date` des items `integrale` d'un
Programme, hors collection `live` (l'émission en cours : sa `begin_date` est encore à venir, 2
items sur 144) ; les autres Programmes n'ont pas de date. L'ordre des collections n'est pas une
date : éditorial dans « Magazines », « Info et société », « Divertissements » ; à peu près du plus
récent au plus ancien dans « Séries et fictions » et « Documentaires » de France 2 (comparé au
dernier Épisode de chaque Programme), mais un rang ne se compare pas aux dates des autres
Providers. Fixture : `ftv_channel_france-2_recency.json` (page France 2 du 2026-11-07, toutes les
collections, items élagués).

Détails mesurés le 2026-11-05 (lot 1 M1, fixtures `ftv_*.json`) :
- **Plafond 250** (mesuré 2026-11-06, remesuré le 2026-11-07) : sans `size`, la collection
  principale (« Les émissions » ; les « Saison N » suivent la même pagination : absentes de la
  page 1 de capitaine-marleau) s'arrête à 250 items et `playlist_audio`
  (podcasts) à 200. `size=S` fixe ce plafond **pour ces deux-là** ; les collections thématiques
  (« Histoires de… », « Grand format »… : celles qui portent un `id`) gardent leur taille (≤ 43
  items) quels que soient `size` et `page`. `page=N` est **0-based** (`page=0` = sans `page`) et
  pagine par `S` : la page suivante reprend où la précédente s'arrête, les thématiques s'y
  répètent à l'identique, et une collection épuisée **disparaît** de la page (ca-commence page 2 :
  plus de « Les émissions »). Une même page peut contenir des doublons de `si_id`.
  **`size=2000` est proscrit** : il gonfle aussi les podcasts — « Ça commence aujourd'hui »
  pèse 28,5 Mo (dont 19,5 Mo pour 2000 podcasts, 7,7 Mo pour 498 émissions), soit une String de
  57 Mo qui a fait un `OutOfMemoryError` sur la Bbox (heap 128 Mo). Mesures du 2026-11-07 (octets
  décompressés ; en gzip sur le fil, ca-commence fait 0,6 Mo en page 0 et 1,6 Mo en `size=2000`) :

  | Programme | sans `size` | `size=2000` | `size=250&page=0` / `1` / `2` | intégrales (`si_id` uniques) |
  |---|---|---|---|---|
  | ca-commence-aujourd-hui | 7,7 Mo, 274 | 28,5 Mo, 494 | 8,2 / 8,1 / 4,5 Mo — 250 / 248 / absente | 494 (498 items) |
  | journal-20h00 | 3,0 Mo, 249 | 5,0 Mo, 443 | 3,0 / 2,3 / 0,3 Mo — 250 / 194 / absente | 443 (444 items) |
  | 13h15-le-samedi | 3,3 Mo, 206 | 4,1 Mo, 254 | 3,3 / 0,9 / 0,2 Mo — 250 / 59 / absente | 254 (309 items) |
  | capitaine-marleau | 0,9 Mo, 27 | 0,9 Mo, 27 | 0,9 Mo — Saisons 10/5/5/7, page 1 sans Saison | 27 |

  L'union des pages `size=250` redonne exactement l'ensemble de `si_id` de `size=2000` sur les
  quatre. Replaybox lit donc le détail **par pages de 250** (`page=0`, `1`, … tant qu'une
  collection `playlist_video` revient pleine, 20 pages au plus), décode chaque page en flux
  (jamais de String entière, corps plafonné à 32 Mo) et ne garde que les collections
  `playlist_video` et leurs items `integrale`. Chiffres de 2026-11-06 (`size=2000`) pour mémoire :
  journal-20h00 443, ca-commence-aujourd-hui 495, 13h15-le-samedi 253. Fixtures :
  `ftv_program_ca-commence-aujourd-hui_page0.json` / `_page1.json` (vraies pages `size=250`,
  toutes les collections et tous les items, élagués de `images`/`program`/`channel`/`category`/
  `marker*`/`description`).
- `program_path` peut être préfixé par un slug de **navigation** (`info_nous-les-europeens`,
  `series-et-fictions_series-drame_les-disparus-des-argonnes`) et pas seulement par la chaîne —
  ne jamais déduire la Chaîne du préfixe du path.
- Images : `images[]` = dicts `{urls: {"w:N": url}, type}` (types `vignette_3x4`, `vignette_2x3`,
  `vignette_16x9`, `background_16x9`, `logo`…). Clé `w:0` = image vide, à ignorer ; prendre la
  largeur max de la première forme utile (portrait pour l'affiche, 16x9 pour les vignettes).
- Programmes non numérotés (magazines) : plusieurs collections `playlist_video` **thématiques**
  (« Les Émissions », « Histoires de… ») avec recouvrement — mesuré sur « Ça commence
  aujourd'hui » : 399 intégrales, 274 `si_id` uniques → **déduplication par `si_id`
  obligatoire**. `playlist_audio` (podcasts) et items `extrait`/`article` sont hors périmètre :
  filtrer `type == "integrale"` et ne considérer que `playlist_video`. Modèle de Saisons :
  collections « Saison N » = une Saison numérotée chacune ; sinon **une seule** Saison non
  numérotée regroupant tous les integrales dédupliqués (glossaire : Saison absent quand la
  chaîne ne numérote pas).
- Le champ `login: true` de yatta (épisodes « compte requis » de l'app officielle) **ne bloque
  pas** la résolution anonyme : k7 répond 200 avec URL + sous-titres (mesuré Simon Coleman S4,
  « Ça commence aujourd'hui »). `markers.pub` = config CSAI du player officiel, absente du
  manifest brut — ignorée.

Fraîcheur des Épisodes (mesuré le 2026-11-07 sur journal-20h00, capitaine-marleau, envoye-special,
quelle-epoque ; comparé à « Diffusé le … à … - Disponible jusqu'au … » des pages france.tv de 9
Épisodes) — items `integrale` du détail programme, en secondes unix (UTC) : `end_date` = fin de
disponibilité → `Episode.availableUntil` (identique au site sur les 9 ; JT : mise en ligne + 30 j ;
magazines 6 à 12 mois ; fictions : dates fixes, souvent 23:59:59) ; `2147483647` (« 19/01/2038 »
sur le site, archives du JT) = sans fin → null. `begin_date` = mise en ligne → `publishedAt` (JT :
fin de diffusion + ~2 min ; Capitaine Marleau S4E17 en ligne 8 jours avant sa diffusion ; un
ré-import du catalogue porte la date du ré-import). `broadcast_begin_date` = début de diffusion à la
seconde (JT 19:57:47) → `broadcastAt`, **seulement si `broadcast_channel` est renseigné** : sans
lui (exclusivités web, ré-imports), le site n'affiche pas « Diffusé le » et la valeur est un
bouche-trou (égale à `begin_date`, ou une heure sans rapport) — 23 Épisodes sur 27 pour Capitaine
Marleau, 90 sur 106 pour Envoyé spécial, 2 sur 443 pour le JT. La date affichée (`broadcastDate`)
ne change pas. `content_diffusion_date` (marqueur piano, `DDMMYYYY` sans heure) n'est pas utilisé.
Fixtures : `ftv_program_journal-20h00_freshness.json`, `ftv_program_envoye-special_freshness.json`.

Flux — `GET https://k7.ftven.fr/videos/<si_id>?country_code=FR&capabilities=drm&os=androidtv&offline=false`
→ `video.url` (format `dash`, `drm: false`) → signer via la base donnée dans la réponse
`video.token` (= `https://hdfauth.ftven.fr/esi/TA?format=json`) + `&url=<url encodée>` → `{"url":
<URL signée courte durée>}`. Sans DRM sur les contenus vérifiés.

Sous-titres — mesuré sur 3 épisodes (fiction ancienne, fiction récente, magazine) :
`video.text_tracks` est **toujours vide**. Les sous-titres FR sont **side-loadés** depuis
`meta.subtitles[]` (`{url: *.vtt, lang: "qsm"}` ou `"fra"`) via `MediaItem.SubtitleConfiguration`
(Media3).

Pistes du MPD — mesuré le 2026-11-06 sur 7 titres (fixture
`app/src/test/resources/fixtures/ftv_mpd_tracks.mpd`, tronquée, sans URL signée) : l'en-tête
`manifest_edit … element_remove` ne retire que `mimeType: text/vtt`. Les sous-titres en **WebVTT
dans MP4** (`application/mp4`, `codecs="wvtt"`) restent dans le MPD : `fr` (« Sous-Titres
Français », présent avec la VO) et `qsm` (« Sous-Titres Malentendant », toujours). Audio : `fr`
(rôle `main`), `qaa` (rôle `alternate`, « Audio Originale ») et `qad` (rôle `description`,
« Audio Description »), selon le titre. Vidéo : hauteurs 432 à 1080, sans DRM. Le side-load reste
(décision Q9) : `fra` est normalisé en `fr` par Media3 et dédoublonné avec la piste du MPD.

## Provider M6+

Middleware 6play, plateforme **`m6group_web`** partout (décision Q18) : host
`https://pc.middleware.6play.fr/6play/v2/platforms/m6group_web`. Chaque appel porte
`x-customer-name: m6web` + l'UA navigateur de `Tf1Http.BROWSER_UA`. Tout ce qui suit est mesuré
en **anonyme** le 2026-11-07 (200), sans compte. Code : `provider.m6` (`M6Http`, `M6Parsers`,
`M6Genres`, `M6Channels`, `M6Provider`, `m6CatalogueIndex`, `M6Auth`, `M6AuthApi`). Branché dans
`Providers` **seulement quand un compte M6+ est enregistré** (voir Licence). Spike DRM réussi sur la
box le 2026-11-07 avec le compte d'Arnaud (voir Licence) : M6+ sort en M3.

Listing — `GET {host}/services/6play/programs?limit=100&offset=N&csa=6&with=rights` → tableau JSON
de Programmes. `limit` plafonné à 100 ; **`offset` est un index d'item** (pas de page) ; le total est
dans l'en-tête `x-rest-collection-count` (1288). Un 503 HTML Varnish arrive de temps en temps, et la
pagination par offset dérive un peu (1289 items lus pour 1288) : retry et dédoublonnage par id sont
ceux de `CatalogueIndex`. Champs utilisés : `id`, `title`, `description`, `images[]`,
`service_display.code`, `count.vi`, `neustar.category`, `program_type_wording.code`.
Fixture : `m6_programs_page.json` (12 Programmes élagués aux champs utilisés).

Index M6 (`CatalogueIndex`) — 13 pages de 100, jusqu'au total de l'en-tête (ou une page vide), même
règles que l'Index TF1 (3 essais par page, échec = tout le crawl échoue, mémo 10 min partagé par les
5 Chaînes). Chaînes gardées (décision Q16), clé `service_display.code` : `m6replay` « M6 » (id `m6`),
`w9replay` « W9 » (`w9`), `6terreplay` « 6ter » (`6ter`), `gulli` « Gulli » (`gulli`), `6play`
« M6+ » (`m6plus`). Tout autre service (parispremierereplay, tevareplay, 6playmaxott, podcast…) est
écarté, de même que les Programmes à `count.vi == 0` (872 gardés sur 1286). Pas de compteur
d'Épisodes récents dans le catalogue : `recentEpisodeCount = 0`. Recherche : locale uniquement
(décision Q17).

Récence du catalogue (tri de « Tout voir », mesuré le 2026-11-07, 1287 Programmes dont 870 gardés)
— chaque Programme porte `publication_date_vi` {`date_start_min`, `date_start_max`, `date_end_max`}
(heure de Paris « 2026-11-05 23:13:51 », comme `first_diffusion`), renseigné sur les 870 gardés,
jamais dans le futur (0 au-delà de l'heure de la mesure). `date_start_max` = la plus récente
`publication_date` des vidéos `vi` du Programme (vérifié sur Wanted 28540, Scènes de ménages 829,
Pékin Express 945) : à cause de la réécriture à J+7 (voir Fraîcheur), c'est la mise en ligne du
dernier Épisode (Wanted E6 diffusé le 05/11 à 22:10 → 23:13:51) ou, pour un Programme arrêté, sept
jours après sa dernière diffusion (Pékin Express, finale du 22/05 → 29/05). Réparti sur 305 jours
distincts (122 Programmes en novembre 2026, le plus ancien en 2024). `Show.recencyAt` =
`date_start_max` → instant (fuseau Europe/Paris). Non retenus : `last_clip_publication.date`
(identique sur 866 des 870, plus récente sur les 4 autres ; `publication_date_vi` est propre aux
vidéos `vi`, les Épisodes complets), `update_date` (mise à jour de la fiche : c'est l'**ordre du
listing**, décroissant, sans rapport avec les Épisodes), `first_local_air_date` (première
diffusion du Programme, 710/870), `next_diffusions` (toujours vide). Aucune option `with=` à
ajouter : ces champs viennent déjà avec `with=rights`. Fixture : `m6_programs_recency.json`
(5 Programmes réels élagués).

Ids préfixés `m6:` (routables plus tard par `Providers.resolveShow`) : Programme
`m6:{service}:{programId}`, Saison `m6:{service}:{programId}:{saison ou ""}`, Épisode
`m6:{service}:{clipId}`.

Images — `images[]` = `{external_key, role}` sans URL. Fichier brut :
`https://images.6play.fr/v2/images/{external_key}/raw` (200 anonyme ; `v1` identique). Les variantes
redimensionnées (`?width=…`) exigent un paramètre `hash` signé (403 sans) : on sert le brut. Rôles
mesurés : `portrait` 1000×1500 → affiche (repli `cover` 750×1000) ; `jumbotron` 2732×1536 sans titre
incrusté → fond 16:9 de la Home (`vignette`, même taille, porte le titre). Épisode : `display_image`
(rôle `vignette`).

Genres (`M6Genres`) — union de `neustar.category` (documentaire, serie-policiere, telefilm-drame,
kids…) et `program_type_wording.code` (episode, telefilm, film, emission, dessin-anime,
documentaire). `serie-policiere` et `telefilm-frissons` → Séries + Policier & Thriller ; une
catégorie inconnue de la famille serie/series/telefilm/telenovela → Séries ; `serie-realite` →
Divertissement. `action` (54 Programmes) n'a pas de Genre propre : seul le type (`film`) le classe.
Jeunesse = catégorie `kids`, `tous-petits` ou `teens`, ou type `dessin-anime` (décidé par la
catégorie, jamais par la Chaîne Gulli), exclusive : 77 Programmes gardés, un seul portait un autre
Genre (Zig et Sharko, `kids` + `episode`, M6), mesuré le 2026-11-07. `les-plus-grands` (Gulli) et
les Programmes Gulli sans catégorie ni type restent sans Genre.

Vidéos d'un Programme — `GET {host}/services/{service}/programs/{programId}/videos?csa=6&with=clips,freemiumpacks&type=vi&limit=100&offset=N`,
mêmes plafond, offset d'item et en-tête de total (Pékin Express 945 : 155 → 2 appels).
`type=vi` = Épisodes complets seulement (pas d'extraits `vc`). Numérotation dans
`clips[0].product` : `season`, `episode`, `part_number`, `first_diffusion` (heure de Paris
« 2026-05-22 22:10:00 », affichée « 22/05/2026 »). Id vidéo `clip_13179913`, `duration` en
secondes. L'ordre de l'API n'est pas trié (S16 au milieu de S22). Saisons : numérotées, la plus
récente d'abord ; les vidéos sans numéro vont dans une Saison non numérotée « Épisodes », la seule
pour les magazines et films. Dans une Saison : épisode puis partie croissants. Des saisons sont des
années (`2025`, `2026`). Fixtures : `m6_videos_945_p0.json` / `_p1.json` (offsets 0 et 100, 3 + 2
vidéos, sans assets).

Fraîcheur des Épisodes (mesuré le 2026-11-07 sur Pékin Express 945, Wanted 28540, Scènes de ménages
829, 66 minutes 825, Les sisters 21200 sur Gulli) — `clips[0].product.first_diffusion` = première
diffusion, heure de Paris sans décalage (Wanted 21:10 et 22:10, Scènes de ménages 20:40, 66 minutes
17:05) → `Episode.broadcastAt` (fuseau Europe/Paris, heure d'été comprise) ; absente sur une partie
du fonds (64 vidéos sur 100 de Scènes de ménages) → null. `last_diffusion` = dernière rediffusion
(Gulli : rediffusions du matin), non utilisée. `publication_date` n'est **pas** une date de mise en
ligne : elle est réécrite à J+7 de la diffusion (Wanted E2, diffusé le 29/10 à 21:10, porte
`publication_date` 05/11 22:05, heure de mise en ligne de E3 ; même motif sur Scènes de ménages et 66
minutes) → `publishedAt` null, « Nouveau » retombe sur la diffusion. **Aucune fin de
disponibilité** en anonyme : ni dans la liste des vidéos, ni dans la vidéo seule (appel du Flux),
ni dans le catalogue (`rights` vaut null ; `publication_date_vi.date_end_max` est par Programme) →
`availableUntil` null, pas de badge d'expiration M6. Fixtures : `m6_videos_28540_freshness.json`,
`m6_videos_829_no_diffusion.json`.

Flux — `GET {host}/services/{service}/videos/{clipId}?csa=6&with=clips,freemiumpacks` →
`clips[0].assets[]`. `usp_dashcenc_h264` = DASH CENC (Widevine + PlayReady), `video_quality` `hd`
(1080p) ou `sd` (720p, 540p) ; on prend `hd`, sinon le premier `sd`. `usp_hlsfp_h264` est FairPlay :
ignoré. URL dans `full_physical_path`, sur le redirecteur `lbcdn.6cloud.fr`, signée (`token=` JWT,
`expiration=` epoch ~10 h) et **géo-restreinte** : son paramètre `countries` décode en
`AD|FR|GP|GF|MQ|YT|MC|NC|PF|RE|BL|MF|PM|TF|WF`. Depuis la France, la GET répond 302 vers
`*.cdn.bedrock.tech` puis 200 : MPD statique à 1 Period, zéro marqueur pub, sous-titres TTML dans
le MPD. Les assets figurent aussi dans la liste des vidéos, mais le Flux relit la vidéo seule (URL
fraîche). Fixtures : `m6_video_clip.json` (tokens remplacés par `trimmed`), `m6_video_hls_only.json`
(la même sans DASH : erreur claire, pas un plantage).

Licence — portée de catchup-tv-and-more (`resources/lib/channels/fr/6play.py` @
fa49e5a0c4bfb5f501ac8d5486c5f6465cc16745, `get_login_token` et `get_video_url`), implémentée dans
`M6Auth` / `M6AuthApi`, **mesurée de bout en bout sur la Bbox le 2026-11-07** (compte d'Arnaud saisi
sur la box, logs `M6Auth` / `ReplayboxDrm`) : login Gigya 200, getJwt 200, upfront-token 200 pour
`m6replay` (Pékin Express) **et `w9replay`** (Les Marseillais), licence drmtoday 200 dont le champ
`license` se décode (911 et 1098 octets). Le CDM charge **Widevine L1** (OEMCrypto v16, « I will use
level 1 ») malgré le profil `drm_software` des assets ; décodeur `OMX.Berlin.video_decoder.avc.secure`,
1920×1080 ; lecture PLAYING, sous-titres TTML affichés, aucune pub (l'Épisode démarre à 0:00).
1. `POST https://login-gigya.m6.fr/accounts.login`, form `loginID`, `password`, `apiKey` (clé Gigya
   publique du login web), `format=jsonp`, `callback=jsonp_3bbusffr388pem4`, en-tête
   `referer: https://www.6play.fr/connexion` → réponse JSONP dont on retire l'enveloppe : `UID`,
   `UIDSignature`, `signatureTimestamp` au premier niveau (repli sur `userInfo`). La source ne fait
   **ni webSdkBootstrap ni cookies** (contrairement à TF1+), et le spike confirme qu'il n'en faut
   pas. `errorCode` : voir « Comptes ».
2. `GET https://front-auth.6cloud.fr/v2/platforms/m6group_web/getJwt` avec `x-auth-gigya-uid`,
   `x-auth-gigya-signature`, `x-auth-gigya-signature-timestamp`, `x-auth-device-id`,
   `x-customer-name: m6web`, `x-client-release` → `{token}` (JWT), gardé en mémoire pour
   sa durée (« Comptes » ; re-connexion complète une minute avant sa fin : la signature Gigya est
   horodatée). Le device id
   est un UUID aléatoire tiré une fois par installation (prefs `replaybox_m6_device`, pas un
   secret). Erreurs enregistrées en anonyme le 2026-11-07 : sans device id → 400
   « Missing homeid or deviceid » (`m6_auth_getjwt_no_device.json`), signature invalide → 498
   (`m6_auth_getjwt_rejected.json`).
3. `GET https://drm.6cloud.fr/v1/customers/m6web/platforms/m6group_web/services/{service}/users/{UID}/videos/{clipId}/upfront-token`
   avec `Authorization: Bearer <JWT>`, `x-customer-name`, `x-client-release` → `{token}`. `service`
   = le vrai code de la Chaîne (`m6replay`, `w9replay`, `6terreplay`, `gulli`, `6play`), comme le
   bundle web (`services/${service}/users/${UID}`). La source fige `m6replay`, mais le serveur accepte
   le vrai code de la Chaîne (mesuré : `w9replay` → 200). 401 ou 498 → JWT régénéré une fois, puis échec. JWT invalide enregistré :
   `{"code":"49804",…}` (`m6_auth_upfront_invalid_jwt.json`).
   `x-client-release` = release de l'app web m6.fr mesurée le 2026-11-07 (`6.54.2`, constante
   unique `M6AuthApi.CLIENT_RELEASE` ; la source envoie 5.103.3).
4. Licence Widevine : `POST https://lic.drmtoday.com/license-proxy-widevine/cenc/`, corps = challenge
   brut, en-tête `x-dt-auth-token: <upfront token>`. La réponse est un JSON `{"license": "<base64>"}`
   (clé inputstream de la source `…|R{SSM}|JBlicense`). `Stream.licenseResponseField = "license"`
   (null = corps brut, cas TF1) : le player passe alors par son propre `DefaultDrmSessionManager`
   dont le callback (`UnwrappingDrmCallback` sur `HttpMediaDrmCallback`, URL de licence forcée)
   décode ce champ avant de rendre la licence au CDM. Le manifest 302 vers un autre host :
   `DefaultHttpDataSource` suit les redirections inter-hosts, inter-protocoles autorisées en plus,
   UA navigateur.

Les identifiants ne sont enregistrés (`CredentialStore(context, "m6")`) qu'après le succès des
étapes 1–2 : un mauvais mot de passe ne fait pas apparaître les Chaînes M6. Les logs (`M6Auth`,
`ReplayboxDrm`) ne portent que l'étape et le statut HTTP, jamais e-mail, mot de passe, UID,
signature, device id ou token. Les fixtures de succès `m6_auth_*_shape.json` et
`m6_drmtoday_license_shape.json` restent des **formes tirées de la source** : les réponses réelles
portent des secrets (UID, signature, JWT, licence) et ne s'enregistrent pas telles quelles ; le spike
a confirmé ces formes en lecture réelle (champs lus sans erreur, licence décodée).

Règle d'affichage : Paramètres liste toujours M6+ (« Non connecté » sans compte) ; les 5 Chaînes M6
n'entrent dans `Providers.all` que tant que `M6Auth.hasCredentials()`. `all` est relu à chaque
accès : connexion ou déconnexion valent sans redémarrage ; au retour sur l'Accueil, seules les
Chaînes pas encore rafraîchies par ce process sont rafraîchies. Sans compte, `M6Provider.stream()`
lève l'erreur « compte requis » (le player affiche alors le message M6+). Bannière de cache
périmé : source « M6+ ».

**Épisodes sans leur compte** (M6+ et RMC+, décision d'Arnaud, 2027-01-01) : la Synchro apporte aussi les
Épisodes commencés sur un autre appareil. Sans le compte qu'il demande, un Épisode commencé n'est ni dans
« À suivre » ni en haut de l'Accueil, comme les Favoris (`homeUpNext`, `accountMissing`). Sa Progression reste
enregistrée et synchronisée : il revient dès que le compte est là. Exception : un Téléchargement terminé, dont
la licence court encore, reste affiché, car il se lit sans le compte (`ReplayboxApplication.keptEpisodes`). À sa fin, le
lecteur n'enchaîne que sur un Épisode lui aussi téléchargé (`Offline.goesOn`).

Images : fichiers bruts de 120 à 400 Ko. Coil (`AsyncImage` sans taille explicite) décode à la
taille de la mise en page (contraintes) avec sous-échantillonnage : la mémoire suit la taille de la
carte ou du fond, pas celle du fichier.
Mesuré sur la box le 2026-11-07 (listener Coil des builds debug, `adb logcat -s ReplayboxImage`) :
les fichiers bruts (jusqu'à 478 Ko) portent `Cache-Control: max-age=5184000, public`, donc le cache
disque de Coil les garde 60 jours. App lancée, en descendant les rails de l'Accueil : M6 depuis le
disque médiane 242 ms (max 548 ms, n = 14), réseau 393–630 ms (n = 3), au niveau de TF1 (disque
médiane 289 ms) et de France TV (282 ms) ; un rail se remplit en moins de 1 s, aucun correctif.
Au démarrage à froid, toutes les images (toutes Chaînes) mettent 1 à 2,2 s, pendant un GC soutenu
(gros objets de 6 à 9 Mo) : sujet de démarrage, pas propre à M6.

## Direct

Jalon 1.2.0 (#89, #90). Tout ce qui suit est mesuré en **anonyme** depuis la France le 2026-12-21, de
22:35 à 22:52 UTC, sauf mention « non vérifié ». Les Chaînes qui demandent un compte sont mesurées le
2026-12-22, avec des comptes gratuits, sur la box (Bouygtel4K, Android 11) et un Pixel 7 (Android 17).
Les numéros ne viennent d'aucune API : ils sont dans le code. À partir de 26, ce sont ceux de Replaybox,
pour les Chaînes qui ne sont pas sur la TNT.

| Chaîne (TNT) | Diffuseur, id | Sans compte | Format | Fenêtre |
|---|---|---|---|---|
| TF1 (1), TMC (10), TFX (11), TF1 Séries Films (20) | TF1+ `L_TF1`, `L_TMC`, `L_TFX`, `L_TF1-SERIES-FILMS` | non | HLS clair 720p | 4 h |
| France 2 (2) | France TV `006194ea-117d-4bcf-94a9-153d999c59ae` | oui | DASH clair 1080p | 4 h |
| France 3 (3) | France TV `29bdf749-7082-4426-a4f3-595cc436aa0d` | oui | DASH clair 1080p | 4 h |
| France 4 (4) | France TV `9a6a7670-dde9-4264-adbc-55b89558594b` | oui | DASH clair 1080p | 4 h |
| France 5 (5) | France TV `45007886-f3ff-4b3e-9706-1ef1014c5a60` | oui | DASH clair 1080p | 4 h |
| M6 (6), W9 (9), Gulli (12), 6ter (22) | M6+ `M6`, `W9`, `gulli`, `6T` | manifest oui, licence non | DASH CENC Widevine 1080p | 2 min |
| Arte (7) | France TV `7e3d129e-9c17-4d49-a25e-5e913ba91e35` | oui | HLS AES-128 1080p | 4 h |
| LCP-Public Sénat (8) | France TV `733d60e7-914f-40ed-b296-0ddbc4b6d414` | oui | DASH clair 1080p | 4 h |
| LCI (15) | TF1+ `L_LCI` | oui | DASH clair 720p | 63 s |
| franceinfo (16) | France TV `35be22fb-1569-43ff-857c-99bf81defa2e` | oui | DASH clair 1080p | 4 h |
| NOVO19 (19) | TF1+ `L_NOVO19` | non | DASH clair 1080p | 60 s |
| L'Équipe (21) | TF1+ `L_L-EQUIPE` | non | DASH clair 1080p | 60 s |
| TV5MONDE (26, hors TNT) | France TV `c2b61cd9-4923-44e9-820b-b7365734d507` | oui | DASH clair 1080p | 4 h |
| France 24 (27, hors TNT) | France TV `da9e13f0-42f3-4618-9954-9f5b63e0fe1f` | oui | DASH clair 1080p | 4 h |
| « Ma région » (28, hors TNT, placée après France 3) | France TV, un id par antenne (`FtvRegions`) | oui | HLS AES-128 1080p ; NoA : DASH clair | 61 s |
| « Mon territoire » (29, hors TNT, en dernier) | France TV, un id par antenne de La 1ère (`FtvRegions`) | oui, selon le pays | DASH clair | 61 s |

Arte et LCP-Public Sénat existent aussi dans TF1+ (`L_ARTE`, `L_LCP-PUBLIC-SENAT`, compte exigé), et
Arte publie son propre Direct (720p, 30 min, voir Provider Arte) : le Flux de France TV est retenu.

### Sources et LiveCatalog

`FtvLiveSource` (France 2 à 5, Arte, LCP-Public Sénat, franceinfo, TV5MONDE, France 24), `Tf1LiveSource` (LCI, et six autres
avec le compte TF1+), `M6LiveSource` (quatre, toutes avec le compte M6+) et `RmcLiveSource` (BFM TV, et
trois autres avec le compte RMC+) donnent leurs Chaînes et le programme en cours. Id, nom et numéro sont dans le code ; logo, programme et image viennent
de l'API. `LiveProgramme.title` est le Programme, `subtitle` l'Épisode quand il dit autre chose. Une
réponse sans `items`, ou sans aucune des Chaînes connues de France TV, est un échec, pas un Direct vide.

`LiveCatalog` (`ReplayboxApplication.liveCatalog`) les fusionne par place (`LiveChannel.place`), qui est le
numéro, sauf pour une région, placée juste après France 3 :
- **Liste** : gardée sur l'appareil (SharedPreferences `replaybox_live` : id, nom, numéro, logo, et pour une
  région ou un territoire sa place et son nom court, par source), affichée avant tout réseau. Jamais le programme : il n'est lu qu'en direct.
- **Programme** : il quitte `channels` à son `endAt`, avec ou sans rafraîchissement. Les attentes sont
  coupées à 5 min : une horloge qui saute ne retient pas un programme fini.
- **`refresh()`** : au plus un par minute, échecs compris. Les appels simultanés partagent le même
  rafraîchissement, qui continue quand un écran part. Chaque source s'affiche dès qu'elle répond. Une
  source en échec (son propre timeout compris) garde ses dernières Chaînes, sans programme.
  `refresh(force = true)` ignore la minute et passe après celui en cours (connexion, déconnexion).
- **`keepFresh()`** : à lancer tant qu'un écran montre le Direct. Rafraîchit tout de suite, puis à la
  première fin de programme, et chaque minute tant qu'un programme manque ou qu'une source échoue. Une
  région ou un territoire n'a jamais de programme : il ne relance rien.
- **`stream(id)`** : résout un nouveau Flux à chaque appel, rien n'est gardé. Une Chaîne sortie de la
  liste depuis le lancement reste demandée à sa source. Une Chaîne jamais listée, ou oubliée, est demandée
  à chaque source : la sienne la joue ou dit que son compte manque, les autres répondent
  `UnknownLiveChannelException` sans réseau.
- **`next(id, step)`** : zapping en boucle ; depuis une Chaîne masquée ou sortie de la liste, ses voisines
  par place ; depuis une Chaîne jamais vue, la première en montant, la dernière en descendant.
- **`hidden`** : Chaînes retirées de `channels`, donc du zapping (en panne, voir « Santé du Direct » plus
  bas ; vide par défaut).
- **`forget(ids)`** : retire des Chaînes de la liste et de l'appareil, sans réseau (déconnexion).
- **`now()`** : l'heure à comparer aux programmes.

Comptes : une Chaîne qui exige un compte n'est listée que tant qu'il est enregistré ; la source relit sa
présence à chaque appel, après la réponse du serveur. La liste gardée sur l'appareil est filtrée au
démarrage (`LiveSource.offers`, une lecture du compte en erreur vaut « pas de compte ») : le processus a
pu s'arrêter juste après une déconnexion. Paramètres passe par `LiveAccount`, qui enveloppe le compte du
Provider : connexion réussie → `refresh(force = true)`, déconnexion → compte effacé, puis `forget(ids)`
et `refresh(force = true)`, sans redémarrage et même hors réseau. Les listes sont anonymes : un compte
expiré ou refusé laisse les Chaînes en place. Il se voit à la lecture (`AccountException`), avec un
message par cause (`LiveErrors`) : aucun compte, e-mail ou mot de passe refusé, compte bloqué, connexion
refusée, Chaîne hors des droits du compte, service en panne. Le lecteur ne retente pas un compte refusé
(`accountRefused`).

Accueil et l'écran « Direct » lancent `keepFresh()` tant qu'ils sont affichés et que l'app est au premier
plan (`repeatOnLifecycle(STARTED)`) ; Accueil attend d'abord que ses propres rails soient à l'écran.

Dernière Chaîne (`LastLiveChannels`, `ReplayboxApplication.lastLiveChannels`) : une par Profil, sur
l'appareil seulement (SharedPreferences `replaybox_last_live`, id du Profil → id de la Chaîne), jamais
dans le document de la Synchro. Le lecteur du Direct appelle `played(id)` à la première image de chaque
Chaîne vraiment lue. Un Profil qui disparaît de la liste (supprimé ici, par une Synchro ou pendant que
l'app était fermée) emporte la sienne. `awaitRestored()` attend la lecture du fichier (2 s au plus) :
Accueil et « Direct » ne montrent le Direct qu'après, pour que le focus ne parte pas sur la première Chaîne.

Horloge (`ServerClock`) : l'horloge d'une box peut se tromper de plusieurs minutes. L'en-tête `Date` des
listes de France TV et de TF1+ (plus `Age` s'il est présent) donne l'heure du serveur ; la plus tardive entendue est gardée,
car un cache ne peut que la retarder. Elle remplace l'horloge de l'appareil si celle-ci retarde de plus
de 30 s, ou avance de plus de 5 min (un `Date` resté 300 s en cache ressemble à un appareil en avance).
Mesuré le 2026-12-22 : les deux CDN récrivent `Date` à chaque réponse et n'envoient pas d'`Age`. Sans
`Date`, l'horloge de l'appareil sert.

Santé du Direct : `HealthTrackingLiveSource` enregistre l'issue de chaque `liveStream` par Chaîne
(`LocalHealthStore`, `Kind.LIVE`) ; `readLive(id)` donne la dernière issue et la date du dernier succès,
que les échecs suivants n'effacent pas. Rien n'est enregistré une fois l'appel annulé (zapping), ni quand
le compte est absent, bloqué, sans droit sur la Chaîne, ou son mot de passe refusé : la Chaîne n'y est
pour rien. Une panne du service de connexion et un code inconnu (`SERVICE`, `REJECTED`) comptent, eux,
comme un échec, une fois par tentative réelle : un refus rendu de mémoire (« Comptes ») n'ajoute rien, ni
ici ni pour le replay. Le badge du Provider n'en tient pas compte. La liste n'est pas suivie : une Chaîne
listée n'est pas forcément lisible. Un succès veut dire **Flux résolu** (URL obtenue), pas image
affichée. Les dates viennent de `ServerClock`, pour se comparer à celles de la CI.

Chaîne en panne : à chaque `onStart` de l'app, `ReplayboxApplication.refreshLiveVisibility()` lit en
arrière-plan le tableau `live` de `healthcheck.json` (§CI) et remplit `LiveCatalog.hidden`
(`LiveOutages`). L'Accueil ne l'attend pas. Le dernier statut reçu est gardé sur l'appareil et appliqué
avant la première liste affichée : une Chaîne masquée ne clignote pas au démarrage à froid. Sans réponse,
ce dernier statut vaut jusqu'à ses 48 h ; sans statut du tout, rien n'est masqué. `LiveVisibility.hidden(ci, lastLocalSuccess, now)` : la
Chaîne est masquée si son dernier résultat CI est KO, date de moins de 48 h et est plus récent que le
dernier Flux résolu sur l'appareil. Un résultat sans date, ou daté du futur (horloge de l'appareil
fausse), ne masque rien. Un KO à l'étape `liveChannels` non plus : l'app lit la même liste et en retire
elle-même une Chaîne absente, et un runner US n'y voit peut-être pas les Chaînes `geolock`. Une Chaîne
masquée dont un Flux se résout (lecteur déjà ouvert dessus) revient aussitôt dans la liste.

Si **toutes** les Chaînes sondées d'une source (`group`) sont KO la même nuit, aucune n'est masquée. Elles
partagent la même API : la cause probable est la sonde elle-même (runner refusé, réponse différente hors
de France). Les masquer viderait la rangée, et une Chaîne masquée ne peut plus être lue pour prouver
qu'elle marche. Si la panne est réelle, le lecteur affiche « Flux indisponible ». L'alerte part dans les
deux cas.

### Direct France TV

`GET https://api-mobile.yatta.francetv.fr/generic/directs?platform=apps` → 200, `items[]` : 16 directs
en une requête (53 Ko gzip), programme en cours compris. L'id du Direct est `items[].channel.si_id`, ou
`items[].partner.si_id` pour un partenaire (Arte, LCP, TV5MONDE, France 24). **`items[].si_id` est celui du programme en
cours**, pas de la Chaîne. Titre : `program.label`, `title`, `episode_title` ; heures :
`broadcast_begin_date`, `broadcast_end_date` (secondes unix) ; image : `images[]`. Le cache serveur va
jusqu'à 300 s : un programme fini depuis 90 s était encore listé. Pas de programme suivant. Fixture :
`ftv_directs.json`.

LCP-Public Sénat garde le même `si_id`, mais son `partner` change avec l'antenne : « Public Sénat »
(`public-senat`) à 22:35 UTC, « La Chaîne parlementaire » (`lcp`) à 23:10. La Chaîne se reconnaît donc
à son `si_id` seul. `channel.images[]` et `partner.images[]` portent un `logo` (PNG clair sur fond
transparent, 25 à 1024 px de large ; `w:0` est vide) : 450 px retenus, et 1024 px au plus pour l'image
du programme. Fixture : `ftv_directs_logos.json`.

Flux : k7 avec l'id de la Chaîne, puis hdfauth, comme en replay (`video.is_live: true`). Fixtures :
`ftv_k7_live_france-2.json` (DASH), `ftv_k7_live_arte.json` (HLS). L'URL signée porte deux jetons :
- dans le chemin : `exp` à 6 h, hérité par les segments et les playlists média ; sans lui, 403 ;
- `?hdnea=` : `exp` à 10 min. En DASH, le manifest reste servi après son expiration. En HLS (Arte), la
  playlist **master** répond 403 après 10 min ; les playlists média et les segments continuent. Toute
  nouvelle préparation du Flux passe donc par une nouvelle signature.

DASH : `timeShiftBufferDepth` PT4H, `minimumUpdatePeriod` PT2S, une Period, segments de 2,56 s, **ni
`suggestedPresentationDelay` ni `UTCTiming`**. Le plus vieux segment annoncé répond 206. Audio `fr`,
`qaa`, `qad`. Sous-titres : une piste `fr` de rôle `caption` (stpp, sourds et malentendants) ;
franceinfo `qsa` et `qsm` ; Arte `de` (défaut), `fr`, `qgs` (allemand pour sourds et malentendants,
nommé « ALL SME »), `qsm`. Son audio allemand s'appelle « German ».

« Recommencer » : aucun paramètre dédié (`timeshiftable` nul). Sur la grille du 21/12, les 273
programmes de France 2 à 5 et franceinfo durent moins de 4 h : leur début est dans la fenêtre pendant
toute leur diffusion.

Arte (HLS, mesuré le 2026-12-22) : segments de 7,68 s (`TARGETDURATION` 8), 1875 segments soit 4,0 h,
un seul `PROGRAM-DATE-TIME`, bord de la playlist à environ 7 s de l'heure réelle.

TV5MONDE (DASH sans DRM, mesuré le 2026-12-31) : `timeShiftBufferDepth` PT4H5S, 432 à 1080p, audio `fr`,
sous-titres `fr` (rôle `subtitle`) et `qsm` (`caption`, sourds et malentendants), pas d'`UTCTiming`, plus
vieux segment 206. Le programme en cours est dans la liste ; comme celui de tout partenaire, il ne mène à
aucun Programme du replay. Fixture : `ftv_k7_live_tv5monde.json`.

France 24 (mesurée le même jour) : DASH sans DRM, `timeShiftBufferDepth` PT4H, 432 à 1080p, audio `fr`,
sous-titres `fr` et `qsm` comme TV5MONDE, pas d'`UTCTiming`. Son programme en cours peut porter un
`program_path`. Un seul a été essayé, celui qui passait le 2026-12-31 (`france-24_entr`) :
`/apps/program/` répond sans aucun Épisode. L'app n'en fait donc pas un lien vers le replay. Fixture : `ftv_k7_live_france-24.json`.

### Ma région (mesuré le 2026-12-31, issue #116)

France TV diffuse les 24 antennes régionales de France 3 et NoA. `generic/directs` n'en liste aucune : leurs
ids sont dans le code (`FtvRegions`). Cinq d'entre eux ont été trouvés par les pages des journaux locaux.
Les 25 répondent en anonyme par k7 puis hdfauth, comme les autres Chaînes. Rien ne donne leur programme en
cours : la carte dit « France 3 · En direct ».

Flux : HLS AES-128, 432 à 1080p, segments de 7,68 s, fenêtre de 61 s, audio `fr`, `qaa` et `qad`,
sous-titres `fr`. NoA est en DASH sans DRM. La fenêtre est trop courte pour « Recommencer » ; une pause plus longue
revient au Direct. Fixtures : `ftv_k7_live_france-3-bretagne.json`, `ftv_master_live_france-3-bretagne.m3u8`,
`ftv_media_live_france-3-bretagne.m3u8`.

Replay : `/apps/channels/<page>`, la même réponse que pour France 3. 13 pages pour 25 antennes : l'Alsace,
la Lorraine et la Champagne-Ardenne partagent `france-3_grand-est`. 19 à 61 Programmes par page, 208 à 733 Ko.
Les journaux restent 7 jours. Huit Épisodes essayés (Bretagne et Occitanie), tous sans DRM. Un Programme
qu'une Chaîne nationale liste aussi reste chez elle. `item.images[]` porte le logo de la page : il sert à la
carte du Direct, sans requête de plus (`LocalLogos`). Tant que le replay n'a pas été lu, la carte porte le nom
de l'antenne. Fixture : `ftv_channel_france-3_bretagne.json`.

Le choix (`ProfileRegions`, table `profile_regions`, base en version 9) appartient au Profil et suit la Synchro.
`RegionLiveFollower` retire l'ancienne antenne et demande la nouvelle à chaque changement : choix, autre
Profil ou Synchro. Il lit aussi le replay de la région, sans attendre l'Accueil. Cette page est relue ensuite au plus toutes les
15 min. Le replay régional est dans Genres, Recherche, Favoris et « À suivre », jamais dans les rails de Genre
de l'Accueil. Ce qu'un Profil a mis en Favoris ou commencé reste dans Favoris et « À suivre » quand il
change de région ou de territoire, sous le nom « France 3 » ou « La 1ère ». Une épingle venue de la Synchro, d'une région jamais choisie ici,
est lue une fois sur sa page (`readMissingPins`, `unlisted`). La Santé ne compte pas l'échec d'une page qui
n'est plus lue.

### Mon territoire (mesuré le 2026-12-31, issue #116)

Les neuf antennes de La 1ère fonctionnent comme les régions, avec un réglage à part : un Profil peut avoir
une région et un territoire. Chacun a sa date dans la Synchro : une région choisie sur la box et un territoire
choisi sur le téléphone restent tous les deux. Numéro 29, en dernier.

France TV refuse le Direct de sept d'entre elles à un appareil en France hexagonale : k7 répond 422, `code`
2009, « zone où nous n'avons pas les droits de diffusion ». Mayotte et la Nouvelle-Calédonie passent. Ces
droits changent, dans la même soirée aussi : Mayotte était refusée le 2026-12-21, puis de nouveau à minuit le
2026-12-31, quand la Guyane et Saint-Pierre et Miquelon passaient. L'app ne les écrit donc pas dans le code. À chaque
liste, elle demande à k7 l'antenne choisie, et la retire si la réponse est ce refus. Une panne, ou plus de 3 s
d'attente, la laisse dans la liste.

Non mesuré : l'accès depuis l'outre-mer. L'app envoie `country_code=FR` partout. Si k7 suit ce paramètre
plutôt que l'adresse de l'appareil, il refusera aussi à un habitant de la Guadeloupe sa propre antenne. Un
serveur aux États-Unis et un PC en France ont reçu les mêmes neuf réponses à la même heure : cela n'écarte pas
ce risque.

Ce refus devient `ContentUnavailableException(GEOBLOCKED)`, en Direct, en replay et pour un Téléchargement : « Ce contenu est
bloqué dans ta zone. », sans second essai, et sans compter comme une panne. Un autre 422 (2022, « pas de
téléchargement ») reste une erreur ordinaire. La sonde de nuit d'une antenne refusée est « non vérifiée ».
Fixtures : `ftv_k7_live_mayotte-1ere.json`, `ftv_k7_live_geoblocked_guadeloupe-1ere.json`.

Replay : `/apps/channels/la1ere_<territoire>`, 34 à 77 Programmes par page. Sur 33 Épisodes essayés, 32
donnent un Flux ; un, en Polynésie, est refusé. Un Programme commun à La 1ère (`la1ere_cut`) est rattaché à
la première page de La 1ère, qui lui donne ce nom quel que soit le territoire. Fixture : `ftv_channel_la1ere_mayotte.json`.

### Direct TF1+

`GET https://www.tf1.fr/graphql/web?id=sha256:a66d183a3fcb4cdae0f50b2e24b1bd6a2d42cc3e692bf77a91b0c6f90ef38525&variables={"offset":0,"limit":200,"ofChannelTypes":["TV","PARTNER"]}`
(`LiveContainerDocument` ; le préfixe court d'id est refusé ici). `data.sliderOfLives.items[].live.channel` :
`now`, `next` (`startAt`, `endAt` en ISO UTC, `title`, `decoration.programLabel`,
`decoration.thumbnailLarge`), `live.streamId`, `live.channel.label`, `live.channel.type` (`TV`,
`PARTNER`, `EVENT`, `DIGITAL`), `live.rights` (`BASIC` = gratuit ; `MAX` seul = payant). `now` et `next`
peuvent se chevaucher, `progress` peut dépasser 100, `title` peut être vide. Les partenaires n'ont
qu'un titre générique (« NOVO19 en direct ») et un `programLabel` vide. Cache 60 s. Une fois `now` fini,
`next` prend sa place s'il a commencé. Logo : `live.channel.decoration.logo` (40 px de haut, échelles 1
à 3), en PNG, WebP et AVIF ; le PNG le plus dense est retenu. Fixture : `tf1_lives.json`.

Flux : la requête mediainfo du replay avec l'id `L_…`. Sans compte, HTTP 200 avec
`delivery.code: 403` et `media.error_code: PERMISSION_DENIED`, sauf LCI (`delivery.code: 200`).
Fixtures : `tf1_mediainfo_live_lci.json`, `tf1_mediainfo_live_permission_denied.json`. LCI : jeton de
4 h dans le chemin, `suggestedPresentationDelay` PT10S, pas d'`UTCTiming` ; audio `fr` ; sous-titres
`fr` et `qfr` (sourds, wvtt).

Avec un compte gratuit (mesuré le 2026-12-22) : la même requête avec `Authorization: Bearer <jeton
TF1>`, celui du replay (`Tf1Auth`, valable 12 h). Réponse : `delivery.code` 200, `delivery.format`,
`delivery.url`, pas de `drms`. Un `PERMISSION_DENIED`, ou un 401 ou 403 de la requête, demande un
nouveau jeton une fois ; un `DELIVERY_ERROR`, non : ce n'est pas une affaire de jeton. Un second
`PERMISSION_DENIED` est un refus du compte pour cette Chaîne, un second 401 ou 403 un refus de la
connexion. LCI ne reçoit jamais le jeton. Fixture : `tf1_mediainfo_live_account_shape.json` (**forme**
tirée des journaux du spike, pas une réponse enregistrée).
- **TF1, TMC, TFX, TF1 Séries Films** : HLS non chiffré, 576p à 720p, hôte « ssai », fenêtre de 4 h,
  `PROGRAM-DATE-TIME` présent, écart au direct de 32 à 35 s. `delivery.fallback` est un HLS sans
  « ssai », en 720p, avec une fenêtre de 61 s : non utilisé.
- **NOVO19, L'Équipe** : DASH non chiffré, 576p à 1080p, fenêtre de 60 s, pas d'`UTCTiming`.
- **URL** : jeton de 4 h dans le chemin. Lecture au-delà de 4 h : non vérifiée.
- **Audio** : `fr`, `mul` « Version originale », `qfr` « Audiodescription ». En Direct seulement, `mul`
  est la version originale et `qfr` l'audiodescription dans Options.
- **Sous-titres** : TF1 `fr` et `qfr` (rôle 1024) ; NOVO19 `qfr` seul ; L'Équipe aucun ; LCI `fr` (rôle
  128) et `qfr` (rôle 2112). Aucune réplique reçue en 30 min de TF1 avec `fr` ; avec `qfr`, et rendu à
  l'écran : non vérifiés.

Tenue sur la box : 30 min de TF1 sans remise en tampon, image perdue ni erreur ; pause de 30 s reprise à
la même position ; première image en 0,9 à 2,5 s en zappant. Un recul de 30 min repart en 265 ms sur la
box, un recul de 3 h 30 en 544 ms sur le Pixel ; le retour au direct prend environ 1 s. Reculer dans TMC, TFX et TF1 Séries Films, qui annoncent la même fenêtre : non vérifié. Pause
de L'Équipe : non vérifiée.

Erreur vue une fois sur le Pixel, après 5 min de TF1 : `ERROR_CODE_UNSPECIFIED`, « Unexpected runtime
error », `IndexOutOfBoundsException(index (3743) must be less than size (3741))`. Pas revue en 15 min
sur le Pixel ni en 30 min sur la box. Cause non vérifiée : une playlist HLS plus ancienne de deux
segments que la précédente. Le lecteur du Direct la traite comme toute erreur de lecture : nouveau Flux,
sans message (`LivePlaybackErrorTest`).

TF1 vend le start-over dans son offre payante, et mediainfo n'en porte aucune clé ; le Flux donné à un
compte gratuit porte pourtant déjà la fenêtre de 4 h. Arnaud a choisi le 2026-12-22 d'y proposer
« Recommencer » comme ailleurs (voir Lecteur du Direct). L'heure de début vient de la liste. Pour NOVO19
et L'Équipe, `now` n'est qu'un créneau d'une heure au titre générique (`isTimeslotAvailable: false`).

### Direct M6+

`GET {host}/services/m6replay/live?channel=M6,W9,6T,gulli&with=service_display_images,nextdiffusion,extra_data`
(mêmes en-têtes que le replay). Codes sensibles à la casse : `GULLI` et `6TER` donnent une liste vide,
un code inconnu fait échouer toute la requête (400). Programme en cours : `program.title`, `subtitle`
(l'Épisode ; il répète le titre quand il n'y en a pas, ou finit sur son tiret, « S1 E8 - »),
`diffusion_start_date`, `diffusion_end_date` (**heure de Paris, sans décalage**), `display_image`. Pas de
programme suivant. Des Chaînes sans un seul asset lisible sont un échec (l'API a changé), pas un Direct
vide. Cache 30 s, ou jusqu'à 300 s de plus (`stale-while-revalidate`). Logo :
`service_display.images[]` de rôle `logo` (PNG sur fond transparent, 72 à 300 px) ; Gulli n'en a pas, son
nom le remplace. Fixtures : `m6_live.json` (nuit, avec Paris Première), `m6_live_logos.json`
(2026-12-22, 14:31 UTC, avec logos et Épisodes).

`live.assets[]` : garder `delta_dashcenc_h264` (`sd` 720p, `hd` 1080p). Les assets `noyo*` passent par
un hôte Yospace qui ne se résout pas ; les `*_hlsfp_*` sont en FairPlay. Le manifest `delta` répond 200
après un 302, une Period, `UTCTiming` présent, une seule clé par Chaîne, sous-titres stpp en clair
(`fre`, `fra` sourds), audio `fra`, `qad`, `qaa`. L'URL n'a ni `token=` ni `expiration=`.

Licence : l'upfront-token du Direct n'est pas celui du replay :
`https://drm.6cloud.fr/v1/customers/m6web/platforms/m6group_web/services/{serviceCode}/users/{UID}/live/{contentId}/upfront-token`,
puis le même serveur drmtoday et le même déballage `license` qu'en replay. `contentId` est
`dashcenc_{M6|W9|6T|gulli}` et `serviceCode` `6play` pour les quatre Chaînes (mesuré le 2026-12-22 :
jeton et licence acceptés ; `w9replay` marche aussi pour W9). Paris Première et Téva n'ont aucun asset
(offre payante).

**Un nouveau jeton upfront pour chaque préparation du lecteur.** Le jeton n'a pas d'`exp`, mais une
seconde licence demandée avec un jeton d'environ 36 min a été refusée (HTTP 403, code drmtoday 20002) ;
un nouveau jeton a marché aussitôt. Trop vieux ou à usage unique : non établi. `M6LiveSource.liveStream`
en demande donc un à chaque appel et ne garde rien ; une relance silencieuse du lecteur passe par là. Le
JWT (30 min) est réutilisé tant qu'il dure, et renouvelé une fois sur 401 ou 498 (« Comptes »).

Mesuré avec un compte gratuit le 2026-12-22 :
- **Flux** : 360p à 1080p, fenêtre de 2 min, écart au direct de 13 à 14 s. L'asset `sd` se lit en 720p.
- **Protection** : Widevine L1 et 1080p sur la box et le Pixel, HDCP 2.2 sur la box. Licence de
  streaming, sans limite de durée ni renouvellement. Téléviseur sans HDCP : non vérifié.
- **Tenue sur la box** : 30 min de M6 sans remise en tampon, image perdue ni erreur ; pause de 30 s
  reprise à la même position ; première image en 1,2 à 1,7 s en zappant, sans refus de licence. Deux
  lectures simultanées sur un même compte : non vérifié.
- **Pause de 4 min** : 51 s de tampon, puis `ERROR_CODE_BEHIND_LIVE_WINDOW`. Relancer le même Flux échoue
  sur la licence : il faut résoudre à nouveau, ce que fait le lecteur.
- **Audio** : `fr`, `qad`, `qaa`. **Sous-titres** : deux pistes `fr`, que seul le rôle distingue (128 :
  sous-titres ; 64 : sourds et malentendants). Répliques reçues sur W9 et Gulli ; rendu à l'écran non
  vérifié.
- **Start-over** : `program.functionality_right.start_over` vaut 1 selon le programme, sans aucune URL.
  La fenêtre de 2 min ne permet pas de revenir plus loin.

Coupure pub ou changement de Period pendant la lecture, TF1+ comme M6+ : non vérifié.

### Compte RMC+

`RmcAuth`, mesuré le 2026-12-31 avec un compte gratuit. Une seule requête :
`POST https://connect.rmcbfm.com/api/gateway`, corps
`{"endpoint":"sign_in","payload":{"email","password","clientId"},"withRawResponse":true}`. Le `clientId`
est public, la page de connexion l'envoie pour tout le monde. La passerelle refuse une requête sans
l'origine de sa page (403 `CSRF_ORIGIN_REJECTED`) : `Origin: https://connect.rmcbfm.com` part donc avec
cette requête, et avec elle seule (décision d'Arnaud, 2026-12-31). Rien d'autre n'est imité ; un nouveau
refus s'affiche, sans autre contournement.

Réponse : les jetons d'Amazon Cognito. `AuthenticationResult.AccessToken` (60 min) est la session ;
ensuite, l'app se reconnecte avec le compte enregistré. Le renouvellement par `RefreshToken` est refusé
(400 `UnsupportedOperationException`), et inutile ici. Un refus se lit dans `__type`, `error` ou
`ChallengeName`. Seul `CSRF_ORIGIN_REJECTED` est mesuré, les autres codes viennent de la documentation de
Cognito :

| Code | Refus |
|---|---|
| `NotAuthorizedException`, `UserNotFoundException` | `INVALID_CREDENTIALS` |
| `NotAuthorizedException` avec « attempts exceeded », `TooManyRequestsException`, `LimitExceededException` | `ACCOUNT_LOCKED` |
| autre | `REJECTED`, avec le code |
| HTTP 5xx, quel que soit le code | `SERVICE` |

### Direct RMC/BFM

`RmcLiveSource`, mesuré le 2026-12-31. Numéros de la TNT : 13, 23, 24, 25.

**Liste**, sans compte : `GET https://bff.rmcplus.fr/v1/page?page_type=direct&page_id=bfmtv&model=web`. La
section `epg` porte 16 Chaînes de RMC+, dont les quatre gardées (`bfmtv`, `rmc_story`, `rmc_decouverte`,
`rmc_life`) : logo (`header.foreground_image`), puis le programme en cours et les suivants (`titre`,
`debut_programme`, `fin_programme` en UTC, `programme_image`). Le programme affiché est celui de l'heure
du Direct, dans la liste comme dans le lecteur. Pas de sous-titre d'Épisode, ni de lien vers le replay.

**Flux**, avec le compte :
`GET https://bff.rmcplus.fr/v1/composant/contenu/{code}?source=cms&type=player&model=web`, avec
`Authorization: Bearer {AccessToken}`. `video.stream.hls`, et pour les Chaînes protégées `video.drm` :
`play_token` (24 h) et l'adresse de la licence Widevine, le même serveur drmtoday que M6+ (`x-dt-auth-token`,
réponse JSON `license`). Une réponse sans `video` est celle donnée à quelqu'un sans compte. Une réponse
neuve à chaque Flux. Fixtures : `rmc_direct_page.json`, `rmc_player_*.json` (jeton masqué).

| | Définition | DRM | Retour en arrière |
|---|---|---|---|
| BFM TV sans compte | 270p à 540p | non | 63 s |
| BFM TV | 540p à 1080p | non | 63 s |
| RMC Story, RMC Découverte | 540p à 1080p | Widevine (SAMPLE-AES) | 63 s |
| RMC Life | 360p à 1080p | Widevine (SAMPLE-AES) | 345 s, 3 discontinuités |

- **Sans compte**, BFM TV se lit à son adresse publique
  (`https://live-cdn-stream-euw1.bfmtv.bct.nextradiotv.com/master.m3u8`), sans rien demander à RMC+. Avec
  un compte, elle y revient si RMC+ ou la connexion échoue, ou ne répond pas en 5 s.
- Un 401, un 403 ou une réponse sans `video` renouvelle le jeton, une fois. Limite connue : si RMC+
  déplaçait `video`, l'app le prendrait pour un compte sans droit, sans rien noter dans la Santé, et la
  sonde de nuit, sans compte, ne le verrait pas.
- Aucune piste de sous-titres. « Recommencer » disparaît dès que le début sort de la fenêtre.
- `PROGRAM-DATE-TIME` de BFM TV est en avance de 17 jours : à plus de 24 h de l'heure du Direct, l'heure du
  Flux ne sert plus à trouver le programme (`LiveProgrammes.guideTime`), la grille la remplace.
  « Recommencer » n'apparaît donc jamais sur BFM TV. Le retard, la pause et « Revenir au direct » n'utilisent
  que des écarts, et ne changent pas.
- `connect.rmcbfm.com/robots.txt` autorise tout ; `bff.rmcplus.fr` n'en a pas (404).
- **Non vérifié** : la licence dans le lecteur, et la lecture sur un appareil.

### Lecteur du Direct

`LivePlayerScreen` (`Screen.Live(channelId)`), règles pures dans `LivePlayerModel.kt` et
`LivePlayhead.kt`, Media3 dans `LivePlayback.kt`. Rien n'y mène encore dans l'interface. Sur un build debug :
`am start -S -n io.github.ouro84.replaybox/com.replaybox.app.ui.MainActivity --es replaybox.live france-2`
(l'extra est ignoré en release). Touches, bandeau et contrôles : DESIGN.md « Direct player ».

- **Rien n'est écrit** : ni Progression, ni « vu », ni « À suivre », ni Synchro. Seuls les choix faits
  dans Options (audio, sous-titres, qualité) et le bouton Sous-titres sont mémorisés, comme en replay ;
  un repli automatique ne l'est jamais.
- **Synchro** : retenue tant que le Direct est censé jouer, comme en replay ; une pause, « Flux
  indisponible », « Connexion perdue » ou la sortie la libère, un zap non. Accueil et veille la libèrent dès `ON_STOP`, même si
  un Flux est encore en cours de résolution.
- **Zapping** : le bandeau change tout de suite, le Flux est résolu 700 ms après le dernier zap. Une
  résolution remplacée est annulée sans être attendue et sa réponse tardive est ignorée. Un seul
  ExoPlayer à la fois.
- **Touches numériques** (#102, `LiveDial.kt`) : taper le numéro d'une Chaîne l'ouvre : celui de la
  TNT, ou celui de Replaybox à partir de 26 (TV5MONDE, France 24) pour une Chaîne qui n'y est pas. Mesuré sur la
  box le 2026-12-31 avec sa télécommande : `KEYCODE_0` à `KEYCODE_9` arrivent à l'app, appui et
  relâchement, sans que le système les prenne. Le premier chiffre peut venir de l'infrarouge et le
  suivant du Bluetooth, qui se réveille entre les deux.
  - Le numéro s'ouvre tout de suite, sans les 700 ms du zap, sauf si un second chiffre peut suivre
    (aujourd'hui 1 et 2, calculé depuis `LiveSource.directory`) : alors après 2 s, ou sur OK. Retour
    l'efface et reste là ; toute autre touche l'efface et garde son effet. Un 0 initial est ignoré, un
    chiffre tenu compte une fois.
  - `LiveCatalog.byNumber`, sans réseau : la Chaîne même masquée par le health-check, le compte qui lui
    manque, ou aucun numéro. Dans ces deux derniers cas un message de 5 s, et la lecture continue.
  - Numéro de la Chaîne déjà lue : son bandeau, rien ne redémarre. Sur « Flux indisponible » ou
    « Connexion perdue », il vaut « Réessayer ».
  - Depuis une Chaîne absente de la liste, Haut et Bas vont à ses voisines par numéro.
  - Un zap encore en attente est retenu pendant la frappe et reprend si elle n'ouvre rien. Options
    ouvertes, les chiffres ne font rien.
  - Sur l'Accueil et l'écran « Direct » (`LiveDialHost`), mêmes règles : les touches y sont lues avant
    celles de l'écran, donc OK ouvre le numéro et jamais la carte sélectionnée. Ailleurs, sous « Qui
    regarde ? » ou une boîte de dialogue, les chiffres ne font rien. Un écran quitté efface le numéro.
- **Chaîne réellement lue** : `onChannelPlaying(id)` est appelé à la première image de chaque Flux, jamais
  pour une Chaîne seulement traversée.
- **Position** : heure du flux = début de fenêtre du manifest + position. L'horloge de l'appareil ne sert
  ni au retard affiché ni à « Recommencer ». Si le point de direct de Media3 tombe à moins de 4 s ou à
  plus de 60 s du bord (horloge fausse), ou si le manifest DASH ne donne pas l'heure, le décalage visé
  (15 s en DASH, trois segments en HLS) avant le bord le remplace.
- **Heure du manifest DASH** : sans `UTCTiming` (France TV, LCI), Media3 interroge un serveur NTP avant
  de jouer, jusqu'à 10 s perdues par zap si UDP 123 est bloqué. `LiveDashManifestParser` y met l'heure de
  `LiveCatalog.now()` (`urn:mpeg:dash:utc:direct:2014`), sans requête. Un `UTCTiming` présent est gardé.
- **Décalage** : 15 s visées en DASH ; en HLS, la règle de Media3 (trois segments), 15 s ne couvrant pas
  deux segments d'Arte. Vitesse fixée à 1×, sans rattrapage. Le spike a mesuré sur la box, avec les
  réglages par défaut de Media3 et derrière l'heure réelle : TF1 32 s, France 2 32 s, Arte 36 s, LCI
  17 s, M6 14 s. « En direct » se juge donc au point de direct du Flux, jamais à l'heure.
- **« Recommencer »** : une seule règle pour toutes les Chaînes. Le bouton est là quand le `startAt` du
  programme affiché est connu, encore dans la fenêtre et derrière la position lue : il n'avance jamais.
  Fenêtre de 4 h (France TV, Arte, TF1, TMC, TFX, TF1 Séries Films) : presque toujours. Fenêtre courte (2
  min sur M6+, environ 60 s sur LCI, NOVO19 et L'Équipe) : il disparaît dès que le début en est sorti.
- **Pause** : la position est gardée. Au-delà de la fenêtre, reprise au plus vieux point (10 s après son
  début, un quart d'une fenêtre courte), sans message, `BehindLiveWindowException` comprise. L'heure du
  flux est notée à la pause : quand une Period sort de la fenêtre, Media3 ramène un lecteur en pause au
  direct, et sa position ne prouve plus rien. Media3 ne saute pas seul : repris trop tard, il lit son
  tampon (environ 50 s) puis s'arrête sur cette erreur. La reprise vise donc le plus vieux point
  d'emblée, et un nouveau Flux y démarre si l'erreur est déjà là.
- **Application pas au premier plan** (`AppFront`, les deux lecteurs) : sur la box, une boîte de dialogue
  système met en pause (`ON_PAUSE`), et un Flux résolu à ce moment démarre en pause. Sur mobile, la vidéo
  joue tant que l'app est visible (écran partagé, dialogue système) et s'arrête sur `ON_STOP` ; la
  Progression est sauvegardée aux deux moments. En picture-in-picture (`Pip.kt`), l'app est visible : le
  Direct y garde son lecteur et sa reconnexion, la fermeture de la fenêtre le libère (`ON_STOP`).
- **Son écran éteint** (`ScreenOffSound`, `PlaybackService`, téléphone et tablette) : à `ON_STOP`, écran
  éteint ou verrouillé (`PowerManager.isInteractive`, `KeyguardManager.isKeyguardLocked`), une vidéo en
  lecture garde son son et sa piste vidéo est coupée, donc ni décodée ni téléchargée. Écran allumé et
  déverrouillé, c'est Home, une autre app ou la fenêtre fermée : pause, comme avant. Le lecteur reste dans
  son écran, qui reste composé ; `PlaybackService` (`MediaSessionService`, `mediaPlayback`) emprunte sa
  session, garde le processus en vie et porte la notification. Pas de demande de permission : Android en
  exempte les notifications de session média. Déverrouillé sur une autre app, le son s'arrête après 2 s.
  Un Épisode qui finit écran éteint attend le retour dans l'app avant le suivant. Compose
  n'est plus sûr pendant ce temps : après une coupure, le Flux suivant du Direct s'ouvre depuis l'état du
  modèle, dans la même session (`LiveSession`), et la lecture tient lieu de première image. Un Épisode coupé
  du réseau redemande le même Flux toutes les 10 s pendant une minute, et seules 30 s de lecture cumulée en
  rouvrent une ; toute autre erreur attend le retour. En pause, rien n'est redemandé avant la reprise.
  Le service n'a pas d'`intent-filter` : Media3 lui enverrait les touches média de la box. L'attente de la Synchro suit la lecture.
- **Erreurs** : une résolution ratée est retentée une fois ; une erreur de lecture signe un nouveau Flux
  à la même heure, une deuxième affiche « Flux indisponible ». Hors de la fenêtre, une chance de plus :
  le plus vieux point, puis le direct, puis « Flux indisponible », car une première image lente peut
  épuiser la marge du plus vieux point. Seules 30 s de lecture depuis la dernière erreur, en une ou
  plusieurs fois, remettent ce compte à zéro. Toute erreur suit cette règle, même inattendue : le HLS de
  TF1 a fini une fois sur le Pixel en `IndexOutOfBoundsException` dans Media3, lecteur en IDLE. La fin
  inattendue du Flux et la sortie de la fenêtre comptent comme des erreurs. Si le nouveau Flux échoue
  avant son manifest, « Réessayer » reprend l'heure demandée. Une URL n'est jamais préparée deux fois :
  chaque relance résout à nouveau et crée un nouveau lecteur (M6 a refusé, en 403, une licence redemandée
  avec l'ancien jeton upfront). Pendant une pause, rien ne bouge avant la reprise, qui part de là où l'on
  s'est déplacé entre-temps (±10 s, « Recommencer », « Revenir au direct »).
- **Connexion perdue** : une panne de réseau affiche « Connexion perdue » au lieu de « Flux
  indisponible », et le Direct reprend seul. Mesuré sur le Pixel (France 2, mode avion 47 s) : environ 10
  s de tampon, puis l'erreur.
  - *Quelle panne* (`LiveConnection`) : DNS, connexion, délai dépassé, transfert coupé, à la résolution,
    en lecture ou pendant la demande de licence ; sans réseau par défaut, toute erreur d'entrée-sortie.
    Jamais un statut HTTP (5xx compris), un blocage de zone, un refus de DRM ou de compte, ni une erreur
    inattendue : ils gardent la règle « Erreurs » et ne relancent rien seuls. Un certificat refusé non
    plus, sauf tant que le message est affiché : un routeur qui redémarre ou un portail captif répond
    alors à la place du serveur.
  - *Quand le message apparaît* : tout de suite sans réseau ; sinon après la relance silencieuse
    habituelle, si elle échoue aussi.
  - *Reprise* : un réseau par défaut qui arrive (`DefaultNetwork`) déclenche une tentative immédiate. Une
    box garde souvent son Wi-Fi quand le routeur a perdu internet, et rien ne prévient de son retour :
    une tentative suit donc chaque échec après 10, 20, 40, puis 60 s, pendant 10 minutes au plus
    (`ReconnectPace`). Ensuite, seuls « Réessayer » et un nouveau réseau relancent, et le texte le dit.
    Un réseau qui arrive pendant une tentative a droit à la sienne. Les 10 minutes sont celles du
    message : une nouvelle coupure après le retour de l'image en ouvre d'autres si les premières sont
    écoulées.
  - *Limites* : ces appels vont aussi à Arte. Une seule tentative à la fois, une seule résolution par
    tentative tant que le réseau manque, jamais deux départs à moins de 10 s (« Réessayer » agit tout de
    suite, la tentative automatique suivante attend), aucun sans réseau. Une boîte de dialogue système
    arrête la tentative en cours, qui recommence ensuite : ce n'est pas une pause du spectateur. Seules
    30 s de lecture terminent une série : une image qui ne tient pas ne la remet pas à zéro.
  - *Où* : au direct, à la même heure ou au plus vieux point, comme pour « Erreurs ». L'image se fige 20
    à 30 s avant que Media3 ne signale la panne : être en retard se juge avant ce gel, et celui qui était
    au direct y revient. Le message reste jusqu'à la première image. Une pause faite pendant une
    tentative est gardée. Une panne survenue pendant une pause n'affiche rien et ne relance rien avant la
    reprise.
  - *Fin* : zap, « Réessayer », sortie, Accueil et veille annulent tout ; l'écoute du réseau s'arrête
    avec l'écran. `ACCESS_NETWORK_STATE` ne demande rien à l'utilisateur. Le lecteur de replay ne change
    pas.
- **Accueil ou veille** : le lecteur est libéré ; au retour, la même Chaîne reprend au direct.
- **MediaSession** : lecture, pause et ±10 s ; précédent, suivant, vitesse et déplacement libre sont sans
  effet.
- **Sous-titres** : le rôle compte en plus de la langue, comme dans le replay d'Arte. `fr` de rôle `caption` ou
  « musique et sons », `qsm` et `qfr` : sourds et malentendants. Quand les pistes changent en cours de
  Flux, les choix du Profil et ceux faits dans Options s'appliquent à nouveau, jamais un repli. Une
  langue sans préférence (allemand sur Arte) survit à une relance du Flux, pas à un changement de Chaîne.

### Du Direct au replay (mesuré le 2026-12-28, issue #110)

Requêtes anonymes, aucune vidéo. Grilles complètes du 21 et du 28 décembre, relues le 28 et le 29. Dans le
code : `LiveProgramme.replay` (les ids du diffuseur), `LiveMatcher` et `ArteGuide`.

**Rapprochement sûr** : l'identifiant du diffuseur, ou le même Programme par son identifiant et la même
heure de début. Jamais le titre seul. Le Programme et l'Épisode se jugent séparément.

| Diffuseur | Programme | Épisode | Conclusion |
|---|---|---|---|
| France 2, 3, 4, 5 | `program.program_path`, présent sur 464 diffusions sur 488 | `si_id` | sûr |
| Arte | guide d'Arte, à la même minute : 51 diffusions sur 60 | `programId` du guide | sûr |
| M6, W9, 6ter, Gulli | `program.id` ; 374 diffusions sur 491 ont un Programme avec des vidéos | `video_id`, sinon l'heure | sûr en première diffusion |
| TF1, TMC, TFX, TF1 Séries Films, LCI | `program.id` et `program.slug`, 16 créneaux sur 20 | heure de début | Programme sûr, Épisode partiel |
| franceinfo | `program_path` | `si_id` ; « Le fil info après-midi » arrive vers 20 h 20 (relu le 2026-12-31), même id non vérifié | partiel |
| LCP, TV5MONDE, France 24, NOVO19, L'Équipe | pas de Provider, ou `program` nul | | impossible |

- **France TV** : `items[].si_id` de `/generic/directs` est l'id de l'Épisode du replay. `type: unitaire`
  (film, documentaire isolé) a `program` nul : aucune fiche. Une rediffusion a son propre `si_id`, souvent
  jamais mis en ligne : elle ne coche pas l'Épisode d'origine. Mise en ligne à la fin de la diffusion
  (médianes de −5 à +6 min sur 9 émissions), parfois plusieurs jours avant (« Un si grand soleil »). `begin_date` donne
  cette date quand elle est connue. Sept jours après, k7 répond pour 19 diffusions sur 35 de France 2,
  12 sur 60 de France 3 et 13 sur 71 de France 5. Un Épisode peut se lire sans être sur sa fiche (« Le meurtre de
  Noël », 28 décembre).
- **Listes de France TV** : elles ne portent que 239 Programmes. Environ la moitié des Programmes diffusés
  n'y sont pas (« Meurtres au paradis »). `/apps/program/meta/<program_path>?platform=apps` donne leur nom,
  leur description et leurs images : un Favori hors des listes est lu là, une fois, et reste tant qu'il est
  épinglé (`Provider.keepsUnlistedPins`), après une Synchro aussi. Un chemin inconnu répond 500 (mesuré le
  2026-12-31), comme une panne : après un échec, l'app attend une heure.
- **Arte** : la réponse de France TV n'a aucun id d'Arte.
  `GET https://api.arte.tv/api/emac/v4/fr/web/pages/TV_GUIDE/?day=AAAA-MM-JJ` (environ 11 Ko) donne
  `programId`, `availability.upcomingDate` (début de diffusion) et `availability.hasVideoStreams`. Les
  heures sont égales à la minute, sans titre contradictoire. Les 9 absents sont surtout des programmes de
  nuit et des pauses. À lire une fois par jour, seulement quand Arte est ouverte en Direct.
- **M6+** : `video_id` (`clip_…`) est le plus souvent nul pendant la diffusion et arrive ensuite. La même
  diffusion se retrouve dans `programs/{id}/videos` par `clips[0].product.first_diffusion`, égal à
  `diffusion_start_date` : 66 diffusions retrouvées sur 12 Programmes, aucune contradiction avec le
  `video_id` venu plus tard. Le JT de 19 h 45 y était vers 22 h 50. Les rediffusions n'ont en général pas
  de vidéo. Le service du Programme peut différer de la Chaîne : « NCIS », diffusé sur W9, est rangé sous
  `m6replay`. Il se lit dans l'Index, jamais dans le Direct (72 diffusions sur 374).
- **TF1+** : `now` et `next` portent `program.id` et `program.slug`, que la fixture élaguée avait perdus ;
  les 16 sont ceux du replay. `now.id` n'est jamais l'id de la vidéo. Une première diffusion a dans le
  replay une `date` égale à `startAt`, à la seconde (« Red One », « Rochebin Soir ») ; les rediffusions et
  les films anciens, non. Publication dès le début, ou environ 42 min après pour les JT.

**« Vu » depuis le Direct** (`LiveMarks`, `LiveWatchTime`). Un Épisode déjà en replay est marqué tout de suite.
Sinon la marque attend sur l'appareil (SharedPreferences `replaybox_live_marks`, jamais dans la Synchro). À
l'ouverture de l'Accueil, après la fin du programme, l'app relit la page du Programme, au plus une fois par heure.
Quand l'Épisode arrive, il est marqué à la date où la personne l'a demandé, et rejoint alors la Synchro ; une
Progression écrite depuis l'emporte. Au bout de 7 jours, la marque est oubliée. Le même fichier garde le
réglage automatique de chaque Profil, coupé par défaut. Le temps suivi se compte sur l'heure du flux à
l'écran : une pause n'ajoute rien, un passage revu compte une fois, les morceaux s'ajoutent après un zap. Il
vit avec l'app et n'est écrit nulle part. Seuil : 80 % de la durée du créneau.
Le guide peut déplacer un programme pendant sa diffusion (France 4, le 2026-12-31 : 15:33 – 16:05 devenu
15:38 – 16:10) : le temps suivi se garde par Chaîne, et un programme se reconnaît à son heure de début ou à
l'identifiant de son Épisode. Il le nomme aussi parfois plusieurs minutes après son début : ce temps compte aussi.

### Géographie

Depuis un runner GitHub, le CDN de France TV répond 403 (mesuré en replay) et M6 restreint à la France
et ses territoires (`areas[].country_codes`). TF1, TMC, TFX et TF1 Séries Films portent
`media.geolock: true` ; LCI n'en porte pas.

## Provider RMC+

`RmcProvider`, replay de RMC+ (issue #116). Réponses enregistrées par Arnaud le 2026-12-31 et le
2027-01-01 : Claude n'a envoyé aucune requête à RMC ni à BFM. Base `https://bff.rmcplus.fr/v1`. Les listes et
les fiches sont anonymes ; un Flux demande le compte (« Compte RMC+ »). Chaque requête porte `model=web`, sans
quoi la réponse est un 400.

**Visible seulement avec un compte RMC+ enregistré**, comme M6+ (décision d'Arnaud, 2027-01-01 : ne pas
donner de faux espoirs). Sans compte : pas de filtre RMC+, rien dans Genres ni Recherche, aucune requête de
listing. Se connecter ou se déconnecter dans Paramètres suffit, sans redémarrage (`Providers.all`,
`withAccount`) ; un coffre de compte illisible vaut « pas de compte ». Après une déconnexion, comme pour M6+ : les Favoris et
les Épisodes commencés quittent l'Accueil et reviennent avec le compte (« Épisodes sans leur compte ») ; la
Santé garde son dernier état.

Une seule Chaîne, « RMC+ » (`rmcplus`), ids `rmc:<id>`. La Chaîne d'origine (`etiquette.boutique`) n'est pas
affichée.

**Listing** (`RmcCatalogue`), au plus une fois par 24 h et 40 requêtes :
1. 14 pages : `/page?page_id=accueil`, puis `/page?page_type=default&page_id=<id>&page_size=50` pour cinq
   catégories et huit Chaînes. Chacune porte des listes de 15 tuiles ; `total_items` dit combien la liste en
   a, `voir_plus.endpoint` mène à la liste entière.
2. Les listes coupées, en entier (`page_type=mosaique`, `page_size=200`, 180 Ko) : « Tous les programmes »
   d'abord, puis les plus longues. Deux listes à la même adresse ou aux mêmes premières tuiles n'en font qu'une.

- 200 est la plus longue page connue ; 700 répond 400, la limite exacte n'est pas mesurée. `page=2`,
  `page_number=2` et `offset=50` sont ignorés. **Au-delà du 200e titre d'une liste, rien ne se lit** :
  « documentaires » en a 643. Les listes par thème en rattrapent une partie. C'est une limite connue, pas un
  listing incomplet.
- Sur les réponses enregistrées, les 14 pages donnent 631 Programmes, et les deux seules listes entières
  enregistrées (documentaires, Crimes) 42 de plus, soit 673 (677 fiches). Sur 61 listes coupées, 53 sont distinctes, et 26
  tiennent dans les 40 requêtes. Ce qu'elles ajoutent en tout : non mesuré.
- Une requête en échec : listing incomplet, rien de ce qui était listé ne disparaît. Plus de 5 échecs, ou un
  401, un 403 ou un 429, et plus rien n'est demandé. Dans les 14 pages, l'actualisation échoue et le listing
  précédent reste ; dans les listes entières, les pages suffisent, et le listing est incomplet.
- Un 404 ou un 400 : l'adresse n'existe plus, ce n'est pas un échec. Au-delà de deux, le listing est incomplet.
- **Pause après un échec** (`RefreshPause`, gardée sur l'appareil : `replaybox_rmc_pause`) : 1 h après une
  actualisation ratée, 24 h après un 401, un 403 ou un 429. Elle retient le listing et la lecture des Favoris en
  fond (`RefreshPausedException`, comme Arte), jamais ce que le spectateur demande. La fiche d'un Favori en
  échec attend 1 h, sans retenir les autres. Sans réseau, rien n'a été demandé : pas de pause. Se connecter
  dans Paramètres l'efface.
- Un Favori absent des listes est lu sur sa fiche (`keepsUnlistedPins`), comme pour France TV.

**Tuile** : titre dans `background_image.alt`, fiche dans l'action `lien`. `page_type=fip` donne l'id. Une page
éditée (`fip-edito`) porte un nom ; sa tuile a alors l'id de la fiche ordinaire quand c'est un nombre (vérifié
sur un seul Programme, 18395), sinon elle est laissée de côté. De nature « Bonus » : un extrait, écarté. Le
synopsis n'est là que pour deux Programmes sur trois, et l'image en largeur presque jamais. Dans une liste
`"format": "landscape"`, l'adresse unique est une image en largeur : elle sert d'affiche faute de mieux.

Une tuile dont l'`id` n'est pas celui de la fiche, et dont le titre diffère, décrit un Épisode (« Volume 6 »
pour « Le grand bêtisier ») : son titre, son synopsis, son image et sa date de fin ne servent pas au Programme.

**Manque connu** : une tuile sans action `lien` n'a que `regarder`, donc aucune fiche, et n'est pas listée. Ce
n'est pas toujours un extrait : « Spéciale Noël » (1 h 13), les entretiens du « Grand oral 2027 » (50 min à
1 h). Combien de ces vidéos se retrouvent sous un Programme listé n'est pas mesuré.

**Même titre** : l'app n'affiche qu'un Programme par titre.
- Même titre et même vidéo `regarder` : un seul Programme, sous son id numérique (quatre cas, tous de BFM
  Business et Tech&Co).
- Même titre dans une même liste, sans vidéo commune : numérotés dans l'ordre de la liste, le premier sans
  numéro. « 7 à la maison, l'intégrale ! » a 11 fiches au même titre, sans vidéo sur leurs tuiles : « 7 à la
  maison » à « 7 à la maison (11) ». Ces fiches sont ses Saisons : leurs affiches le disent et les numéros
  correspondent (vu le 2027-01-01). Elles restent des fiches séparées.
- Une 12e fiche « 7 à la maison », dans d'autres listes, annonce « 11 saisons ». Elle porte le même titre que la
  première des 11 : une seule des deux s'affiche.

**Genres** (`RmcGenres`), depuis `nature` puis `genre` :

| RMC+ | Genre |
|---|---|
| Documentaires | Documentaire |
| Divertissement | Divertissement |
| Info, Sport, Emission, Magazine | Sport et info |
| Fiction : Cinema, Téléfilms | Films |
| Fiction : Séries, Télénovelas | Séries |
| Fiction : Documentaires | Documentaire |

Les tuiles d'une liste entière n'ont pas ces champs : elles prennent le Genre qu'ont au moins 80 % des tuiles
étiquetées de leur liste, s'il y en a au moins 5 ; sinon celui d'un Programme du même titre ; sinon aucun. Un
Programme sans Genre se trouve par la Recherche (locale, comme M6+), pas dans les rails : 5 sur 673 dans les
réponses enregistrées (« Sagas », « Rappeuses », « BFM Awards »…), 8 sur 631 avec les 14 pages seules.

**Fiche** : `/page?page_type=fip&page_id=<id>`, une requête pour les Saisons et tous leurs Épisodes (150 Ko
pour 65 Épisodes). `herobannerFIP`, puis des onglets :
- « Épisodes » : une liste par Saison, « Saison N ».
- « Replay » : une seule liste, donc une Saison « Épisodes » sans numéros. Ses tuiles disent pourtant
  « S1 E30 » ou « S25 E10 » : plusieurs Saisons y sont mêlées, il n'y a pas d'Épisode suivant. Avec les deux
  onglets, un Épisode déjà dans une Saison numérotée n'y est pas répété.
- « Bonus » et « Titres similaires » : laissés de côté.
- Sans onglet d'Épisodes, c'est un film : l'action `regarder` donne son seul Épisode.

Dates : `info_publication` et `info_diffusion` s'emploient l'un pour l'autre, seul `texte` dit laquelle c'est
(« Disponible jusqu'au » ou « Diffusé le »). Un Épisode dont la fin est passée n'est pas listé. Une liste
d'Épisodes coupée n'a pas été vue ; la suite ne serait pas lue.

**Flux** (`RmcPlayer`, commun avec le Direct) : `/composant/contenu/<id>?source=cms&type=player&model=web` avec
le jeton du compte. `video.stream.dash`, `video.drm.widevine.license_server_url` et `video.drm.play_token`, comme
en Direct. Une réponse neuve à chaque Flux. L'app ne demande aucune publicité.
- 404 : « expiré ». Réponse sans `video` : « expiré » si la fin est passée, « pas encore disponible » si la
  diffusion est à venir, sinon le jeton est renouvelé une fois, puis `NOT_ALLOWED`.
- **Ce qui ne se distingue pas** : un compte sans droit et une vidéo retirée sans date donnent la même
  réponse sans `video`. L'app dit alors « Cet Épisode est indisponible avec ce compte, ou n'est plus en
  ligne. » (phrase du replay, M6+ compris ; le Direct garde la sienne), et la Santé compte un échec de lecture, comme pour M6+.

Pas de Téléchargement (`DownloadOffer`) : ce que la licence permet n'est pas mesuré. Pas de lien depuis le
Direct : la grille ne porte aucun id du replay.

**Non vérifié** : la lecture sur un appareil et sa licence, les pistes (sous-titres, audiodescription), la
définition, l'id d'une page éditée au-delà d'un cas, la taille des affiches. Fixtures : `rmc_page_accueil.json`,
`rmc_page_fiction.json`, `rmc_list_crimes.json`, `rmc_fip_*.json`, `rmc_player_episode*.json` (jeton masqué).

## Provider Arte

Jalon 1.2.0 (#89). Mesuré en **anonyme** depuis la France le 2026-12-21, de 22:35 à 22:50 UTC.
Base `E` = `https://api.arte.tv/api/emac/v4/fr/web`, base `P` = `https://api.arte.tv/api/player/v2`.
Aucun jeton. L'API OPA répond 401 : non utilisée.

Conditions — `https://api.arte.tv/robots.txt` interdit `/api/emac/` et `/api/player/` aux robots ; les
CGU demandent l'usage du player d'Arte « tel qu'il est fourni » et ne permettent que le téléchargement
temporaire (72 h) dans l'app officielle. Risque accepté par Arnaud le 2026-12-22. Règle : appels
limités aux écrans ouverts, aucun parcours complet du catalogue.

Listing — `GET E/zones/2b1c7f03-310c-4f7f-89fb-7a495575918e/content?category=<code>&page=N` (filtre
`subcategories=<code>` possible) → `data[]` et `pagination`. 20 items par page (taille non réglable),
du plus récent au plus ancien ; 404 au-delà de la page 100. Catégories : CIN 898 items, SER 171, ARS
(Concert) 937, SCI 474, HIS 404, DEC 1 049, CPO et ACT plus de 2 000. Un catalogue complet demanderait
environ 590 requêtes (estimé) : **pas d'Index**, seulement les premières pages de chaque catégorie,
en cache 12 h (ADR 0002). Fixtures : `arte_zone_concert_page1.json`, `arte_zone_series_page1.json`.

Items — `programId`, `title`, `subtitle`, `shortDescription`, `mainImage.url` (remplacer `__SIZE__`,
par exemple `940x530`), `duration` (secondes), `availability.start`/`end`, `kind`, `episodeInfo`.
- `kind.code` gardés : `SHOW`, `TV_SERIES`, `MAGAZINE`. Exclus : `BONUS`, `MANUAL_CLIP`, `CLIP`,
  `TRAILER`, `EXTERNAL`, `VOD`, `TOPIC`, `EVENT`. La durée ne suffit pas à reconnaître un extrait.
- Un `SHOW` sans `episodeInfo` est un Programme à un Épisode.
- Un listing mêle une collection et ses Épisodes (« Les hautes herbes » RC-021790 et 098037-001 à
  003-A) sans dire à quelle collection un Épisode appartient. `GET E/programs/<programId>/` le donne :
  `parentCollections[]`, `catalogType` `SEASON` ou `SERIES` (fixture `arte_program_parents.json`).

Collection — `GET E/collections/<RC-…>/` → `metadata.totalSeasonNumber` et des zones :
`collection_subcollection_<RC>_<RC saison>` par Saison d'une série, `collection_videos_<RC>` pour un
magazine (ses sous-collections sont thématiques, pas des Saisons). Épisode :
`episodeInfo {season, episode, absoluteEpisode, totalEpisodes}`, `season` souvent nul, numéros parfois
incohérents. Suite d'une zone : `content.pagination.links.next`, 200 items au plus. Fixtures :
`arte_collection_series.json`, `arte_collection_magazine.json`.

Genres — CIN → Films ; SER → Séries ; ARS → Concerts & Spectacles ; SCI, HIS, DEC, CPO →
Documentaire ; ACT → Sport & Info, sauf la sous-catégorie JUN → Jeunesse (exclusive).

Recherche — `GET E/pages/SEARCH/?query=<texte>` → zone `listing_SEARCH`, 20 items (`page` y est
ignoré). Suite : `GET E/zones/167d478a-b668-42a3-b88a-f01a436c7394/content?query=<texte>&page=N`.
Fixtures : `arte_search_series.json`, `arte_search_page2.json`.

Flux — `GET P/config/fr/<programId>` → `data.attributes` : `streams[]` (HLS clair, fMP4, 1080p, AVC et
souvent HEVC), `versions[]`, `rights.begin`/`end`, `restriction`, `chapters`. Pubs : preroll VAST côté
player seulement, absent du Flux. Fixtures : `arte_config_*.json`. Cas à traiter :
- **expiré** : HTTP 200, `streams: []`, `error.code: ERROR_NO_RIGHTS` ;
- **pas encore disponible** : HTTP 200 avec un **extrait jouable** sous le même id
  (`metadata.providerId` finit par `_CLIP`, sticker `CLIP`) : jamais lu comme l'Épisode ;
- **16+** : `restriction.timeSlot` (22 h à 6 h) ; hors créneau (mesuré le 2026-12-22 à 14 h),
  HTTP 200, `streams: []` et `error.code: ERROR_AGE_RESTRICTION_16` ;
- **géobloqué** : `restriction.geoblocking.restrictedArea` ;
- **plusieurs `streams[]`** (11 programmes sur 40), un par version : la première entrée était la
  version française sur les titres vus. L'app prend le français simple (`VOF`), sans audiodescription.

### Implémentation (`provider.arte`)

- **Ids** : `arte:<programId>` (Programme et Épisode), `arte:<id>:<n>` (Saison ; `n` vide sans numéro).
- **Listing** : 30 pages par rafraîchissement (`ArteGenres.LISTING` : CIN 5, SER 5, ARS 5, DEC 4,
  SCI 3, HIS 3, CPO 2, ACT 2, JUN 1), une fois par 12 h au plus, 4 requêtes à la fois au plus.
  Jusqu'à 5 pages manquantes, le listing est accepté et les Programmes déjà connus restent listés.
  Au-delà, la passe s'arrête, l'ancien listing reste, et la passe suivante (1 h plus tard) ne demande
  que les pages manquantes. Un 404 compte comme une page vide. Un seul nouvel essai, pour une erreur
  réseau ou 5xx, jamais pour un refus (403, 429), player compris. La passe tourne dans le scope de
  l'app : quitter la Home ne la perd pas. Le listing est écrit d'abord, les questions suivent.
- **Budget** (`ArteBudget`, fichier `replaybox_arte_budget`) : 150 requêtes de fond au plus par 12 h
  glissantes, nouveaux essais compris, processus tués compris. Le fond : listing, questions,
  épinglés. Après un échec de la passe ou d'un épinglé, 1 h d'attente ; après un 403 ou 429, 12 h
  pour tout le fond. La page d'un épinglé est lue une fois par 12 h au plus, même si elle répond 404,
  et chaque requête seulement s'il reste 60 requêtes pour le listing. Les épinglés lus il y a le plus
  longtemps passent d'abord, les jamais lus avant eux, un à la fois : une lecture coupée par le
  plafond est perdue. Ce que le téléspectateur demande (page, Flux,
  recherche) n'est ni compté ni bloqué. Une page Programme laissée ouverte se relit à chaque écriture
  du cache : ces relectures comptent comme du fond (`ProgrammeViewReads`), pas l'ouverture. À
  l'ouverture, après une première Saison en échec, les autres viennent du cache, même périmé.
- **Sous-titres** (« After the Party », 2026-12-22) : WebVTT, un seul fichier par langue, noms de
  langue en minuscules dans la playlist. Les 491 répliques portent `line:83%` ou `line:91%` : Media3
  y place le haut du texte, puis le ramène dans la vue, sans marge basse. À nos tailles il finit au
  bord de l'écran. Pour Arte seulement, la zone des sous-titres s'arrête donc 5 % plus haut
  (`captionInset`), le texte gardant sa taille.
- **Sans réseau** : une requête qui n'a joint aucun serveur (hôte inconnu, pas de route, connexion
  refusée ou expirée : `ArteUnreachableException`) n'est pas un échec d'Arte. Elle est retirée du
  compte, sans nouvel essai, la passe s'arrête à la première (celle des épinglés aussi,
  `UnreachableException`), et rien n'est daté : « Réessayer » redemande aussitôt. Une coupure ou un silence après la connexion reste un échec (1 h).
- **Horloge** : avant le 2026-12-22 (`WRITTEN_AT_MS`), la box n'est pas à l'heure : rien ne part, le
  compte n'est pas touché. Une date en avance sur l'horloge compte à partir du moment où on l'a vue,
  puis de nouveau à sa vraie date si l'horloge revient : reculer l'horloge ne libère rien, et une
  horloge partie dans le futur ne bloque pas plus de 12 h. Limite : avancer l'horloge libère la
  fenêtre, comme si le temps avait passé.
- **Laissés de côté** : les genres d'items exclus plus haut et `availability.hasVideoStreams: false`
  (programme annoncé, 46 items sur 547 le 2026-12-22).
- **Familles** (`ArteFamilies`) : un item ressemble à un Épisode s'il a un `episodeInfo`, un
  « (2/3) » ou un numéro de production suivi d'autre chose que `000`. Sa collection est cherchée par
  son titre ou son sous-titre parmi les collections connues, puis par son numéro de production
  (`098037`), puis demandée à Arte : `programs/<id>`, `parentCollections[]`, `SERIES`, `MAGAZINE`,
  `MINI_SERIES` puis `SEASON`. `TOPIC`, `EVENT` et `OTHER_COLLECTION` sont des thèmes, ignorés.
  Au plus 30 questions par rafraîchissement, collections à décrire comprises. Une page en erreur est
  laissée à la fois suivante ; un refus ou une coupure réseau arrête les questions. Les réponses
  restent sur l'appareil (`replaybox_arte`) et sont redemandées après 14 jours, les inconnues d'abord.
- **Famille sans réponse** : un seul Programme, ses Épisodes groupés, jamais masqué. L'ouvrir pose la
  question et montre toute la collection. Sans collection, seules les parties d'un même titre
  (« La tempête se lève (1/2) ») restent groupées. Un concert (ARS ou `genre.id` 5) reste seul : un
  festival numérote ses concerts comme des Épisodes. Si l'Épisode qui nomme la famille n'est plus en
  ligne, un autre membre répond ; si aucun ne l'est, la page dit que le Programme n'est plus en ligne.
- **Id d'une famille** : celui d'un de ses Épisodes, stable d'un listing à l'autre, puis celui de sa
  collection dès qu'Arte la nomme. Épinglages, Progressions et retraits d'« À suivre » de tous les
  Profils suivent (`CatalogDao.moveShow`) : mêmes dates, une trace de suppression sous l'ancien id,
  la ligne la plus récente gardée si les deux existent. Le titre de la collection, connu, remplace
  celui de la famille. Un titre identique ne suffit pas si Arte a dit depuis moins de 14 jours que la
  production n'a pas de collection. Rejoué après chaque Synchro et à l'ouverture
  de la Home, pour les lignes d'un appareil qui ne connaît pas encore la collection. Le format de la
  Synchro ne change pas. Limite : désépingler l'ancien id sur un tel appareil, après le déplacement
  ailleurs, ne désépingle pas la collection.
- **Épinglé absent du listing** (Synchro, réinstallation) : sa page est lue une fois, dans le budget,
  et le Programme ajouté sans Genre. Sur la Home, après le rafraîchissement des autres épinglés, qui
  n'attendent pas Arte. Une Synchro au même moment partage la lecture.
- **1.1.2 et `arte:`** : la 1.1.2 publiée fusionne et renvoie les lignes `arte:` sans les perdre ;
  sans Provider Arte, elle ne peut ni les lire ni les ouvrir.
- **Saisons** : `episodeInfo.season`. Une mini-série sans numéro de Saison devient la Saison 1 si ses
  Épisodes ont des numéros distincts, sinon l'Épisode suivant ne marcherait pas. Un magazine garde le
  nom de ses Saisons (« Saison 17 ») sans numéro : il se lit du plus récent au plus ancien. 10 pages
  au plus par collection (200 Épisodes d'un magazine).
- **Images** : `500x750?type=TEXT` (affiche, titre dessiné par Arte), `1280x720`, `480x270`.
- **Recherche** : dès 3 caractères, une page, aucune question (l'ouverture regroupe). `genre.id` 1 et 4 →
  Documentaire, 2 → Films, 3 → Séries, 5 → Concerts & Spectacles ; absent → aucun Genre.
- **Flux refusés** : `rights.begin` à venir est testé en premier. `ContentUnavailableException` (pas encore en ligne, expiré, géobloqué, 16+) : pas
  de nouvel essai, une phrase en français dans le player, rien dans la Santé. Un 404 = expiré.

Pistes — une seule master porte en général tout. Deux pistes `LANGUAGE="fr"` ne se distinguent que par
`FORCED` et `CHARACTERISTICS` (fixtures `arte_master_documentary.m3u8`, `arte_master_film.m3u8`) :
- sous-titres forcés : `FORCED=YES` (`…version.vf-fra`) ;
- sourds et malentendants : `public.accessibility.describes-music-and-sound` (`…version.vf-mal`) ;
- français complet : `FORCED=NO` sans cette caractéristique (`…version.vo-fra`) ;
- audiodescription : `public.accessibility.describes-video` (`…version.vfaud-fra`) ;
- « confort audio » : `public.accessibility.enhances-speech-intelligibility`, non proposée. Media3 1.9.5
  ignore cette caractéristique en HLS (il ne lit que celles de l'audiodescription, des dialogues, de la
  musique et des sons, et la lecture facile) : `SpeechBoostHlsParsers` rend à ces pistes le rôle
  `ENHANCED_DIALOG_INTELLIGIBILITY`, sur le HLS du replay seulement ;
- `NAME="VO (Forced)"`, `LANGUAGE="en"`, `tv.arte.subtitle.mandatory` : des sous-titres français
  (`…version.vo-fra`) rangés sous la langue de l'audio qu'ils accompagnent.

Choix (`PlaybackChoices`, `PlayerTracks`). Sous-titres activés : le français complet, sinon celui pour
sourds et malentendants. Désactivés : la piste forcée de la langue de l'audio s'affiche seule, et suit un
changement d'audio ; sans elle, rien. Un Flux qui n'a que des pistes forcées n'a pas de bouton
« Sous-titres ». Les pistes forcées et « confort audio » sont écartées chez tous les Providers (« confort
audio » reste si aucune piste simple n'a la même langue et le même type) ; les listes
enregistrées ou mesurées de TF1+, France TV et M6+ n'en contiennent pas (`RecordedTracksTest`). TF1+ et
M6+ n'ont de liste mesurée qu'en Direct. Le rôle ne sépare deux pistes d'une même langue que dans le
replay d'Arte et en Direct ; le replay des autres garde la langue seule.

Aucune piste française : une langue étrangère connue n'est jamais choisie d'office, chez aucun Provider.
La piste forcée s'affiche si elle existe, le bouton « Sous-titres » est éteint et « Désactivés » porte la
coche ; la préférence du Profil n'est pas touchée. Un appui sur le bouton affiche la première piste
étrangère, un second l'éteint, et ni l'un ni l'autre n'est mémorisé ; un choix dans Options vaut comme
avant. En Direct, des sous-titres étrangers allumés par le bouton tiennent après une relance du Flux, et
cèdent la place au français dès qu'il arrive. Une piste de langue inconnue garde la règle Q7.

Mémoire, là où le rôle compte (replay d'Arte, Direct) : le bouton « Sous-titres » ne mémorise que
« activés » ou « désactivés », jamais le type affiché, qui peut être un repli ; choisir « Anglais (VO) »
laisse en place une « Version originale » mémorisée. Le replay des autres Providers ne change pas.

Sous-titres en WebVTT, un fichier pour toute la durée.

Direct d'Arte (non retenu, voir Direct) — `P/config/fr/LIVE` : HLS 720p, fenêtre de 30 min, aucune
piste de sous-titres déclarée. Certains programmes n'ont pas les droits du Direct
(`livestreamRights: false` dans `E/pages/TV_GUIDE/`) ; l'effet sur le Flux de France TV est non vérifié.

## Provider TV5MONDE+

Replay de TV5MONDE, sans compte ni publicité : une Chaîne « TV5MONDE+ » (`tv5mondeplus`), groupe `tv5monde`.
Le Direct « TV5MONDE » vient de France TV (§Direct France TV) et n'y est pas relié : ses ids sont d'un autre
catalogue.

### API (mesurée les 2026-12-31 et 2027-01-01)

Base `V1` = `https://api.tv5mondeplus.com/v1/customer/TV5MONDE/businessunit/TV5MONDEplus`, `V2` = la même en `v2`.
C'est la plateforme de Red Bee Media. Le catalogue est public ; `robots.txt` répond 403, donc aucune règle lue.

- **Listing** — `GET V1/content/asset?assetType=TV_SHOW|MOVIE&pageSize=100&pageNumber=N&onlyPublished=true&allowedCountry=FR`
  → `items[]`, `totalCount` : 706 Programmes et 546 films, soit 8 + 6 = 14 requêtes. `fieldSet=PARTIAL` rend les
  images sans leur `type` ; il revient quand `includeFields` nomme chaque champ (`localized.images.type`…). 100
  films : 185 Ko sur le réseau, 610 Ko de JSON, mesurés avant que l'app demande aussi pays et dates. Fixtures
  `tv5_shows_page1.json`, `tv5_shows_dates.json` et `tv5_movies_page1.json`, celle-ci enregistrée sans `products`.
- **Programme** — `GET V1/content/asset/<id>?includeSeasons=true&includeEpisodes=true` : Saisons et Épisodes en une
  requête, 6 à 9 Ko, à condition de nommer les champs `seasons.…`. Un id inconnu : 404,
  `{"httpCode":404,"message":"UNKNOWN_ASSET"}`. Fixtures `tv5_programme_*.json`.
- **Recherche** — `GET V1/content/search/query/<texte>?types=TV_SHOW,MOVIE&allowedCountry=FR` → `items[].asset` ;
  les champs se demandent avec le préfixe `asset.`. Fixture `tv5_search.json`.
- **Session anonyme** — `POST V2/auth/anonymous`, JSON `{deviceId, device}` → `sessionToken`,
  `expirationDateTime` (30 jours).
- **Flux** — avec `Authorization: Bearer <sessionToken>` : `GET V2/entitlement/<id>/entitle`, puis
  `/play?supportedFormats=dash&supportedDrms=widevine` → `formats[]`. 5 vidéos sur 5 : un seul format DASH,
  Widevine, jusqu'à 1080p, H.264 et AAC, une Period, pas de publicité insérée. L'adresse de licence porte sa propre
  session (`ls_session`). Sous-titres WebVTT dans le manifest : français sur 2 vidéos sur 5, aucun sur 2, d'autres
  langues seulement sur 1. Fixture `tv5_play.json`, session masquée.

**Ce que la France reçoit.** Une publication appartient à des `products` (`channel-XX_74079A`, un par signal
régional), avec ses pays et ses dates. La France est servie par `channel-61` et `channel-29` seuls : avec
« `countries` vide ou contenant FR » sur l'un des deux, 100 Programmes sur 100 et 38 films sur 38 donnent la même
réponse que le filtre du serveur. Ce filtre ne regarde pas les dates : sur les 76 titres français d'une page, 2 n'étaient
pas encore en ligne et 1 ne l'était plus. Il ne filtre pas non plus les Épisodes d'un Programme. L'app fait les deux.

**Non mesuré :**
- la réponse de licence : elle est prise comme du Widevine brut, sans en-tête ajouté (`licenseResponseField` nul,
  dans `Tv5Parsers.stream` seulement). Si c'est faux, aucun Flux TV5MONDE+ ne se lit tant que ce n'est pas corrigé ;
- les refus du Flux (pays, Épisode expiré, session refusée) : aucune réponse vue, les mots attendus sont plus bas ;
- une image plus petite : les adresses données vont jusqu'à 2560x1440 ;
- le téléchargement. `rights.downloadBlocked` existe, vrai ou faux selon les titres.

### Implémentation (`provider.tv5monde`)

- **Ids** : `tv5:<asset>` (Programme et Épisode), `tv5:<asset>:<n>` (Saison ; `n` vide pour un film).
- **Listing** : une fois par jour (`listingMaxAgeMs` 24 h), une page à la fois, 20 requêtes au plus par jour, reprises
  comprises. Une page en échec est redemandée une fois (réseau ou 5xx). Une page vide alors que `totalCount` annonce
  des titres, ou sans `totalCount`, manque aussi. Un refus (401, 403, 429), une coupure du réseau ou plus de 2 pages manquantes
  arrêtent la passe. Ce qui a été lu est gardé : listing incomplet, rien n'est retiré. Une passe sans aucune page est un échec.
- **Pages manquantes** (`Tv5Day`, gardé sur l'appareil : `replaybox_tv5monde_day`) : une heure après, l'app ne demande
  qu'elles, même après un redémarrage ; `listingMaxAgeMs` vaut alors 1 h. Un titre retiré par TV5MONDE ce jour-là part à
  la lecture complète du lendemain.
- **Pause après un échec** (`RefreshPause`, partagée avec RMC+ : `replaybox_tv5monde_pause`) : 1 h après une actualisation
  ratée, 24 h après un refus. Elle retient le listing et la lecture des Programmes en fond, jamais ce que le spectateur
  ouvre. Un Programme en échec attend 1 h, sans retenir les autres. Sans réseau : pas de pause.
- **Textes** : français, sinon le titre d'origine sans synopsis. Le synopsis perd le titre répété et le générique.
- **Genres** (`Tv5Genres`) : `category_new`. Films, Séries, Jeunesse, Divertissement ; Documentaires et Culture et
  art de vivre → Documentaire ; Info et société et Sport → Sport & Info. `subcategory_new` précise films et séries
  (policier, comédie, drame) et range musique et spectacles dans Concerts & Spectacles. Catégorie inconnue : sans Genre.
- **Saisons** : deux Saisons du même numéro n'en font qu'une (« Le journal Afrique », deux « 2025 »). Numérotée
  par année : titre de TV5MONDE, sans numéro, Épisode le plus récent d'abord. Un film = un Épisode.
- **Dates** : des publications qui se suivent n'en font qu'une ; une fin en 3999 ou 4000 veut dire « aucune ». Un
  Épisode ou un titre pas encore ou plus publié pour la France n'est pas listé. La date d'un titre est celle de la France.
- **Session** (`Tv5Session`) : id d'appareil aléatoire fait par l'app, jamais celui de l'appareil. Fichier chiffré
  `replaybox_tv5monde_session`, hors Synchro, transfert local et sauvegarde. Une seule ouverture à la fois ;
  renouvelée une heure avant sa fin, et une fois par appui quand le Flux est refusé par un 401, ou par un 403 dont le mot
  nomme la session ou le jeton. Un autre 403 concerne l'Épisode : pas de nouvelle session. Ni session ni id dans une erreur.
- **Refus** : lus dans `message`. `GEO…` → géobloqué ; `…EXPIRED` (hors session) et 404 → expiré. Le reste : la
  phrase générale du lecteur, et un refus n'est pas relancé sans le spectateur.
- **Téléchargement** : aucun (`DownloadOffer`).

## Cache et mode dégradé (ADR 0002)

Démarrage à froid (mesuré sur la box le 2026-11-07, build release, `adb logcat -s ReplayboxStartup`) :
l'Accueil avec ses données s'affichait 4,1 à 5 s après le lancement du processus, il s'affiche en
2,1 à 2,4 s. Causes trouvées : la Bbox se déclare `ro.config.low_ram`, donc Room y prenait un journal
rollback et chaque écriture du rafraîchissement bloquait les lectures de l'Accueil (WAL forcé) ;
« À suivre » et Favoris lisaient tous les listings (≈ 4 500 Programmes, 1,3 s) pour une douzaine de
lignes (lecture par identifiants) ; `Providers.all` (≈ 350 ms, coffre M6+ chiffré) se lisait sur le
thread principal. L'Accueil s'affiche en deux temps (« À suivre » et Favoris, puis les rails de
Genres) et le rafraîchissement réseau attend que l'Accueil soit affiché. Un build debug reste bien
plus lent (≈ 7 s avant la première image) : mesurer en release. Deux lignes : « Home shown » (données lues), puis
« Home rails laid out » avec les rails placés à l'écran, « En direct » compris ou non.


Room : `shows`, `seasons`, `episodes`, `genre_map` + `progress`, `favorites`. TTL 12 h, refresh au
démarrage en arrière-plan, priorité Home. Provider KO au refresh → servir le cache + bannière
« Données du [date] ». La résolution du Flux reste toujours live (URLs signées, courte durée).

Délais de TF1+, France TV et M6+ (`Deadlines`, connexions au compte comprises) : 20 s par requête, corps
compris ; 60 s pour une page de l'Index TF1 (environ 3,3 Mo) et une page d'un Programme France TV (jusqu'à
8,2 Mo). Valeurs de départ, pas encore mesurées sur la box. Le délai vaut pour un essai, pas pour un
listing entier : une page de l'Index coupée est redemandée comme après une panne. Il passe par le délai
d'appel d'OkHttp, donc échoue en `IOException`, jamais en annulation, et quitter l'écran annule la requête
(`provider.api`, `fetch`). Arte, RMC+ et TV5MONDE+ ont leurs propres délais.

Genres et mise à jour de l'app : `genre_map` garde les Genres tels que chaque Provider les a
mappés ; les règles communes (`Genres.canonical` : Jeunesse exclusive) s'appliquent à la lecture
par `CatalogStore`, donc un Index déjà stocké les suit dès la première lecture après la mise à
jour, même hors ligne. Le mapping propre à un Provider (mots-clés TF1, slugs) ne change qu'avec
un nouvel Index : `refreshListings` recrawle les Chaînes à chaque lancement, sans
regarder le TTL, et l'installation d'un APK redémarre le processus ; tant que ce crawl échoue,
l'ancien Index reste servi (ADR 0002). Pas de version de mapping à incrémenter. Seule exception :
une Chaîne dont le listing est plus jeune que son `listingMaxAgeMs` (Arte, 12 h ; TV5MONDE+, 24 h) est laissée telle
quelle ; son mapping suit donc au plus 12 h ou 24 h après la mise à jour.

Listing partiel (`listsRecentOnly`, Arte) : ce que le foyer a épinglé, ou regardé depuis moins de
30 jours, reste listé depuis le cache quand il sort des pages récentes, sans Genre : il vit dans
Favoris et « À suivre », plus dans les rangées, les grilles ni la Recherche. Un résultat de recherche
distante est ajouté au listing, sans Genre lui aussi, quand on l'ouvre (`CatalogStore.remember`) : sa page y lit son image
et sa Chaîne. Le rafraîchissement suivant le retire, sauf s'il est épinglé ou regardé.

Un Épisode n'a qu'une ligne (`episodes.id`), sous la dernière Saison stockée. Une autre Saison qui le
liste aussi garde une marque dans `programs` (clé `shared:<Saison>\n<Épisode>`, sa position et son
numéro pour valeur) : elle le montre à sa place, sans être relue, et le garde si la première ne le liste plus. Le
schéma ne change pas, et la 1.1.2 ne lit `programs` que par clé exacte : elle ignore ces lignes. Une
Saison qui disparaît (famille passée à sa collection) perd ses marques.

Schéma v5 (2026-11-07) : `episodes` porte `broadcastAt`, `publishedAt`, `availableUntil` (epoch
ms, nullables, cf. chaque Provider) ; la migration 4 → 5 vide les marqueurs `programs` pour que
les Épisodes en cache soient relus avec ces dates.

Fraîcheur (`FreshnessPolicy`, fuseau Europe/Paris, au plus un badge, par priorité) : fin de
disponibilité aujourd'hui → `LastDay` (une fin à 00:00 compte pour la veille), sinon dans 1 à 7
jours calendaires → `DaysLeft(n)` (demain = 1) ; diffusion la veille à partir de 18:00 →
`LastNight` ; mise en ligne (à défaut diffusion) il y a moins de 48 h → `New`. Un Épisode dont la
fin est passée (`isExpired`) n'a aucun badge. Une date null saute sa règle.
## Player

Media3/ExoPlayer, DASH et HLS auto-détectés. **Sous-titres FR activés par défaut** quand la piste
existe (choix produit, PRD §utilisateurs), toggle en un appui. Erreur de résolution → 1 retry (aucun
après un refus ou un blocage de zone) → écran d'erreur avec bouton Réessayer. Reprendre : position
sauvegardée à 5 s d'intervalle + à la pause, qu'elle vienne du spectateur, d'un appel, d'une autre app ou de la session média. Un déplacement
fait pendant la pause est écrit dans les 5 s.

Erreurs de lecture (`PlaybackRecovery`, issue #173, remplace « Round 8 Q2 ») : la règle du Direct.
- La première signe un nouveau Flux en silence, à la même position ; une deuxième avant 30 s de lecture
  cumulée affiche « Flux indisponible ». Pauses et remises en tampon ne comptent pas comme de la lecture ;
  « Réessayer » remet le compte à zéro.
- Pendant une pause, rien n'est demandé avant la reprise, d'où qu'elle vienne (télécommande, fenêtre PiP,
  session média) : elle part de là où l'on s'est déplacé entre-temps. Sous « Reprendre / Débuter », la
  question reste posée et la réponse ouvre le nouveau Flux.
- Une coupure réseau (`LiveConnection`) ne compte pas dans ces 30 s, tant que « Connexion perdue » n'existe
  pas ici : elle est rattrapée en silence, sauf si aucune image n'est revenue depuis l'erreur précédente, ou
  à la septième en moins de 30 s de lecture (un serveur qui raccroche toujours, pas un Wi-Fi instable).
- La relance garde la vitesse et le Profil qui regardait.

Sous-titres (mesuré, lot 5/6 M1) : France TV → WebVTT side-loadé (`Stream.subtitleUrl`,
`SELECTION_FLAG_DEFAULT`, le manifest retire lui-même ses pistes texte, cf. §Provider France TV) ;
TF1 → pistes dans le manifest MPD (mesuré M0, flag default non vérifié contenu par contenu).
Garantie « activé par défaut » : à `onTracksChanged`, si une piste texte existe et n'est pas
sélectionnée → override Media3 sur la piste par défaut : `fr` d'abord, sinon `qsm`, sinon la
première dont la langue est inconnue (décision Q7, restreinte le 2026-12-22 : jamais une langue
étrangère connue). Toggle un appui : bouton « Sous-titres » des contrôles et touche CC
(visible seulement si une piste texte existe — pas de bouton = pas de promesse),
`setTrackTypeDisabled(TRACK_TYPE_TEXT, …)` + ré-sélection. Pas de piste pour un contenu → pas de
bouton, pas d'échec.

Options (décisions Q2–Q10, `PlaybackChoices`) : un panneau ouvert depuis les contrôles ou la touche
MENU. Chaque rangée vient des pistes réellement exposées par le lecteur, rien n'est inventé ; une
rangée sans choix est masquée. Audio : Français / Version originale / Audiodescription (codes
ci-dessus). Sous-titres : Désactivés + pistes. Une autre langue porte son nom français, quel que soit
celui de la playlist, plus ce qui la distingue (« Allemand (malentendants) ») ; le nom de la playlist ne
sert que si la langue est inconnue (`qfr`, `mul`…), voir DESIGN.md « Options panel ». Qualité : Auto + hauteurs ≥ 576 présentes, appliquées
en plafond (`setMaxVideoSize`). Vitesse : 0,75× à 1,5×, remise à 1× à chaque Épisode, gardée quand le Flux est relancé. Le type
d'audio et le plafond de qualité sont mémorisés sur l'appareil (SharedPreferences `playback`).
TF1 : pistes à valider une fois connecté (Q10).

### Essai DRM : le son sans l'image (2026-12-26)

Mesuré sur le Pixel (Android 17), comptes TF1+ et M6+ connectés, avec un APK d'essai jamais fusionné :
service au premier plan, écran éteint par sa minuterie, puis lecture relancée par la touche média. Deux
façons de cacher l'image : couper la piste vidéo, ou laisser Android retirer la surface.

| Flux | Protégé | Piste vidéo coupée | Surface seule retirée |
|---|---|---|---|
| TF1, Direct | non | 8 min sans coupure | 2 min sans coupure |
| TF1+, Épisode (TMC) | Widevine | 5 min sans coupure | 49 s sans coupure |
| M6, Direct | Widevine | 4 min sans coupure | 1 min sans coupure |
| M6+, Épisode | Widevine | 2 min sans coupure | 39 s sans coupure |

Les 10 min prévues par essai n'ont pas été atteintes : ce sont les durées réelles. Au réveil, l'image
revient seule en moins d'une seconde. Ni TF1+ ni M6+ ne refusent le son sans l'image.
La piste coupée est retenue : l'image n'est alors ni décodée ni téléchargée.

**Licence persistante** (`KEY_TYPE_OFFLINE`, URL et en-têtes ordinaires de la lecture) : accordée par les deux.
TF1+ la limite à 24 h, M6+ n'annonce aucune durée (`queryKeyStatus` : valeur maximale). La licence de
lecture ordinaire de TF1+ dit `PersistAllowed=False`, celle de M6+ `True`. Chaque licence obtenue a été
supprimée aussitôt ; aucune lecture hors ligne n'a été essayée.

### Téléchargement : ce que chaque Provider accorde (2026-12-27)

Mesuré pour #62, sans compte, depuis la France. TF1+ et M6+ : voir la licence persistante ci-dessus.

**France TV** a une vraie voie de téléchargement, protégée, à côté du Flux en clair de la lecture :
- `k7` avec `offline=true` (`os=android` ou `androidtv`) rend `drm: true`, `license_type: "offline"`, un
  manifest DASH `…_DRM.ism` et des débits conseillés (`offline` : 300, 600 et 1500 kb/s).
- `downloadable: false` est appliqué par le serveur : HTTP 422, `code: 2022`, « Cette vidéo n'est
  malheureusement pas disponible en téléchargement. » 4 Épisodes demandés, 2 de chaque sorte ; dans les
  fixtures, le champ est vrai pour 61 Épisodes sur 104, faux pour 41, absent pour 2. Pour ces Épisodes,
  `drm-token` rend quand même un jeton : c'est la réponse de `k7` qui fait foi.
- Jeton : `POST https://k7.ftven.fr/drm-token`, JSON `{"id": <si_id>, "drm_type": "widevine",
  "license_type": "offline"}` → `token`, `end_at`. Le JWT dit `storable: true` et expire en 10 min.
- Licence Widevine : `POST https://FTVP4EDQ.anycast.nagra.com/FTVP4EDQ/wvls/contentlicenseservice/v1/licenses`,
  en-tête `nv-authorizations: <token>`, réponse brute. L'hôte vient du manifest (`LA_URL` PlayReady, `prls`
  remplacé par `wvls`).
- Licence persistante accordée (Android 14, Widevine L3) : **31 jours** (2 699 998 s), sans limite après la
  première lecture, sans renouvellement. Rechargée avec `restoreKeys`, puis supprimée. Une vidéo lue sans
  réseau n'a pas été essayée.
- Le manifest et le segment d'initialisation protégés se lisent sans signature. En clair, les deux répondent
  403 sans elle, et elle expire en 10 min.
- Même échelle que le Flux en clair : 576p 404, 720p 767, 900p 1232, 1080p 2083 et 3512 kb/s, audio 192 kb/s.
  En 720p, 1 h 32 pèse environ 660 Mo (calculé). Les sous-titres `qsm` sont dans le manifest, en clair.

**Arte** : HLS en clair, sans signature ni clé. La réponse du player ne dit rien du téléchargement : seulement
`rights.begin`/`end` et `restriction`. Ses CGU ne permettent que le téléchargement temporaire (72 h) dans
l'app officielle (§Provider Arte). En 720p H.264, 1294 kb/s en moyenne : 53 min pèsent environ 510 Mo (calculé).

**Choix d'Arnaud** (2026-12-28), risques acceptés : le Flux en clair de France TV pour tous les Épisodes, y
compris ceux marqués `downloadable: false` ; Arte, 72 h au plus, hors de ses CGU ; M6+ avec un compte gratuit,
alors que des sites tiers réservent le téléchargement à l'offre M6+ MAX (pages officielles non lues).

**TV5MONDE+** (2027-01-01) : rien n'est proposé. Licence persistante non mesurée, et certains titres portent
`downloadBlocked: true` (§Provider TV5MONDE+).

### Essai : lire sans réseau (2026-12-28)

Mesuré sur le Pixel (Android 17), comptes TF1+ et M6+ connectés, avec un APK d'essai jamais fusionné. Un
Épisode par Provider, 2 min en 720p, téléchargé par le `DownloadManager` de Media3, puis lu depuis le cache
seul. Le réseau était coupé pour l'app seule (`cmd connectivity set-package-networking-enabled false`) : le
mode avion n'a pas été essayé.

| Provider | Licence | Lu sans réseau, saut compris | Poids de 2 min |
|---|---|---|---|
| France TV | aucune | image, son | 14 Mo |
| TF1+ (TMC) | persistante, 86 398 s | image, son, sous-titres | 16 Mo |
| M6+ (M6) | persistante, aucune durée annoncée | image, son, sous-titres | 42 Mo |
| Arte | aucune | image, son (pas de sous-titres français sur ce titre) | 19 Mo |

Non vérifié : les sous-titres de France TV à la lecture, un Épisode TF1+ sans DRM, la lecture après
l'expiration des 24 h.

À savoir pour l'implémentation :
- **Licence** : `DownloadRequest.toMediaItem()` ne la reprend pas. Sans `DrmConfiguration.setKeySetId`, la
  lecture avance sans image et sans erreur. L'`OfflineLicenseHelper` demande son propre `DrmSessionManager`.
- **Signature France TV** : le jeton du manifest (`hdnea`) expire en 10 min, celui du chemin, dont héritent
  les segments, en 5 h 50 de plus. Un Téléchargement interrompu a repris 11 min après avec la même adresse.
- **Clé de cache** : Media3 donne aux segments DASH leur adresse complète pour clé, jeton compris. Avec une
  adresse signée de nouveau, tout est retéléchargé : la clé doit perdre la requête et le jeton du chemin, et
  l'hôte pour M6+ (`*.cdn.bedrock.tech`, serveur donné par la redirection, qui peut changer).
- **Suppression** : `removeAllDownloads` a laissé 386 Mo sur 487, sans doute les segments rangés sous une
  ancienne adresse. À revérifier une fois la clé corrigée.
- **Sous-titres France TV** : langue `qsm` dans le manifest, à choisir en plus de `fr`.
- La plage demandée à `getDownloadRequest` n'est pas enregistrée : une reprise prend l'Épisode entier.

## Recherche

Cross-chaînes, dès 1 caractère (recherche locale, pause de 150 ms entre deux touches), fusion des
Provider.search() par titre normalisé (casse/accents) ; les filtres Chaîne et Genre de l'écran
s'appliquent avant la fusion. La recherche TF1 est locale, sur l'Index stocké de chaque Chaîne du
groupe ; tant que l'Index n'est pas stocké (premier lancement), la seule Chaîne `tf1` retombe sur
searchPrograms distant (une fois, pas cinq), à partir de 3 caractères seulement. France TV : filtrage local du cache (pas de route de
recherche découverte). M6+ et RMC+ : listing stocké, sans recherche distante. Arte : recherche distante, en deux temps. Les réponses locales s'affichent
d'abord, avec ce que le cache d'Arte contient ; le serveur d'Arte est interrogé après 1,2 s sans touche, 5 s
au plus. Ce qu'il trouve s'affiche toujours, après les titres qui contiennent la requête. En échec ou trop lent, le cache d'Arte reste, sans message. Quand le focus est déjà dans les
résultats, ceux d'Arte se placent après. TV5MONDE+ suit la même règle, à partir de 3 caractères.
Chaque serveur s'affiche dès qu'il répond, sans attendre l'autre ; la recherche se termine avec le dernier. Les résultats
déjà à l'écran ne bougent qu'une fois au plus : la réponse du second serveur se place après. Classement (`SearchRanking`) : titre qui commence par la requête, puis titre
qui la contient ; égalités départagées par `recentEpisodeCount` décroissant, puis ordre d'arrivée.
Les rails Genre de la Home sont plafonnés à 40 cartes.

## Auto-update

Au lancement : `GET /repos/ouro84/replaybox/releases/latest` (API GitHub) → si tag > version courante,
notification → téléchargement APK → intent d'installation. Silencieux si à jour.

Mesuré le 2026-11-06 (fixture `github_release_latest.json`) : `tag_name` `vX.Y.Z`, `draft`,
`prerelease`, `assets[]` {`name`, `state` (`uploaded`), `size`, `browser_download_url`}. Le repo
doit être **public** : en privé, l'API et `browser_download_url` répondent 404 sans token (aucun
token ne vit sur la box). Appel non authentifié (60 req/h/IP), un seul par lancement d'Activity ;
dans NOUVEAU, tant que le transfert attend la mise à jour d'ANCIEN, un second par processus pour le
tag v1.1.1 (espacé de 10 min après un échec, « Transfert local »).

Implémentation (`app.update`) :
- Asset retenu : celui qui finit par `-release.apk` et `state == uploaded` ; release ignorée si
  draft, prerelease ou tag non `X.Y.Z`. Comparaison semver numérique.
- À jour (ou release plus ancienne, 404, réseau KO) : aucune autre requête, état `Idle`, les APK
  téléchargés précédemment sont purgés. Toute erreur est silencieuse (log `AppUpdater`).
- Plus récente : téléchargement dans `cacheDir/updates/replaybox-X.Y.Z.apk` (via `.part`, taille
  vérifiée contre `size`, réutilisé s'il est déjà complet) → état `Ready`.
- Contrôle du package (`ApkCheck`, derrière la fonction `accept` de l'`AppUpdater` : tests purs) :
  chaque APK, téléchargé ou réutilisé, est lu par `PackageManager.getPackageArchiveInfo` avant d'être
  proposé. L'updater de l'app n'accepte que son propre package (ANCIEN accepte aussi NOUVEAU : c'est
  ainsi que ses utilisateurs passent) ; une release de secours d'ANCIEN publiée en `latest` n'est donc
  jamais proposée à NOUVEAU. Refusé ou illisible : supprimé, vérification en échec. Refusé (lu, mais
  pas le bon package ou la bonne version) : la release (version et taille, prefs `replaybox_update`,
  une paire de clés par updater) n'est plus jamais téléchargée ; illisible : rien n'est retenu, la
  vérification suivante retélécharge (l'updater d'ANCIEN, 10 min après) : sans cela, chaque démarrage de NOUVEAU téléchargerait ~11 Mo pour les refuser. Une
  autre release, ou la même republiée avec une autre taille, est essayée. La signature n'est
  pas vérifiée ici : l'installeur refuse une mise à jour signée autrement que le package installé.
- Échec de la vérification (réseau, GitHub) : un APK complet déjà sur le disque, plus récent que la
  version courante et accepté, est proposé quand même (l'autorisation « sources inconnues » tue le
  processus ; le suivant ne doit pas perdre le téléchargement). `MainActivity` relance la vérification
  dans une activité neuve **ou** dans un processus neuf (`lastCheck` encore nul), pas seulement sans
  état sauvegardé.
- « Notification » = **bandeau in-app** en tête de la Home (« Mise à jour X.Y.Z prête » +
  « Installer ») : les launchers TV n'affichent pas les notifications système. L'intent
  d'installation (`ACTION_VIEW` sur un `content://` du `FileProvider` `<applicationId>.updates` :
  `io.github.ouro84.replaybox.updates` depuis 1.1.2, `com.replaybox.updates` avant)
  ne part **que** sur appui. Si « sources inconnues » n'est pas encore accordé à Replaybox,
  l'appui ouvre d'abord `ACTION_MANAGE_UNKNOWN_APP_SOURCES` ; l'utilisateur ré-appuie ensuite.
- Mesuré sur la Bbox (06/11) : l'écran système est `com.android.tv.settings/…ExternalSourcesActivity`
  (liste, Replaybox « Non autorisé » à basculer). Basculer le droit **tue le processus**
  Replaybox (comportement Android) : après l'autorisation unique, relancer l'app ; l'APK déjà
  téléchargé est réutilisé (même hors ligne, voir plus haut), le bandeau revient, l'appui ouvre le
  prompt système « Voulez-vous mettre à jour cette application ? ».

Release par tag, mesuré le 2026-12-17 (fixture `github_release_tag_v1.1.1.json`, réduite aux champs
lus) : `GET /repos/ouro84/replaybox/releases/tags/v1.1.1` répond la même forme que `latest`
(`tag_name`, `draft`, `prerelease`, `assets[]` {`name`, `state`, `size`, `browser_download_url`}) ;
`GitHubReleaseParser` la lit telle quelle. Dans cette release l'asset debug vient **avant** le
release (`replaybox-1.1.1-debug.apk`, 14 820 532 o, puis `replaybox-1.1.1-release.apk`, 11 073 626 o) :
la règle du suffixe `-release.apk` reste celle qui choisit. Tag inconnu : 404, traité comme « rien
de publié ». `GitHubUpdateSource(releaseUrl = GitHubUpdateSource.releaseByTag(tag))` sert la seconde
instance de l'updater du nouveau package (« Transfert local », Interface).

## Google (Synchro)

Connexion à un compte Google par foyer et fichier unique dans le dossier caché `appDataFolder` du
Drive de l'utilisateur (ADR 0003). Code : `core.google` (`GoogleAccount`, `AccountPicker`,
`DriveAppDataClient`). Scope unique : `https://www.googleapis.com/auth/drive.appdata`. La connexion
passe par le **sélecteur de compte de Play services sur tous les appareils, box comprise** (décision
d'Arnaud du 2026-12-15, Q26), avec le même compte Google sur la box et le téléphone. OAuth (révocation)
et Drive REST v3 en OkHttp, sans bibliothèque cliente Google.

Statut des mesures : **mesuré** = appelé le 2026-12-15 ; **documenté, pas encore mesuré** = forme
tirée de la documentation Google (fixture écrite à la main, valeurs `FAKE-…`), à mesurer à la première
connexion sur un appareil (il faut un utilisateur connecté).

### Pourquoi pas le device flow (code sur la box)

Mesuré le 2026-12-15 avec le client « TVs and Limited Input devices » d'Arnaud :
`POST https://oauth2.googleapis.com/device/code` (`client_id`, `scope=…/drive.appdata`) répond 400
`{"error":"invalid_scope","error_description":"Invalid device flow scope:
https://www.googleapis.com/auth/drive.appdata"}` (fixture `google_device_code_invalid_scope.json`).
Même refus pour l'alias `drive.appfolder` et pour `drive.appdata drive.file`. Acceptés : `drive.file`,
`openid`, `email` (200 `{device_code, user_code: AAA-AAA-AAAA, expires_in: 1800, interval: 5,
verification_url: "https://www.google.com/device"}`). La page Google « OAuth 2.0 for TV and
Limited-Input Device Applications » liste pourtant `drive.appdata` parmi les scopes permis, et l'ADR
0003 s'appuie dessus. Le device flow est donc retiré de l'app : plus de client TV, plus de secret dans
l'APK ; les propriétés Gradle `replaybox.oauth.tvClientId` / `tvClientSecret` ne servent plus.

### Sélecteur de compte (box et téléphone)

- `play-services-auth` **20.7.0** : première version avec `Identity.getAuthorizationClient`,
  `AuthorizationRequest` et `AuthorizationResult.getAccessToken()` (absents de 20.6.0, vérifié dans les
  AAR de Google Maven). Dépendances (fragment 1.0.0, play-services-base 18.0.1) compatibles compileSdk 33
  / AGP 7.4.2 ; 21.6.0+ tirent kotlinx-coroutines 1.8.0 et kotlin-stdlib 1.8.21, évitées.
- Clients OAuth **Android** du projet Google Cloud, sans secret, un par package (`com.replaybox`,
  `io.github.ouro84.replaybox`) et par SHA-1. **Le SHA-1 que Play services voit est celui de
  l'ancienne clé debug** (`6F:E4:…:D9:5F`), sur toutes les versions d'Android : avec la rotation APK
  Signature Scheme v3 (« Releases »), `PackageManager` (`GET_SIGNATURES`) renvoie le plus ancien
  signataire de la lignée, pas la clé de release. Mesuré sur la Bbox le 2026-12-17 : avec les seuls
  clients au SHA-1 de release (`DC:31:…`), le sélecteur échoue en `UNREGISTERED_ON_API_CONSOLE`. Il
  faut donc les clients à l'ancienne clé pour les deux packages ; ceux à la clé de release restent
  (docs/setup/google-sync.md). Un build debug sans le kit de signature (CI, clone) est signé par la
  clé debug locale, sans client : pas de connexion possible.
- Configuration incomplète → `SETUP`, sans nouvel essai automatique, que la page Synchronisation dit
  à part (« Replaybox n'est pas encore configurée chez Google », pas un problème du compte) :
  - un APK sans client correspondant : `DEVELOPER_ERROR` (10), ou un autre code dont le message porte
    `UNREGISTERED_ON_API_CONSOLE` (le code exact reçu par l'app reste à relever sur la Bbox). Le
    journal ne garde que le code et ce mot, jamais le message brut de Google ;
  - l'API Drive non activée dans le projet Cloud : 403 `accessNotConfigured` (`errors[].reason`, vu sur
    la Bbox le 2026-12-17) ou `SERVICE_DISABLED` (`details[].reason`). Avant, ce 403 tombait en
    « Google ne répond pas » et se réessayait toutes les 30 s.
- Disponibilité : `GoogleApiAvailability.isGooglePlayServicesAvailable` ; tout autre code que `SUCCESS`
  (1 absent, 2 trop ancien, 3 désactivé, 9 invalide, 16 API indisponible, 18 mise à jour en cours…)
  → `PLAY_SERVICES_UNAVAILABLE` et `syncAvailable == false` (l'UI masque la Synchro). Un
  `ApiException` `API_NOT_CONNECTED` (17), `SERVICE_DISABLED` ou `SERVICE_VERSION_UPDATE_REQUIRED` donne
  la même erreur.
- Connexion : `authorize(AuthorizationRequest(scopes = [drive.appdata]))` → jeton d'accès directement si
  un compte a déjà consenti, sinon `PendingIntent` à lancer (sélecteur + consentement), puis
  `getAuthorizationResultFromIntent`. Un accord dont `grantedScopes` n'a pas `drive.appdata` (case
  décochée) est refusé (`DENIED`).
- Renouvellement : silencieux, **épinglé au compte choisi** (`setAccount(Account(e-mail, "com.google"))`)
  pour qu'un appareil à plusieurs comptes Google ne change pas de compte ni ne redemande ; après
  `GoogleAuthUtil.clearToken` du jeton refusé sur un 401. Une réponse « consentement nécessaire » au
  renouvellement → « reconnexion nécessaire ». Durée de vie non fournie par Play services : renouvelé
  après 30 min.

Non mesuré : rien n'a tourné sur un appareil dans la PR E.

### Jetons

- Play services garde l'accord ; Replaybox n'a **aucun refresh token**. `EncryptedSharedPreferences`
  `replaybox_google_sync` (clé maître Keystore AES256-GCM, écritures `commit()` hors thread principal)
  garde « connecté », l'e-mail et l'indicateur « reconnexion nécessaire ». Fichier illisible (clé
  Keystore perdue) = déconnecté.
- Jeton d'accès : en mémoire seulement, horloge monotone ; renouvelé 60 s avant l'échéance, ou sur un
  401. Plusieurs 401 simultanés avec le même jeton ne le renouvellent qu'une fois.
- Jamais en log : `toString` des types qui portent jeton, e-mail, corps HTTP ou contenu synchronisé les
  masque ; les messages d'erreur portent l'étape et le statut HTTP seulement.

### E-mail du compte

Celui que donne Play services (`toGoogleSignInAccount().email`), sinon
`GET https://www.googleapis.com/drive/v3/about?fields=user(emailAddress)` — `about.get` accepte le
scope `drive.appdata` : l'e-mail s'affiche **sans** ajouter `openid email`. Lu à la connexion, après
l'enregistrement de celle-ci ; en échec (API Drive pas encore activée, hors réseau), connecté sans
e-mail (et sans épinglage du compte). `about` est alors relu après chaque Synchro qui aboutit
(`GoogleAccount.lookUpMissingEmail`, à côté de la Synchro, une lecture à la fois), jusqu'à ce qu'il
donne l'e-mail : l'en-tête de Paramètres > Synchronisation l'affiche sans reconnexion, et les
renouvellements du jeton sont dès lors épinglés au compte. Coût : une requête `about` de plus par
Synchro tant que l'e-mail manque. Hors réseau, 401, 408, 429, 5xx, 403 de quota dépassé
(`userRateLimitExceeded`…) ou réponse inattendue : relu à la Synchro suivante. Une réponse définitive
(2xx sans e-mail, autre 4xx) arrête les lectures jusqu'à la connexion suivante (mémoire seulement) : après une Synchro qui a abouti, elle vise `about` lui-même. Pas à la
connexion : l'API Drive peut ne pas encore être activée. Le log dit comment la lecture a fini
(`sync: e-mail lookup, HTTP 403 (NEEDS_SIGN_IN)`), jamais l'e-mail.
Documenté, pas encore mesuré (`google_drive_about.json`).

### Déconnexion

`POST https://oauth2.googleapis.com/revoke`, formulaire `token=<jeton d'accès>` (révoque l'accord de
Replaybox pour ce compte), puis `GoogleAuthUtil.clearToken`. Sans jeton en mémoire, Play services en
redonne un en silence. 200 = révoqué ; 400 = déjà invalide, traité comme révoqué. La déconnexion locale
a toujours lieu (données locales gardées) ; si la révocation n'a pas pu partir (hors réseau, pas de
jeton), le résultat le signale. Documenté, pas encore mesuré.

### Drive REST v3 (`appDataFolder`)

Tout appel porte `Authorization: Bearer <jeton>` ; un 401 rend le jeton refusé pour un plus récent et
réessaie une fois ; un second 401, ou un 403 `insufficientPermissions` / `authError`, passe le compte
en « reconnexion nécessaire » (`NEEDS_SIGN_IN`). Documenté, pas encore mesuré.

| Opération | Requête |
|---|---|
| Trouver | `GET /drive/v3/files?spaces=appDataFolder&q=name = 'replaybox-sync.json' and trashed = false&orderBy=createdTime&fields=nextPageToken,files(id,name,version,modifiedTime,createdTime)&pageSize=100`, pages suivies par `pageToken` — la copie la plus ancienne gagne |
| Métadonnées | `GET /drive/v3/files/{id}?fields=id,name,version,modifiedTime` |
| Contenu | `GET /drive/v3/files/{id}?alt=media` (après les métadonnées) |
| Créer | `POST /upload/drive/v3/files?uploadType=multipart&fields=…`, `multipart/related` : `{"name":"replaybox-sync.json","parents":["appDataFolder"],"mimeType":"application/json"}` puis le contenu JSON ; puis relecture de la liste : si une copie plus ancienne existe (autre appareil plus rapide), la nôtre est effacée et la création répond `CONFLICT` (télécharger la plus ancienne, fusionner, mettre à jour) |
| Mettre à jour | `PATCH /upload/drive/v3/files/{id}?uploadType=media&fields=…`, corps JSON |
| Effacer | `DELETE /drive/v3/files/{id}` (204) pour chaque copie ; un 404 compte comme déjà effacé |

Hôte `https://www.googleapis.com`. `version` (chaîne int64) : « a monotonically increasing version
number for the file », change à chaque écriture. **Pas de précondition d'écriture** en v3 (aucun
`If-Match` documenté sur `files.update`) : la mise à jour conditionnelle relit `version` puis écrit,
et répond `CONFLICT` si elle a bougé ; la fenêtre entre les deux appels reste ouverte.

Erreurs (`{"error":{"code","message","errors":[{"domain","reason"}]}}`) : 403 `storageQuotaExceeded` →
`DRIVE_FULL` ; 403 `userRateLimitExceeded`, `rateLimitExceeded`, `dailyLimitExceeded`, `quotaExceeded`
et 408 / 429 / 5xx → `RETRY_LATER` ; 403 `insufficientPermissions` / `authError` → `NEEDS_SIGN_IN` ;
404 → `NOT_FOUND` ; coupure réseau → `OFFLINE` ; le reste → `SERVICE`. Fixtures
`google_drive_{files_list,files_list_empty,files_list_page1,files_list_page2,files_list_other_first,file,
about,error_rate_limit,error_storage_quota,error_insufficient_scopes,error_auth,error_not_found}.json`.

Heure du serveur : l'en-tête `Date` de la dernière réponse Drive, plus le temps écoulé depuis (horloge
monotone), sert de `serverNow` au contrôle d'horloge de la fusion (`DriveAppDataClient.serverTime()`).

### Synchro : déclencheurs et écran

Code : `core.sync.SyncOrchestrator` (une instance, `ReplayboxApplication.syncOrchestrator`, sur le scope
IO de l'app). Une Synchro = trouver le fichier, le télécharger, fusionner (`Syncer.sync(texte,
serverNow)`), écrire le résultat s'il diffère. Une seule à la fois ; les demandes reçues pendant qu'une
tourne se regroupent en **une** Synchro de plus.

| Déclencheur | Quand |
|---|---|
| Premier plan | `MainActivity.onStart` : démarrage à froid et chaque retour. La première attend la lecture des Profils (donc le transfert local quand il existe). Sautée si une Synchro a abouti dans ce processus il y a moins d'une minute, sans problème depuis, et pendant le parcours de connexion (retour du sélecteur de compte Play services avant que sa réponse n'arrive) : la Connexion demande la sienne. Ce saut dure 2 minutes au plus, si la réponse du sélecteur ne revient jamais. |
| Écriture locale | Invalidation Room de `profiles`, `profile_settings`, `profile_regions`, `progress`, `favorites`, `up_next_dismissals` ; 30 s après la dernière. Sautée sans réseau si le document de l'appareil est celui laissé par la dernière Synchro (les écritures de la Synchro elle-même reviennent par là). |
| Lecteur | Rien tant qu'une vidéo est censée jouer à l'écran (`playWhenReady`, hors fin de vidéo, entre `ON_START` et `ON_STOP`) : elle écrit la Progression toutes les 5 s. Une pause, la fin, Home, la mise en veille ou la sortie du lecteur : une Synchro complète 2 s plus tard (jamais aussitôt : la dernière écriture de Progression passe d'abord), même sans changement ici, ce qui répare une écriture perdue dans une course entre appareils (Drive n'a pas de précondition d'écriture). |
| Connexion | Juste après « Se connecter avec Google » ou « Se reconnecter » (première connexion : la fusion n'efface rien). Demandée deux fois (le compte qui passe connecté, puis la fin du parcours de connexion ; seulement la seconde quand « Se reconnecter » garde le compte connecté) : **une** Synchro par connexion, reconnue au compteur de connexions de `GoogleAccount` (une déconnexion suivie d'une connexion reste deux connexions même si l'état ne montre que la dernière). La seconde demande est ignorée, même après un échec, qui se reproduirait une seconde plus tard ; sauf après « reconnexion nécessaire », le seul problème qui propose « Se reconnecter ». |
| Fusion périmée | `Merged.stale` (une écriture locale est arrivée pendant la fusion) : une Synchro 5 s plus tard, 3 fois de suite au plus ; ensuite le déclencheur ordinaire suivant s'en charge. |
| Manuel | « Synchroniser maintenant ». |

Pas de tâche de fond quand l'app ne tourne pas (pas de WorkManager). `com.replaybox` ne synchronise plus
rien une fois ses données passées au nouveau package (« Transfert local ») : c'est lui qui synchronise.

Le contrôle « rien n'a changé ici » compare au document lu juste avant la fusion, pas après l'envoi :
une écriture arrivée pendant la Synchro part à la suivante. Une fusion qui a écrit ici l'annule.
Une exception pendant une Synchro (bug base ou codec) devient « réessaie plus tard », jamais un crash.

Transport : pas de fichier → `sync(null)` puis `create` ; `CONFLICT` à la création (un autre appareil a
créé le sien avant) → on recommence (télécharger la copie la plus ancienne, fusionner, `update`).
Fichier trouvé → `download`, fusion, `update(id, texte, version lue)` ; `CONFLICT` (écrit entre-temps)
ou `NOT_FOUND` (effacé ailleurs entre-temps) → on recommence. 4 passes au plus, puis « réessaie plus
tard ».

Jamais d'écriture dans Drive après `RemoteTooNew`, `RemoteUnreadable` ou `ClockSuspect` ; pas de nouvel
essai automatique non plus (le déclencheur suivant réessaie). `OFFLINE`, `RETRY_LATER`, `SERVICE` et les
conflits à répétition : nouvel essai après 30 s, puis 1 min, 2 min… jusqu'à 30 min, remis à zéro par un
succès ; le premier plan et « Synchroniser maintenant » essaient tout de suite, une écriture locale
attend l'essai prévu. Les écritures locales sont déjà dans Room : rien ne se perd, la Synchro suivante
les envoie. `DRIVE_FULL`, `NEEDS_SIGN_IN`, `PLAY_SERVICES_UNAVAILABLE` et un problème de
configuration (`SETUP` : appli inconnue de Google, API Drive non activée) : affichés, sans essai
automatique. Après un échec que seul l'utilisateur corrige (ceux-là, `RemoteTooNew`,
`RemoteUnreadable`, `ClockSuspect`), les écritures locales et les arrêts de lecture ne relancent rien ;
le premier plan et « Synchroniser maintenant » réessaient, un succès lève l'arrêt.

Déconnexion pendant une Synchro : elle est annulée (une fusion est une transaction Room, appliquée
entière ou pas du tout) et aucune écriture Drive ne part une fois déconnecté. Se déconnecter garde les
données locales et oublie l'heure de la dernière Synchro.

« Effacer les données synchronisées » : confirmation, puis `clear()` supprime toutes les copies, sur le
scope de l'orchestrateur (quitter la page ne l'interrompt pas). Une fois Drive d'accord, cet
appareil met sa Synchro **en pause** (il réécrirait aussitôt ses données), sous le verrou des
Synchros, si bien qu'une Synchro demandée entre-temps n'écrit rien, jusqu'à « Synchroniser
maintenant », qui repart de ses données : c'est aussi la sortie de `RemoteUnreadable`. Les autres
appareils connectés réécrivent les leurs à leur prochaine Synchro. Données locales gardées.

État gardé : SharedPreferences `replaybox_sync` (`last_sync_at`, `paused`) ; le problème en cours reste
en mémoire (la Synchro suivante le retrouve). L'UI ne lit que `SyncOrchestrator.state` : le compte
Google (lecture Keystore) n'est touché que hors du thread principal.

Écran Paramètres > Synchronisation (DESIGN.md « Paramètres ») : déconnecté, ce que fait la Synchro et
« Se connecter avec Google » ; connecté, le compte, « Synchronisé il y a … » ou le problème, « Synchroniser
maintenant », « Se déconnecter », « Effacer les données synchronisées » ; reconnexion nécessaire,
« Se reconnecter » (aussi quand Drive refuse l'accord d'un compte encore connecté) ; sans Play
services, la raison seule. Le résultat du sélecteur de compte est reçu par `MainActivity`, pas par la
page : il arrive même si la page a été quittée ou l'activité recréée pendant le sélecteur. Pas
d'alerte système : un problème à corriger s'affiche aussi en bandeau sur l'Accueil (DESIGN.md
« Sync notice »), non focusable, qui renvoie à Paramètres > Synchronisation.

## Releases

Version unique : `replaybox.version=X.Y.Z` dans `gradle.properties` (semver, chaque partie 0..99) ;
`versionCode` dérivé `X*10000 + Y*100 + Z`, donc toujours croissant avec le tag. Une release =
`scripts/release.ps1` lancé sur `main` à jour et propre (build **local**, pas de CI de PR à ce
stade — décision du 06/11) : tests + `assembleDebug assembleRelease`, tag annoté `vX.Y.Z`, GitHub
Release avec deux assets `replaybox-X.Y.Z-release.apk` (celui que l'auto-update télécharge) et
`replaybox-X.Y.Z-debug.apk`. `-DryRun` construit sans taguer ni publier.

Depuis 1.1.2, les deux APK sont NOUVEAU (`io.github.ouro84.replaybox`, « Transfert local ») :
l'auto-update d'ANCIEN 1.1.1 prend le `-release.apk` de `releases/latest`, qu'Android installe à côté
d'ANCIEN. Après le build, `release.ps1` lit le package et la `versionName` de chaque APK
(`aapt2 dump badging`, build-tools 33.0.0) et échoue si ce n'est pas `io.github.ouro84.replaybox`
X.Y.Z ; `-LegacyPackage` construit et attend `com.replaybox`, pour un correctif d'urgence d'ANCIEN
seulement. Une telle release sort quand même en `--latest`, la seule que lit l'auto-update d'ANCIEN :
les deux apps la voient. L'auto-update de NOUVEAU écarte un APK dont le package n'est pas le sien,
mais une release ANCIEN doit être suivie aussitôt d'une release NOUVEAU de version supérieure ; le
script l'affiche en rouge. `-NotesFile <fichier>` met le texte du fichier en tête des notes générées depuis les PR
(`gh release create --notes-file <fichier> --generate-notes`) ; sans lui, notes générées seules.

Signature (depuis 1.1.0) : clé de release avec rotation APK Signature Scheme v3 depuis la clé debug
qui signait jusqu'à 1.0.1, pour que les appareils installés se mettent à jour sans désinstaller. Le
kit vit hors du repo, dans `%USERPROFILE%\.replaybox\signing\` : `replaybox-release.jks` (alias
`replaybox`, RSA 4096), `debug-legacy.keystore` (copie de `~/.android/debug.keystore`, alias
`androiddebugkey`, gardée pour toujours) et `replaybox.lineage` (`apksigner rotate`). Le
propriétaire le crée une fois avec `scripts/create-signing-key.ps1`, qui ajoute les propriétés
Gradle `replaybox.signing.{legacyKeystore,legacyPassword,releaseKeystore,releasePassword,lineage}`
à `%USERPROFILE%\.gradle\gradle.properties` (jamais commitées) ; le kit se sauvegarde chiffré hors
de la machine, sa perte rend toute mise à jour impossible.

Avec ces propriétés, `packageDebug` et `packageRelease` re-signent l'APK avec l'`apksigner` des
build-tools 33.0.0 : v2 par la clé debug (API 26-27), v3 par la clé de release avec la lineage
(`--rotation-min-sdk-version 28`, sinon la rotation ne viserait que l'API 33+ et la box API 30
resterait sur l'ancienne clé). Debug et release portent donc la même signature et se mettent à jour
l'une l'autre. Sans ces propriétés (CI, clone neuf), les APK gardent la signature debug de la
machine. `release.ps1` passe `-Preplaybox.signing.required` (build en échec sans kit : une release
publique n'est jamais signée par la clé debug) et vérifie les deux APK (`apksigner verify`, v2 et v3
valides, lineage à deux certificats) avant de taguer.

## Transfert local (1.1.1)

La release 1.1.2 change l'applicationId de `com.replaybox` (ANCIEN) en `io.github.ouro84.replaybox`
(NOUVEAU) : `com.replaybox` est enregistré par quelqu'un d'autre dans la vérification des
développeurs Android. Le namespace (code, `R`, `BuildConfig`) reste `com.replaybox`. Pour Android,
c'est une autre app : stockage vide, aucun accès au Keystore de l'ancienne. Le transfert local, livré
dans ANCIEN 1.1.1, lui passe tout sur l'appareil même, sans Google Drive (décision Q28 : les
identifiants des diffuseurs ne quittent jamais l'appareil). Tous les appareils passent donc par
1.1.1 ou plus avant d'installer NOUVEAU. La Synchro n'y joue aucun rôle.

**Build.** Depuis 1.1.2, le build par défaut est NOUVEAU. `-Preplaybox.applicationId=com.replaybox`
construit encore ANCIEN, côté export compris, pour un correctif d'urgence seulement ; toute autre
valeur est refusée. L'export, l'écran « Replaybox a déménagé » et l'import restent dans le code
jusqu'à 2.0. Ce qui dépend du package suit `${applicationId}` : l'autorité du FileProvider des
mises à jour (`${applicationId}.updates`, `UpdateInstaller.authority(context)`). Base Room, prefs et
fichiers chiffrés ont des noms privés à l'app, inchangés. Chaque `assemble` vérifie le manifeste
fusionné (tâche `check<Variante>HandoffManifest`) : ANCIEN définit HANDOFF en `signature` et déclare
le provider, NOUVEAU ne définit ni l'un ni l'autre et demande HANDOFF, les deux nomment leur
FileProvider `<applicationId>.updates`.

**Côté export (ANCIEN).** Le manifeste `app/src/handoffExport/AndroidManifest.xml`, fusionné
seulement quand l'applicationId est `com.replaybox`, déclare la permission
`com.replaybox.permission.HANDOFF` (`protectionLevel="signature"`) et `HandoffProvider` (autorité
`com.replaybox.handoff`, exporté, `android:permission` = HANDOFF, lecture seule : `openFile` en `r`,
le reste lève). Avant de lire quoi que ce soit, le code vérifie en plus (`HandoffAccess`) : l'app est
`com.replaybox`, les packages de l'uid appelant (`Binder.getCallingUid()` →
`getPackagesForUid`) sont exactement `[io.github.ouro84.replaybox]`, et l'appelant est signé avec
la clé de release (`HandoffSigner`, ci-dessous). Sinon `SecurityException`, sans rien construire. Le payload part par un pipe fiable (`createReliablePipe`) écrit par un thread : jamais
de fichier, jamais de log (seulement « served », « refused uid N » ou la classe d'une exception). Les
deux packages sont signés par le même kit (v3 clé de release + lineage, v2 clé legacy, voir
« Releases ») : la permission signature les relie. NOUVEAU ne définit pas la permission et ne
déclare pas de provider : seul ANCIEN, détenteur des données, fixe le certificat attendu, et un
NOUVEAU signé par une autre clé s'installe mais n'obtient rien. Le payload est écrit puis ses
octets remis à zéro ; un compte illisible (keyset perdu) est sauté, le reste part quand même.

**Signature (`HandoffSigner`).** À partir de l'API 28, le lineage du kit (clé debug puis clé de
release, la clé debug gardant la capacité PERMISSION) laisserait passer un APK signé avec la seule
clé debug (`~/.android/debug.keystore`) : `checkSignatures` et la permission signature tiennent
compte des anciens signataires. Les deux côtés exigent donc le certificat de release par son SHA-256
(`hasSigningCertificate(…, CERT_INPUT_SHA256)`, `b889e7ec…6dd786`) en plus de signatures
identiques. Sur l'API 26-27, sans lineage, l'APK y est signé par la clé debug (signataire v1/v2) :
`checkSignatures == SIGNATURE_MATCH` reste le contrôle. Retirer la capacité PERMISSION à la clé
debug dans le lineage (`apksigner rotate --set-permission false`) serait une autre option, plus
tard ; le lineage n'est pas modifié ici.

**Payload (format 1).** JSON (`HandoffCodec`) :

```json
{ "format": 1,
  "sync": "<SyncCodec.encode(RoomSyncStore.snapshot())>",
  "device": { "currentProfileId": "zoe", "maxHeight": 720, "m6DeviceId": "…" },
  "credentials": [ { "providerId": "tf1", "email": "…", "password": "…" },
                   { "providerId": "m6",  "email": "…", "password": "…" } ] }
```

- `sync` : le document de la Synchro, texte, avec son propre `format` : tous les Profils, leurs
  réglages, Progression, épingles et retraits d'« À suivre », traces de suppression et Profils
  supprimés compris.
- `device` : ce que la Synchro laisse à l'appareil. `currentProfileId` (prefs `profiles`, clé
  `current`), `maxHeight` (prefs `playback`, `max_height` ; null = automatique), `m6DeviceId` (prefs
  `replaybox_m6_device` : M6+ continue de voir le même appareil). Null = absent sur ANCIEN, rien
  d'écrit.
- `credentials` : les comptes TF1+ et M6+ lus par `CredentialStore` (`replaybox_tf1_credentials`,
  `replaybox_m6_credentials`), absents s'ils ne sont pas configurés.
- Laissés de côté exprès : cache catalogue et Index (reconstruits), Santé (`replaybox_health`,
  observations de l'appareil), cache des mises à jour, drapeau `legacy_settings_imported` (NOUVEAU
  n'a pas de clés 1.0), connexion Google de la Synchro (Play services l'accorde par package et
  certificat : NOUVEAU se reconnecte, avec son propre client OAuth Android).
- Un `format` supérieur, ou un `sync` d'un format supérieur, est refusé sans rien lire (`TooNew`).
  Tous les `toString` masquent le contenu.

**Côté import (NOUVEAU).** `<queries><package android:name="com.replaybox"/></queries>` et
`<uses-permission com.replaybox.permission.HANDOFF>`. `HandoffImport` démarre dans
`Application.onCreate`, hors du thread principal :

1. ne fait rien si l'app est `com.replaybox`, si le transfert est déjà fait (`imported_at` dans les
   prefs `replaybox_handoff`), si ANCIEN n'est pas installé, ou s'il n'est pas signé avec la clé de
   release (`HandoffSigner`) ;
2. décide si le transfert est dû : il l'est dès que NOUVEAU a vu ANCIEN installé alors que ses
   propres données étaient vierges (aucun Profil, ou seulement le « Foyer » d'une installation
   neuve, `updatedAt = Profiles.PRISTINE_AT`, sans réglages ni lignes, et aucun identifiant de
   diffuseur). Il pose alors la marque `pending` (commit) ; elle reste, même si l'utilisateur se sert
   ensuite de NOUVEAU. Un appareil qui avait déjà des données à lui à ce moment-là est laissé tel
   quel (`NOT_PRISTINE`), sans rien signaler ;
3. vérifie qui détient l'autorité `com.replaybox.handoff` (`resolveContentProvider`) : personne,
   c'est un ANCIEN d'avant 1.1.1 (`OLD_OUTDATED`, l'accueil demande de le mettre à jour, le transfert
   reste dû) ; un autre package, rien n'est lu (`FAILED`) ;
4. lit le payload (`content://com.replaybox.handoff/payload`, 16 Mo au plus, `checkError()` du pipe
   à la fin, octets remis à zéro une fois décodés) et le décode ;
5. écrit, dans cet ordre, chaque écriture sur disque avant la suivante (`commit`) : la marque
   `started`, le foyer en une transaction Room (`RoomSyncStore.apply`), les réglages de l'appareil,
   les identifiants **seulement là où NOUVEAU n'en a pas** (`StoredCredentials.saveNow`), puis
   `imported_at`.

Le foyer : sur un appareil vierge, copie exacte des lignes d'ANCIEN (`SyncMerge.changesTo`, après
le ramassage des vieilles traces que ferait la Synchro) ; une fusion pourrait laisser gagner la
couleur au hasard du « Foyer » neuf contre celui, non modifié lui aussi, d'ANCIEN. Si l'utilisateur
s'est servi de NOUVEAU entre-temps (premier lancement abandonné, échoué ou face à un ANCIEN trop
vieux, ou reprise après `started`) : `SyncMerge.merge`, la dernière modification gagne, et les
réglages de l'appareil ne remplissent que ceux que NOUVEAU n'a pas.

**Échecs.** Rien ne plante : toute exception donne `FAILED`, journalisée par sa seule classe, et le
transfert recommence au lancement suivant. Avant `started`, rien n'est écrit. La transaction Room
ne laisse jamais un foyer à moitié écrit. Après `started`, le lancement suivant reprend et finit :
la copie ou la fusion est idempotente, les identifiants ne remplissent que les manques. Un payload
trop récent (`TOO_NEW`) ne change rien.

**Démarrage.** Le premier chargement des Profils (`ProfileRepository`, donc aussi le catalogue et
les réglages du Profil) et toute lecture des Providers par l'accueil (`Providers.afterHandoff()` :
le compte M6+ garde en mémoire s'il a des identifiants) attendent la fin du transfert, 15 s au plus.
Les autres écrans ne s'ouvrent qu'une fois les Profils lus (verrou de démarrage de MainActivity),
donc après. Le transfert et les comptes partagent les mêmes `CredentialStore`, et l'ouverture des
fichiers chiffrés passe par un seul verrou (`EncryptedPrefs`) : deux créations simultanées de keyset
pourraient perdre une clé. Au-delà des 15 s, le transfert est abandonné s'il n'a encore rien écrit
(il recommence au lancement suivant), sinon attendu. Une erreur hors de son propre `catch` (une
`Error`, OOM) ouvre la porte quand même. Dans ANCIEN la porte est ouverte d'emblée
(`HandoffGate.opened()`).

**Interface.** Jamais de notification système.
- NOUVEAU : une note non focalisable dans la ligne d'état de l'accueil (DESIGN.md « Status line and
  chips »), relue à chaque démarrage de l'accueil (`ON_START`). Transfert fait et ANCIEN encore
  installé : « Tout est repris de l'ancienne Replaybox. / Ouvre-la pour la désinstaller. ». Transfert
  dû mais ANCIEN sans export : « Mets à jour l'ancienne Replaybox / pour tout reprendre ici. ».
  Pendant un transfert relancé dans le processus : « Transfert depuis l'ancienne Replaybox… ».
- NOUVEAU, ANCIEN d'avant 1.1.1 (`HandoffNotice.UPDATE_OLD`) : à chaque lecture de la note,
  `OldAppUpdate.step` décide. Tant que la note est `UPDATE_OLD`, une seconde instance d'`AppUpdater`
  (source `releases/tags/v1.1.1`, voir « Auto-update » ; version courante = `versionName` d'ANCIEN lu
  dans le PackageManager à chaque vérification ; dossier `cacheDir/updates/old/`, sous le chemin
  `updates/` du FileProvider ; construite hors du thread principal, seulement quand le transfert
  l'attend) vérifie une fois par processus (de nouveau 10 min après un échec, ou si le système a vidé
  le cache) et télécharge `replaybox-1.1.1-release.apk` (taille vérifiée, silencieux en cas d'échec).
  N'est proposé qu'un APK `com.replaybox` en 1.1.1 ou plus (`ApkCheck.oldAppUpdate`) ; sinon supprimé.
  Un ANCIEN déjà en 1.1.1 ou plus, ou de version illisible, n'est jamais touché : aucune requête.
  Une fois l'APK complet, une puce focalisable « Mettre à jour l'ancienne Replaybox » + « Installer »
  apparaît sous la note, réduite à « Pour tout reprendre ici : » ; l'appui passe par
  `UpdateInstaller.installReturning` : l'installeur système met ANCIEN à jour sur place (mêmes
  signataires), lancé par `MainActivity` avec un résultat (`ACTION_INSTALL_PACKAGE` +
  `EXTRA_RETURN_RESULT`, URI `content://` lisible, sans nouvelle tâche) : il revient à NOUVEAU
  (`RESULT_OK` ou `RESULT_CANCELED`) au lieu de finir sur son écran « Ouvrir / Terminé », et ce retour
  relance le transfert (`rerunHandoffIfDue`, le `onStart` qui suit aussi ; un seul import). Pourquoi :
  mesuré sur l'émulateur API 34 le 2026-12-21, NOUVEAU au premier plan importe 1,1 s après
  `install -r` d'ANCIEN, mais NOUVEAU en cache (gelé) ne reçoit jamais `PACKAGE_REPLACED` (diffusion
  différée indéfiniment, `INFINITE_DEFER state:FRZ`, 107 s) ; et « Ouvrir » mènerait à l'écran
  « Replaybox a déménagé » d'ANCIEN et à son bouton de désinstallation. Sans activité pour
  `ACTION_INSTALL_PACKAGE` : le chemin `ACTION_VIEW` habituel (journalisé). L'autorisation « sources
  inconnues » passe d'abord, comme pour la mise à jour de l'app, qui ne change pas.
  Dès que la note n'est plus `UPDATE_OLD` (ANCIEN à jour, désinstallé, ou transfert fait), le
  téléchargement est supprimé, aussi celui laissé par un processus précédent. Chaque updater ne purge
  que ses propres fichiers, jamais les sous-dossiers.
- NOUVEAU, transfert relancé (`HandoffRerun`) : sans lui, après la mise à jour d'ANCIEN, rien ne
  serait importé avant un démarrage à froid de NOUVEAU, dont le processus vit des jours sur la box ;
  ANCIEN 1.1.1 n'affiche plus que « Replaybox a déménagé » et son bouton de désinstallation : tout
  serait perdu. Tant que le transfert n'est pas fait, l'Application enregistre au démarrage un
  receiver (`ACTION_PACKAGE_ADDED` et `ACTION_PACKAGE_REPLACED`, schéma `package`, partie spécifique
  `com.replaybox` littérale, non exporté : diffusions système ; désenregistré après `IMPORTED`) ;
  chaque retour au premier plan
  (`MainActivity.onStart`) demande aussi, au cas où la diffusion serait manquée. Règle
  (`HandoffRerun.due`, testée) : relancer quand le dernier résultat de ce processus est
  `OLD_OUTDATED`, que le transfert est dû (`pending`) et pas fait, et qu'ANCIEN exporte maintenant.
  Un `HandoffImport` neuf tourne alors aussitôt sur le scope de l'app (idempotent ; `pending` saute
  le contrôle de virginité), un à la fois ; un échec reste dû. Pendant ce temps l'accueil dit
  « Transfert depuis l'ancienne Replaybox… ». `IMPORTED` dans un processus qui a déjà lu les données
  vierges : l'état passe de `RUNNING` à `RESTART` sans repasser par `IDLE`, et la tâche redémarre
  (`Intent.makeRestartActivityTask` + `exitProcess(0)`) dès que `MainActivity` est démarrée : elle
  guette cet état (`repeatOnLifecycle(STARTED)`) quel que soit le lanceur de l'import, diffusion
  ou démarrage, même recréée pendant `RUNNING`. Un rechargement sur place
  devrait atteindre chaque mémoire qui a lu les données vierges (Profils, réglages du Profil,
  Providers et leurs comptes, identifiant d'appareil M6+, caches du catalogue) : le redémarrage les
  atteint toutes. Mise à jour par la puce, l'installeur revient à NOUVEAU : le transfert
  repart dans le processus, ou au démarrage d'un processus neuf s'il était mort. Reste un risque, du
  côté d'ANCIEN figé : ANCIEN mis à jour à la main (ou l'installeur quitté par Accueil), puis ouvert et
  désinstallé sans repasser par NOUVEAU : rien n'est importé.
- NOUVEAU, après un transfert fait (`imported_at`) : la connexion Google ne passe pas (accordée par
  package), donc tant que la Synchro est déconnectée, l'accueil affiche « Reconnecte la Synchro. /
  Voir Paramètres > Synchronisation. » (`SyncReconnect`, suivi de `SyncOrchestrator.state` après la
  porte du transfert). Elle s'affiche aux trois premières ouvertures de l'accueil (app au premier
  plan sur l'accueil : démarrage à froid, ou `MainActivity.onStart` plus de 30 s après son dernier
  `onStop` dans le processus, l'accueil en haut de la pile ; pas un retour de l'installeur, de l'écran
  « sources inconnues » ni une recréation, ni un retour d'un Programme, du lecteur ou de Paramètres ;
  `SyncReconnect.isOpening`), comptées quand elle s'affiche vraiment
  (`sync_reconnect_shown_count`), et jamais plus de 7 jours après sa première apparition
  (`sync_reconnect_first_shown_at`, heure murale), au premier des deux termes (décision du
  2026-12-20). Heure murale pas encore réglée (avant le 2026-01-01, la box avant son heure réseau) :
  aucun âge compté ; une première apparition datée alors, ou dans le futur, est redatée dès que
  l'heure est juste. Une fois
  connectée, la marque `sync_reconnected` est posée et la note ne revient plus sur cet appareil, même
  après une déconnexion. Jamais pour un foyer venu d'un ANCIEN d'avant 1.1.1 : le premier résultat
  `OLD_OUTDATED` pose `old_outdated_seen` (ce foyer n'a jamais eu la Synchro, apparue en 1.1.1). Toutes
  ces marques sont dans les prefs `replaybox_handoff`. Pas pendant la lecture du compte, pas quand
  Google demande de se reconnecter (la note Synchro le dit déjà), jamais sur une installation sans
  transfert ni dans ANCIEN.
- ANCIEN 1.1.1 : dès que NOUVEAU est installé et signé avec la clé de release, l'app n'affiche plus
  que « Replaybox a déménagé » (DESIGN.md « Moved screen ») : « Ouvrir la nouvelle Replaybox » lance
  NOUVEAU, « Désinstaller celle-ci » ouvre la confirmation système (`ACTION_DELETE`, permission
  `REQUEST_DELETE_PACKAGES`), Retour quitte. ANCIEN ne sert donc plus après le transfert : rien
  ne s'y perd à la désinstallation. `<queries>` sur NOUVEAU dans le manifeste d'export.

## CI

- **PR** : `./gradlew assembleDebug testDebugUnitTest` — **en local** pour l'instant (décision du
  06/11 : pas de workflow de PR sur GitHub ; les releases aussi se construisent en local, §Releases).
- **Nightly health-check** : un épisode TF1, France TV, M6+ et Arte poussés
  **jusqu'à l'URL du manifest**, et les catalogues de RMC+ et de TV5MONDE+ ; échec → alerte. C'est le seul test d'intégration réel ; tout le reste est sur fixtures.

Health-check (`.github/workflows/healthcheck.yml`, seul workflow Actions) :
- Cron `0 2 * * *` (03:00 Paris l'hiver) + `workflow_dispatch` avec `simulate_failure`
  (`none`/`tf1`/`francetv`/`m6`/`rmc`/`arte`/`tv5monde`/`live-lci`) pour exercer l'alerte. Runner `ubuntu-latest`, JDK 17.
- Code : `app/src/healthCheck/` (sondes `ProviderProbe` listées dans `Probes.all` — ajouter un
  Provider = une entrée, plus `KNOWN_PROVIDERS` du script de statut), compilé et lancé **uniquement** avec `./gradlew testDebugUnitTest -PhealthCheck` ;
  sans ce flag la suite unitaire les exclut explicitement (zéro réseau en test). Chaque sonde
  appelle les vrais `Provider` étape par étape — étapes nommées comme les méthodes `Provider` —
  et écrit `app/build/healthcheck/<provider>.json` {provider, label, ok, checked, step, error,
  detail, checkedAt}.
- **TF1+** : anonyme sur « Le 20h » — `programSlug` **`jt-20h`** (mesuré le 06/11 via
  searchPrograms `e78b188` ; `le-20h` et `journal-20h` n'existent pas). Étapes `shows` → `seasons`
  → `episodes` (dernier replay, choisi dynamiquement) → `stream` → `manifest` (GET 200 + `<MPD`).
- **France TV** : `shows` (france-2) puis, pour les 10 premiers Programmes, `seasons` →
  `episodes` → `stream` → `signature` jusqu'au premier Épisode qui résout — jamais de `si_id` codé
  en dur (les Épisodes expirent). S'arrête à l'URL signée : **mesuré depuis un runner GitHub (US)
  le 06/11, le CDN `cloudreplay.ftven.fr` répond 403 hors de France** alors que yatta, k7 et
  hdfauth répondent 200. L'étape `signature` vérifie que le 1er segment du chemin décode en
  `exp=…~acl=…~hmac=…` avec `exp` futur (sinon `FtvProvider` serait retombé sur l'URL k7 non
  signée sans le dire).
- **M6+** (`m6`, « M6+ (anonyme) ») : sans compte, donc sans `stream` (tout Flux M6 est Widevine,
  cf. §Provider M6+). `shows` (crawl de l'Index, Chaîne `m6`) puis, pour les 5 premiers Programmes
  listés, `seasons` → `episodes` → `manifest` jusqu'au premier qui résout — aucun id codé en dur.
  `manifest` = `M6Provider.manifestUrl()` et **s'arrête à l'URL signée** comme France TV : https,
  `.mpd`, `token=` présent, `expiration` future. Raison : l'URL est géo-restreinte à la France et
  ses territoires (paramètre `countries`), la GET serait refusée depuis un runner US. Mesuré depuis
  la France le 07/11 (lancement local de la sonde) : chaîne entière OK, et la GET du MPD répond 302
  puis 200 (`*.cdn.bedrock.tech`, `<MPD`, 1 Period).
- **RMC+** (`rmc`, « RMC+ — catalogue (anonyme) ») : 4 requêtes au plus, sans compte, donc sans Flux. Le runner
  américain est accepté (mesuré le 2027-01-01).
  `shows` (la page d'accueil seule) puis, pour les 3 premiers Programmes, `seasons` → `episodes` jusqu'au
  premier Épisode. Une panne des Flux seuls ne se voit pas ici.
- **Arte** (`arte`, « Arte (anonyme) ») : 11 requêtes au plus. `shows` (une seule page, SCI) puis, pour
  les 3 premiers programmes seuls, `seasons` → `episodes` → `stream` jusqu'à l'URL du manifest. Un
  programme disparu laisse la place au suivant. Si tous sont refusés et l'un d'eux géobloqué (le runner
  est aux US), la nuit compte comme non vérifiée : ni OK ni KO, Arte absente du statut public.
- **TV5MONDE+** (`tv5monde`, « TV5MONDE+ (catalogue) ») : 18 requêtes au plus. `shows` (une page) puis, pour le
  premier des 8 premiers Programmes qui a une Saison, `seasons` → `episodes`. Ni session ni Flux : une nuit OK ne dit rien de
  la lecture. Un 403 : nuit non vérifiée. Le catalogue répond à un runner US (run 53148867849 du 2027-01-01 : OK,
  « Après quoi on court ? », 8 Épisodes).
- **Direct** : `NightlyLiveCheck`, un résultat par Chaîne (`LiveProbes.all`, 58 Chaînes), à part des
  Providers. Étapes nommées comme les méthodes de `LiveSource` :
  - France TV (9 Chaînes) : `liveChannels` → `liveStream` → `signature`, arrêt à l'URL signée comme en
    replay, où k7 et hdfauth répondent à un runner US et le CDN non. Les 34 antennes locales, absentes
    de la liste : `liveStream` → `signature`.
  - LCI : `liveChannels` → `liveStream` → `manifest` (GET 200 + `<MPD`). Un refus géographique n'est ni OK
    ni KO : `GEOBLOCKED` dans mediainfo, ou 403/451 du CDN sur le manifest, donnent « non vérifié »
    (`checked: false`). Un `delivery.code` 403 `PERMISSION_DENIED` est un KO. Angle mort accepté : une
    signature LCI refusée par le CDN (403) passe pour un refus géographique. Si les premiers runs réels
    lisent le manifest de LCI depuis les États-Unis, un 403 devient un KO.
  - Chaînes à compte : seulement encore listées par l'API anonyme. TF1, TMC, TFX, TF1 Séries Films,
    NOVO19 et L'Équipe avec le droit `BASIC` ; M6, W9, 6ter et Gulli avec un asset `delta_dashcenc_h264`
    qui a une URL. Aucun compte dans la CI. Les listes sont celles de l'app (`Tf1Live`, `M6Live`) : si
    aucune Chaîne M6 n'a d'asset lisible, les quatre sont KO à `liveChannels`. RMC Story, RMC Découverte et
    RMC Life : encore dans la grille.
  - BFM TV : jusqu'à son manifest HLS public.

  **Non vérifié : le Direct depuis un runner US**, pour France TV (k7 et hdfauth ne sont mesurés de là-bas
  qu'en replay), pour LCI (sans `geolock`, mais la GET du manifest n'a pas été mesurée) et pour les listes
  de TF1+ et M6+. Les premiers runs réels sont à relire avant la release.

  Une requête par seconde au plus, une seule liste par source, et un second essai 5 s après un échec :
  une erreur réseau passagère ne doit pas masquer une Chaîne une journée. Fichier
  `live-<channel>.json` : `channel` et `group` au lieu de `provider`. Pour toutes les sondes, Providers
  compris, l'erreur publiée tient sur une ligne ; les URL y sont réduites à leur hôte, les paramètres et
  les jetons retirés (`publicError`). Simuler un KO : `live-lci` dans `simulate_failure`, ou en local
  `HEALTHCHECK_SIMULATE_FAILURE=live-<channel>`. Mesuré depuis la France le 2026-12-22 (lancement
  local de la sonde) : les 18 Chaînes sont OK. Les règles de la sonde sont testées sans réseau par
  `LiveProbesTest`, compilé lui aussi avec `-PhealthCheck` seulement.
- Alerte : au moindre KO, d'un Provider ou d'une Chaîne en Direct (« Direct — France 3 »), l'issue
  ouverte au titre « health-check KO » (label `alerte`) est
  **commentée** (date, provider, étape, erreur, lien du run) ; s'il n'y en a pas, elle est créée
  avec les labels `ci` + `alerte` (créés au besoin). Au premier run sans KO, l'issue reçoit un
  commentaire et se ferme : « rétabli », ou « aucun KO, mais non vérifié : … » si une sonde n'a rien pu
  vérifier. Ces sondes sont aussi un avertissement du run, chaque nuit. Un Provider connu
  (`KNOWN_PROVIDERS`) sans résultat est un KO à l'étape `build` ; un run Gradle en échec sans aucun KO de
  sonde aussi (« Gradle », seul quand il n'y a aucun résultat), donc un run cassé ne ferme jamais
  l'issue. Les textes venus d'un diffuseur
  sont neutralisés (`markdown` : mention, lien, balise, tableau).
- Run : étape Gradle limitée à 20 min, relancée une fois après 60 s si aucune sonde n'a écrit de
  résultat. Les caches Gradle sont sauvés même après un KO, dès que les sondes ont tourné, et repris d'un
  run plus ancien si un fichier de build a changé : le 2026-12-22, un 429 de Maven Central a cassé le
  build avant les sondes.
- **Statut public** (décision du 07/11, M3 Q20) : à chaque run (cron et `workflow_dispatch`), même
  KO ou build cassé (`if: always()`), le workflow publie `healthcheck.json` sur la branche orpheline
  **`status`**, force-pushée en un seul commit (auteur `github-actions[bot]`) :
  `https://raw.githubusercontent.com/ouro84/replaybox/status/healthcheck.json`. Produit par
  `.github/scripts/healthcheck-status.js` (Node, testé par
  `node --test .github/scripts/healthcheck-status.test.js`) à partir des fichiers des sondes.
  Format :
  ```json
  {
    "generatedAt": "2026-11-07T02:14:03Z",
    "runUrl": "https://github.com/ouro84/replaybox/actions/runs/<id>",
    "providers": [
      { "provider": "tf1", "label": "TF1+ — Le 20h (anonyme)", "ok": true,
        "step": null, "error": null, "checkedAt": "2026-11-07T02:13:00Z" },
      { "provider": "francetv", "label": "France TV — france-2 (anonyme)", "ok": false,
        "step": "signature", "error": "…", "checkedAt": "2026-11-07T02:13:30Z" }
    ]
  }
  ```
  Dates ISO-8601 UTC à la seconde. `provider` = nom de la sonde (`tf1`, `francetv`, `m6`, `rmc`, `arte`, `tv5monde`).
  `step`/`error` valent `null` quand `ok`. `detail` n'est pas publié. Un Provider sans résultat (build
  cassé, sonde absente) ou non vérifié (`checked: false`) n'est **pas** publié : on ne sait rien de lui, et
  l'app, 1.1.2 comprise, affiche « État inconnu ». Jusqu'au 2026-12-22 il était publié KO à l'étape
  `build`, et l'app disait « En panne » à tort. Une sonde inconnue du script (`KNOWN_PROVIDERS`, à garder
  aligné sur `Probes.all`) est publiée quand même. L'app affiche « inconnue » si `generatedAt` a plus
  de 48 h.
  Depuis la 1.2.0, un tableau `live` s'ajoute à côté de `providers` :
  ```json
  "live": [
    { "channel": "france-3", "group": "francetv", "label": "Direct — France 3", "ok": false,
      "step": "liveStream", "error": "FtvHttpException: HTTP 500 for https://k7.ftven.fr/…",
      "checkedAt": "2026-12-23T02:13:30Z" }
  ]
  ```
  `channel` = `LiveChannelId`, `group` = la source. Un KO du Direct ne met jamais un Provider KO. Une
  Chaîne sans résultat ou non vérifiée est absente, comme un Provider. La 1.1.2 lit le même fichier et ignore `live` : `CiLiveHealthTest` le vérifie sur
  une copie figée de son parser (`CiHealthParserV112`). `.github/scripts/healthcheck-live.test.js` teste
  le tableau et exécute le script d'alerte lu dans le workflow.
- GitHub désactive les workflows `schedule` après 60 jours sans activité sur le repo : le commit
  nocturne de `status` entretient cette activité ; sinon, le réactiver depuis l'onglet Actions.

## Paramètres et Santé

Paramètres liste les Provider (`ProviderGroups.all`), une page chacun avec sa Santé puis son compte
quand il en faut un. Un groupe = un diffuseur : `id` = nom de la sonde du health-check (`tf1`,
`francetv`, `m6`, `rmc`, `arte`, `tv5monde`), ses Chaînes, son `ProviderAccount` optionnel (TF1+ : `Tf1Auth`, M6+ : `M6Auth`,
RMC+ : `RmcAuth`). Les sondes `rmc` et `tv5monde` ne lisent que le catalogue.
  Les échecs de compte (`AccountException`, `AccountFailure`) s'affichent en français dans le
  formulaire ; le message anglais de l'exception reste aux logs et à la Santé.
- **Comptes** : `CredentialStore(context, providerId)`, EncryptedSharedPreferences avec clé
  maîtresse Keystore, fichier `replaybox_<providerId>_credentials` (clés `email`, `password`). TF1+
  garde ainsi `replaybox_tf1_credentials` : les connexions existantes survivent. Jamais en log.
- **Santé CI** : `CiHealthSource` lit `healthcheck.json` de la branche `status` (§CI, Health-check)
  sur `Dispatchers.IO`, timeout d'appel 5 s, une requête à la fois. Cache mémoire du process, rafraîchi à
  chaque retour dans l'app (pour le Direct) et à l'ouverture de Paramètres s'il a plus de 10 min. Le
  dernier corps est aussi sur l'appareil (SharedPreferences `replaybox_ci_health`) ; un échec garde le
  corps précédent. `CiHealthParser` : fichier
  illisible, sans `generatedAt` ou `providers`, ou `generatedAt` de plus de **48 h** → état
  `UNKNOWN` pour tous (jamais un OK périmé) ; entrée sans `provider` ou sans `ok` ignorée.
- **Santé sur la box** : `HealthTrackingProvider` enveloppe chaque Provider réseau sous
  `CachedProvider` (seuls les vrais appels réseau comptent) et enregistre dans `LocalHealthStore`
  (SharedPreferences `replaybox_health`, rien ne quitte la box) l'issue de `shows` (catalogue) et
  de `stream` (lecture) — date, erreur courte « Classe: message » coupée à 120 caractères ;
  `seasons`/`episodes`/`search` ne sont pas suivis, une annulation ou un Épisode indisponible
  (`ContentUnavailableException`) n'est pas enregistré. Le
  catalogue est gardé **par Chaîne** et lu au niveau du groupe : KO tant qu'une de ses Chaînes a
  échoué à sa dernière passe (chaque passe réécrit toutes les Chaînes, donc « KO si une Chaîne a
  échoué à la dernière passe ») ; la lecture est gardée par groupe. Un succès remplace l'échec
  précédent. Le Direct est suivi à part, par Chaîne (§Direct).
- **Badge** : état local = KO si la dernière issue catalogue ou lecture est un échec, OK si une
  issue existe, sinon inconnu. Combinaison CI × box : la pire des deux (décision d'Arnaud du
  2026-11-07), KO > inconnu > OK ; « Fonctionne » seulement si les deux côtés sont OK. Affiché seulement dans
  Paramètres (liste + page) : pas d'alerte Accueil, jamais de notification système.

## Tests

La seam unique = `Provider` : les parsers sont testés sur **fixtures JSON enregistrées** des API
réelles (une fixture par forme de réponse rencontrée ; nouvelle casse → nouvelle fixture). Aucun
appel réseau dans les tests unitaires. Comportement player : tests sur les états du ViewModel, pas
sur ExoPlayer lui-même.

## Conventions

Code, commentaires, tests et commits en anglais ; toutes les chaînes UI en français dans
`values/strings.xml` (défaut). Commits conventionnels (`feat:`, `fix:`, `docs:`…). Trunk-based :
branches courtes, PR sur `main`, 1 PR = un lot cohérent. Tout ce qui contredit un ADR s'arrête et
se signale — les ADR ne se contournent pas en silence.
