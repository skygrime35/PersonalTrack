> **Historical document — superseded where it conflicts with the code.** This is the original
> brief and plan; it has not been maintained since. Known drift: the offline-map mechanism is
> `OfflineManager` + OpenFreeMap, not PMTiles (ADR 0001); the `site/` directory it mentions was
> deleted (download pages are built from `deploy/prod/` and `deploy/preprod/`, see
> `AGENTS/DEPLOYMENT.md`); the branch flow is now `develop`/`main` (ADR 0004). Current truth:
> `AGENTS.md` and `AGENTS/ARCHITECTURE.md`.

# PersonalTrack — spec & plan (/new-project, Checkpoint 1)

## Context

Application Android **personnelle et 100 % locale** de suivi de déplacements : une pastille dans le volet de raccourcis démarre/arrête l'enregistrement GPS en continu ; l'historique complet (traces horodatées) s'affiche ensuite sur carte (globale, par trajet, heatmap) avec des statistiques ; les fonds de carte se téléchargent **dans l'app** pour un usage entièrement hors-ligne. Remplace les apps de sport (pensées « séance ») par un suivi du quotidien, sans compte ni cloud.

## Brief (issu de l'interview)

- **Objectif** : enregistrer tous ses déplacements en un geste et les revoir/analyser sur carte, tout en local.
- **Critère de succès** : les trois à la fois — enregistrement fiable sans trou, heatmap/stats qui s'enrichissent, activation en un tap sans vider la batterie.
- **Utilisateur** : une seule personne (l'auteur), données uniquement sur le téléphone. Téléphone **Android**.
- **Usage** : sessions courtes ciblées ET journées entières selon les jours ; consultation mixte (trajet, vue globale, stats).
- **Hors-ligne par principe** : zones sans réseau, étranger sans data, et zéro dépendance internet même à la maison.
- **Hors-scope explicite** : comptes/cloud/sync, social/partage, navigation guidée. (Pas de détection du mode de transport non plus — non retenue.)
- **UI** : anglais ; thème clair/sombre suivant le système.

### Must-haves (avec critères d'acceptation confirmés)

1. **Pastille Quick Settings** — tap = démarrage de l'enregistrement, pastille active ; notification permanente sobre (durée + distance) ; re-tap = arrêt, trajet sauvegardé. *Accepté quand : le toggle fonctionne volet fermé, sans ouvrir l'app.*
2. **Enregistrement arrière-plan fiable** — service de premier plan ; intervalle réglable (défaut **7 s**) ; **pause auto à l'arrêt** (plus de stockage de points immobiles, reprise au mouvement) ; survit à l'écran éteint. *Accepté quand : une session de plusieurs heures produit une trace continue horodatée sans points parasites à l'arrêt.*
3. **Un trajet = une activation** ; outil de **scission a posteriori** (couper un trajet en deux). *Accepté quand : ON→OFF crée un trajet unique, scindable ensuite au point choisi.*
4. **Cartes hors-ligne** — deux modes : **packs** pays/région à cocher ET **zone cadrée** sur la carte avec estimation de taille avant téléchargement ; la carte, la position et les traces restent affichables sans aucun réseau. *Accepté quand : en mode avion, la zone téléchargée s'affiche avec la trace dessus.*
5. **Position live** — pendant l'enregistrement, écran carte avec position et trace qui se dessine en temps réel.
6. **Points marqués** — pendant une sortie : point à la position courante, nom + note + **photo** ; visibles sur la carte ensuite.
7. **Historique** — liste des trajets (date, durée, distance) ; détail d'un trajet sur carte ; renommer / supprimer / **rogner** un bout de trace (départ devant chez soi, erreur GPS).
8. **Vue globale + heatmap** — toutes les traces superposées (style Strava) **et** halo de chaleur par densité, **commutables** ; filtre par période.
9. **Stats** — cumuls par période (km, durée, sorties + graphes), records, rythmes (profils horaire/hebdo), exploration (zones visitées, km uniques, part de nouveauté).
10. **GPX** — export d'un trajet ou de tout ; import de traces existantes (intégrées à l'historique et à la heatmap).
11. **Sauvegarde complète** — export/restauration de toute la base (+ photos) en un fichier, pour changer de téléphone.

## Classification & stack

**Type : hors-matrice (mobile Android) → application native Kotlin.** Justification : la pastille (TileService), le service de localisation de premier plan et la gestion de régions de cartes hors-ligne sont des API Android natives — un wrapper (Expo/Flutter) ajouterait de la fragilité exactement sur les trois points critiques du brief. La machine a déjà tout le nécessaire : JDK 17, SDK Android (platforms 35/36, build-tools), **émulateur + image système + KVM** — build ET preuve possibles en headless.

| Composant | Choix |
|---|---|
| Langage / UI | Kotlin 2.x + Jetpack Compose (Material 3, thème système clair/sombre) |
| minSdk / target | minSdk 29, targetSdk 35 |
| Localisation | FusedLocationProviderClient + foreground service `location` |
| Pastille | `TileService` (Quick Settings) |
| Base de données | Room (SQLite) : trips, points, waypoints, regions |
| Carte | **MapLibre Native Android** ; halo heatmap via heatmap layer, superposition via line layers |
| Tuiles hors-ligne | **PMTiles** (fichiers région uniques) via extraits Protomaps (bbox custom = même mécanisme que les packs) — *vérification de la version/support en vague 0, repli : MapLibre OfflineManager + OpenFreeMap* |
| Graphiques stats | Vico (charts Compose) — skill **dataviz** pour le design |
| GPX | lecture/écriture XML maison (format simple, zéro grosse dépendance) |
| Photos | intent caméra système, copie dans le stockage de l'app |
| Lint / tests | Android Lint + ktlint ; JUnit + Robolectric (moteur d'enregistrement, GPX, stats, scission/rognage) |
| CI | GitHub Actions : build + lint + tests unitaires |

## Arborescence prévue

```
PersonalTrack/
├── app/src/main/kotlin/…/personaltrack/
│   ├── recording/    # service, tile, auto-pause, notification
│   ├── data/         # Room, entités, DAO, backup, GPX
│   ├── map/          # MapLibre, styles, offline (packs + bbox), heatmap
│   ├── stats/        # calculs purs (périodes, records, rythmes, exploration)
│   └── ui/           # écrans Compose : record, history, map, stats, offline, settings
├── app/src/test/     # unitaires + Robolectric
├── gradle/libs.versions.toml
└── site/             # page de téléchargement APK (QR + lien), servie par nginx
```

## Table d'orchestration

| # | Lot de travail | Fichiers / zone | Agent (modèle · effort) | Dépend de | Vague |
|---|---|---|---|---|---|
| 0 | Scaffold Gradle/Compose, schéma Room, contrats partagés, design tokens, **recherche pmtiles/MapLibre** | racine, `data/` schéma | boucle principale | — | 0 |
| 1 | Moteur d'enregistrement : service, fused location, intervalle, pause auto, notification, **pastille** | `recording/` | **sonnet-deep** | 0 | 1 |
| 2 | Infra carte : MapLibre, styles clair/sombre, source pmtiles locale, gestionnaire de téléchargements (packs + bbox) | `map/` | **sonnet-deep** | 0 | 1 |
| 3 | Données : GPX import/export, sauvegarde/restauration zip, opérations trajet (renommer, supprimer, scinder, rogner) | `data/` | sonnet-standard | 0 | 1 |
| 4 | Moteur de stats (pur Kotlin + tests) : périodes, records, rythmes, exploration | `stats/` | sonnet-standard | 0 | 1 |
| 5 | UI enregistrement : carte live, création de points (nom/note/photo) | `ui/record/` | sonnet-standard | 1, 2 | 2 |
| 6 | UI historique : liste, détail trajet, outils éditer/scinder/rogner | `ui/history/` | sonnet-standard | 2, 3 | 2 |
| 7 | UI carte globale + bascule heatmap/traces + filtre période | `ui/map/` | sonnet-standard | 2 | 2 |
| 8 | UI stats + graphiques (dataviz) | `ui/stats/` | sonnet-standard | 4 | 2 |
| 9 | UI cartes hors-ligne (packs, cadrage bbox, estimation, stockage) + réglages + navigation/shell | `ui/offline/`, `ui/settings/` | sonnet-standard | 2 | 2 |
| 10 | Intégration, polish **impeccable**, preuve émulateur E2E (GPS simulé, pastille via adb, captures) | transverse | boucle principale + sonnet-deep | 5–9 | 3 |

## Livraison & hébergement

- **Artefact** : APK release signé (keystore auto-signé, hors git, conservé dans le projet et livré dans le rapport).
- **Page de téléchargement** : `<host>` (page retired, see ADR 0008) — page statique (QR code + lien APK + notes d'installation), conteneur nginx sur `127.0.0.1:6401` (port libre, plage 6400-6499), vhost nginx + certbot, **basic auth** (gate vie-privée : artefact personnel), enregistrée dans le registre de déploiement. Les *données* de l'app, elles, ne quittent jamais le téléphone.
- **Preuve** : émulateur headless (KVM dispo) — installation APK, `adb emu geo fix` pour simuler un parcours, toggle de la pastille via adb, captures d'écran des écrans clés (live, historique, heatmap, stats, hors-ligne en mode avion).

## Definition of Done (instanciée)

Universelle : chaque must-have implémenté + testé selon ses critères d'acceptation ; lint zéro erreur ; tests verts ; build depuis checkout propre ; APK réellement exécuté (émulateur) + preuves capturées ; README avec quickstart exécuté (build + installation sur téléphone) ; LICENSE MIT ; .gitignore sain (keystore et local.properties exclus) ; commits atomiques conventionnels ; erreurs aux frontières gérées (GPS refusé, stockage plein, GPX invalide, téléchargement interrompu).
Spécifique mobile : l'app s'installe et démarre sur l'émulateur sans crash sur chaque écran clé ; la pastille apparaît et fonctionne ; une session simulée produit un trajet correct ; le mode avion n'empêche pas l'affichage d'une zone téléchargée.
Hébergement : page de téléchargement accessible en HTTPS de l'extérieur, 401 sans identifiants ; check host-safety mécanique à zéro ; port loopback ; registre + commande de teardown dans le README.

## Hypothèses explicites (corrigibles maintenant)

- Seuil de pause auto : immobile ~2 min ⇒ pause ; reprise automatique au mouvement (seuils affinés à l'implémentation).
- Perte de signal GPS (tunnel, bâtiment) : trou assumé dans la trace, segments non reliés artificiellement.
- Intervalle réglable : choix parmi 1 s / 3 s / 7 s (défaut) / 15 s / 30 s / 60 s.
- Rétention illimitée : des années de données ; volumétrie SQLite très gérable (≈ 40 Mo/an à 7 s en usage quotidien intensif).
- L'app n'est pas publiée sur le Play Store : installation par APK (« sources inconnues »), mises à jour en re-téléchargeant depuis la page.
- « Exploration » calculée sur une grille (~500 m) + communes via reverse-geocoding hors-ligne simplifié (grille en v1).

## Angles morts (assumés, dits avant le GO)

- **Pas de téléphone réel ici** : batterie réelle, précision GPS réelle, et surtout les **restrictions constructeur** (Xiaomi/Samsung qui tuent les services en fond) ne sont vérifiables que par toi sur ton téléphone — le README documentera les réglages à faire (désactiver l'optimisation batterie pour l'app).
- Support PMTiles dans MapLibre Android à confirmer en vague 0 (repli prévu et fonctionnellement équivalent).
- Disque du serveur à 87 % : build Gradle + AVD ≈ 6-8 Go — surveillé pendant le run, nettoyage des caches en fin.

## Vérification finale

1. `./gradlew lint test` zéro erreur / vert ; `./gradlew assembleRelease` OK depuis checkout propre.
2. Émulateur : parcours GPS simulé → trajet en base → visible sur historique/heatmap/stats ; captures jointes.
3. `curl` HTTPS externe sur la page : 401 sans auth, 200 avec ; APK téléchargeable ; `check-host-safety.sh diff` = 0.
4. Checkpoint 2 : URL + identifiants livrés — tu installes l'APK sur ton téléphone et tu valides en conditions réelles avant le push GitHub (repo privé `skygrime35/PersonalTrack`).

---

## Amendement vague 0 (2026-08-11)

**Cartes hors-ligne : le repli approuvé devient la voie principale.** La recherche (vague 0) confirme que MapLibre Android ≥ 11.8 lit les PMTiles locaux, mais Protomaps n'offre aucune API de découpe bbox : l'extraction se fait côté client via un algorithme non trivial (directories Hilbert + zstd) ou via un backend dédié — contraire au principe « zéro service à maintenir ». Décision : **MapLibre `OfflineManager` + OpenFreeMap** (usage public illimité, sans clé) pour les packs ET les zones cadrées (même mécanisme SDK, glyphs/sprites inclus automatiquement dans les packs). Artifact : `org.maplibre.gl:android-sdk` v13.x (variante OpenGL si le rendu Vulkan pose problème en émulateur). Attribution OSM obligatoire affichée sur la carte.
