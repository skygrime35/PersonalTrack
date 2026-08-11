package com.personaltrack.map

/** Default max zoom for a predefined pack (must-have #4: "packs pays/région à cocher"). */
const val PACK_DEFAULT_MAX_ZOOM = 12

/** A named downloadable map pack: a fixed bbox + zoom range, offered next to custom framed areas. */
data class MapPack(
    val name: String,
    val minLat: Double,
    val minLon: Double,
    val maxLat: Double,
    val maxLon: Double,
    val maxZoom: Int = PACK_DEFAULT_MAX_ZOOM,
) {
    val bounds: GeoBounds get() = GeoBounds(minLat, minLon, maxLat, maxLon)
}

/** A problem found by [sanityCheckPacks]; [PredefinedPacks.ALL] is expected to yield none. */
data class PackSanityIssue(val packName: String, val reason: String)

/**
 * The catalogue offered on the offline-maps screen: the 13 French metropolitan regions (Corsica is
 * one of the 13, not an addition), the European countries a French traveller crosses most often,
 * Morocco, and two reasonably-sized US coastal zones. Bboxes are deliberately approximate rectangles
 * (real borders are not rectangles) — good enough to seed an OfflineManager tile-pyramid download.
 */
object PredefinedPacks {
    val FRENCH_REGIONS =
        listOf(
            MapPack("Auvergne-Rhône-Alpes", minLat = 44.1, minLon = 2.0, maxLat = 46.8, maxLon = 7.2),
            MapPack("Bourgogne-Franche-Comté", minLat = 46.2, minLon = 2.8, maxLat = 48.4, maxLon = 7.2),
            MapPack("Bretagne", minLat = 47.2, minLon = -5.2, maxLat = 48.9, maxLon = -1.0),
            MapPack("Centre-Val de Loire", minLat = 46.3, minLon = 0.0, maxLat = 48.9, maxLon = 3.1),
            MapPack("Corse", minLat = 41.3, minLon = 8.5, maxLat = 43.1, maxLon = 9.6),
            MapPack("Grand Est", minLat = 47.4, minLon = 3.4, maxLat = 50.2, maxLon = 8.2),
            MapPack("Hauts-de-France", minLat = 49.0, minLon = 1.4, maxLat = 51.1, maxLon = 4.3),
            MapPack("Île-de-France", minLat = 48.1, minLon = 1.4, maxLat = 49.3, maxLon = 3.6),
            MapPack("Normandie", minLat = 48.2, minLon = -1.9, maxLat = 50.1, maxLon = 1.8),
            MapPack("Nouvelle-Aquitaine", minLat = 42.8, minLon = -1.8, maxLat = 46.9, maxLon = 2.6),
            MapPack("Occitanie", minLat = 42.3, minLon = -0.3, maxLat = 45.0, maxLon = 4.9),
            MapPack("Pays de la Loire", minLat = 46.3, minLon = -2.6, maxLat = 48.6, maxLon = 0.9),
            MapPack("Provence-Alpes-Côte d'Azur", minLat = 42.9, minLon = 4.2, maxLat = 45.2, maxLon = 7.7),
        )

    val EUROPEAN_COUNTRIES =
        listOf(
            MapPack("Belgique", minLat = 49.4, minLon = 2.5, maxLat = 51.6, maxLon = 6.5),
            MapPack("Pays-Bas", minLat = 50.7, minLon = 3.3, maxLat = 53.6, maxLon = 7.3),
            MapPack("Luxembourg", minLat = 49.4, minLon = 5.7, maxLat = 50.2, maxLon = 6.6),
            MapPack("Allemagne", minLat = 47.2, minLon = 5.8, maxLat = 55.1, maxLon = 15.1),
            MapPack("Suisse", minLat = 45.8, minLon = 5.9, maxLat = 47.9, maxLon = 10.6),
            MapPack("Italie", minLat = 36.6, minLon = 6.6, maxLat = 47.1, maxLon = 18.6),
            MapPack("Espagne", minLat = 36.0, minLon = -9.4, maxLat = 43.9, maxLon = 3.4),
            MapPack("Portugal", minLat = 36.8, minLon = -9.6, maxLat = 42.2, maxLon = -6.1),
            MapPack("Royaume-Uni", minLat = 49.9, minLon = -8.2, maxLat = 58.7, maxLon = 1.8),
            MapPack("Irlande", minLat = 51.4, minLon = -10.6, maxLat = 55.4, maxLon = -5.9),
            MapPack("Autriche", minLat = 46.4, minLon = 9.5, maxLat = 49.0, maxLon = 17.2),
            MapPack("République tchèque", minLat = 48.5, minLon = 12.0, maxLat = 51.1, maxLon = 18.9),
            MapPack("Pologne", minLat = 49.0, minLon = 14.1, maxLat = 54.9, maxLon = 24.2),
            MapPack("Grèce", minLat = 34.8, minLon = 19.3, maxLat = 41.8, maxLon = 28.3),
            MapPack("Croatie", minLat = 42.4, minLon = 13.4, maxLat = 46.6, maxLon = 19.5),
        )

    val OTHER_COUNTRIES =
        listOf(
            MapPack("Maroc", minLat = 27.6, minLon = -13.2, maxLat = 35.9, maxLon = -1.0),
            MapPack("USA - côte Est", minLat = 25.1, minLon = -81.5, maxLat = 44.9, maxLon = -66.9),
            MapPack("USA - côte Ouest", minLat = 32.5, minLon = -124.5, maxLat = 49.0, maxLon = -114.0),
        )

    val ALL: List<MapPack> = FRENCH_REGIONS + EUROPEAN_COUNTRIES + OTHER_COUNTRIES
}

/** Validates bbox ordering, coordinate range and zoom sanity; [PredefinedPacks.ALL] must yield an empty list. */
fun sanityCheckPacks(packs: List<MapPack> = PredefinedPacks.ALL): List<PackSanityIssue> {
    val issues = mutableListOf<PackSanityIssue>()
    val seenNames = mutableSetOf<String>()
    for (pack in packs) {
        if (pack.minLat >= pack.maxLat) issues += PackSanityIssue(pack.name, "minLat >= maxLat")
        if (pack.minLon >= pack.maxLon) issues += PackSanityIssue(pack.name, "minLon >= maxLon")
        if (pack.minLat < -90.0 || pack.maxLat > 90.0) issues += PackSanityIssue(pack.name, "latitude out of [-90, 90]")
        if (pack.minLon < -180.0 || pack.maxLon > 180.0) issues += PackSanityIssue(pack.name, "longitude out of [-180, 180]")
        if (pack.maxZoom !in 0..20) issues += PackSanityIssue(pack.name, "maxZoom out of [0, 20]")
        if (!seenNames.add(pack.name)) issues += PackSanityIssue(pack.name, "duplicate pack name")
    }
    return issues
}
