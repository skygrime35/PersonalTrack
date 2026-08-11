# Journal /new-project — PersonalTrack
- 2026-08-11 Phase 0 : préflight OK (gh, SDK Android, KVM, émulateur) ; snapshot host-safety pris.
- 2026-08-11 Phase 1 : interview complète (5 salves) — brief dans SPECS.md.
- 2026-08-11 Phase 2 : Checkpoint 1 GO (plan approuvé) ; nom = PersonalTrack.
- 2026-08-11 Vague 0 : décision cartes = OfflineManager + OpenFreeMap (amendement dans SPECS.md).
- 2026-08-11 Vague 0 : build vert (assembleDebug + tests + ktlint), commit scaffold complet.
- 2026-08-11 Vague 1 : 4 lots moteurs intégrés, 86 tests verts, 3 bugs corrigés à l'intégration (ms GPX, grille par bande, heure du point courant) + 2 tests erronés amendés.
- 2026-08-11 Vague 2 : 5 écrans UI intégrés, navigation câblée, 137 tests verts (2 correctifs d'intégration).
- 2026-08-11 Phase 4 : lint 0 erreur, 137 tests verts, APK release signé 43.5 Mo.
- 2026-08-11 Phase 5 : preuve émulateur complète (pastille toggle, trace live, historique, heatmap, stats, offline READY + affichage sans réseau) ; 3 bugs réels corrigés (stats figées, écriture READY annulée par close(), crash MapLibre init) ; page APK déployée personaltrack.51-178-48-244.nip.io (6401 loopback, basic auth, TLS) ; host-safety diff = 0.
