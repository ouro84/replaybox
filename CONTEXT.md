# Replaybox

Glossaire du projet : une app Android TV qui agrège le replay français (TF1+, France TV, M6+, puis
Arte) et le direct des Chaînes, et lit le replay sans publicités. Le code est en anglais, l'interface utilisateur en français.

## Contenu

**Chaîne** (code: `Channel`):
La source de contenu — TF1, France 2, M6. Un Provider peut porter plusieurs Chaînes (TF1+ porte
TF1, TMC, TFX…).
_Éviter_: source, plateforme, fournisseur

**Programme** (code: `Show`):
Une émission ou une série (« Koh-Lanta », « César Wagner »). Le regroupement éditorial de la chaîne.
_Évider_: série (trop étroit — un magazine est un programme), émission, titre

**Saison** (code: `Season`):
Regroupement d'épisodes d'un programme selon la numérotation de la chaîne. Absent quand la chaîne ne
numérote pas (magazines, docs).
_Éviter_: vol., partie

**Épisode** (code: `Episode`):
Une vidéo replay pleine d'un programme, datée de diffusion. Les extraits et bonus des chaînes
(TF1 `EXTRACT`/`BONUS`) sont hors périmètre V1.
_Éviter_: vidéo, contenu, clip

**Direct** (code: `Live`):
Ce qui passe à l'antenne d'une Chaîne en ce moment, lu tel que diffusé, pubs comprises. Le programme
en cours n'est pas un Épisode : il n'a pas de Progression. Quand son rapprochement avec le replay est
sûr, il mène au Programme, à mettre en Favoris, et à l'Épisode, à marquer « vu » (issue #110). Sinon,
seule la dernière Chaîne regardée en Direct est retenue, par Profil et sur l'appareil.
_Éviter_: live (en UI), antenne, TV en direct

**Flux** (code: `Stream`):
L'URL du manifest (DASH/HLS) jouable d'un Épisode ou d'une Chaîne en Direct à un instant t — signée,
à durée de vie limitée.
_Éviter_: lien, URL vidéo

## Usage

**Progression** (code: `Progress`):
Position de lecture d'un épisode pour un Profil, stockée localement sur l'appareil. Ne le quitte
que si la Synchro est activée (ADR 0003).
_Éviter_: historique, watchlist

**Profil** (code: `Profile`):
Une personne ou un usage du foyer (« Foyer », pour regarder à deux). Porte sa Progression, ses
épingles, ses retraits de « À suivre », ses réglages de sous-titres et de piste audio, sa région et
son territoire. Les
identifiants des diffuseurs et la qualité max restent communs à l'appareil.
_Éviter_: utilisateur, compte (le compte est celui du diffuseur ou de Google)

**Synchro** (code: `Sync`):
Copie facultative des Profils et de leurs données dans le dossier `appDataFolder` du Google Drive de
l'utilisateur, pour les retrouver sur ses autres appareils. La dernière modification gagne.
_Éviter_: backup, cloud, compte Replaybox

**Téléchargement** (code: `Download`):
Un Épisode stocké sur un téléphone ou une tablette pour être lu sans réseau, pendant la durée de sa
licence si son Provider en demande une. Le fichier appartient à l'appareil, jamais synchronisé ; chaque
Profil a la liste de ceux qu'il a demandés.
_Éviter_: hors-ligne (désigne aussi le cache catalogue), cache

**Genre** (code: `Genre`):
Catégorie canonique replaybox (Séries, Films, Policier & Thriller, Comédie, Drame, Documentaire,
Jeunesse, Divertissement, Sport & Info, Concerts & Spectacles), mappée sur les taxonomies propres de
chaque chaîne.
_Éviter_: catégorie (terme des chaînes), tag (champ TF1 non fiable)

## Architecture

**Provider** (code: `Provider`):
Module qui encapsule l'API d'un diffuseur : listing catalogue, recherche, résolution de flux. Une
interface, une implémentation par diffuseur. Le Direct passe par une interface séparée
(`LiveSource`), une par diffuseur, qui donne ses Chaînes en Direct et leur programme en cours. Une
Chaîne peut venir du Direct d'un autre diffuseur (Arte, LCP-Public Sénat, TV5MONDE et France 24 par
France TV).
_Éviter_: résolver, backend, connector

**Index** (code: `CatalogueIndex`):
Copie locale complète des Programmes d'un Provider, rafraîchie toutes les 12 h, qui alimente le
catalogue, les Genres et la recherche.
_Éviter_: base, crawl

**Santé** (code: `Health`):
État d'un Provider, ou d'une Chaîne en Direct : vérification CI de la nuit combinée à ce qui a été
observé sur l'appareil. Sans l'un ni l'autre, l'état est inconnu, jamais en panne. Une Chaîne vue en
panne la nuit est retirée du Direct, sauf exceptions (SPEC « Santé du Direct »).
_Éviter_: statut, monitoring
