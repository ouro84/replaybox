package com.replaybox.provider.francetv

import com.replaybox.core.data.CatalogStore
import com.replaybox.core.model.LiveAntenna
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.profile.RegionChoice

/** The local antennas of France TV: those of France 3 (SPEC « Ma région ») and of La 1ère (« Mon territoire »). */
object FtvRegions {

    /**
     * [siId] is its k7 id, never listed by `generic/directs`. [page] is the listing slug of its
     * replay: several antennas share one. The local Chaîne of a [page] has the same id in the catalogue.
     */
    data class Antenna(
        val id: LiveChannelId,
        val name: String,
        val label: LiveAntenna,
        val siId: String,
        val page: String,
        val number: Int,
        val place: Int,
    )

    /** By short name, in French alphabetical order. */
    val FRANCE_3: List<Antenna> = listOf(
        france3("france-3-alpes", "France 3 Alpes", "1746574b-ad9b-4484-883d-847cc0051460", "france-3_auvergne-rhone-alpes"),
        france3("france-3-alsace", "France 3 Alsace", "5eb38bef-8cdb-40aa-b5ca-02d2c79b3055", "france-3_grand-est"),
        france3("france-3-aquitaine", "France 3 Aquitaine", "892351af-cd6e-4ca9-a40b-250408d2ba8f", "france-3_nouvelle-aquitaine"),
        france3("france-3-auvergne", "France 3 Auvergne", "0d44f768-753a-49c3-8ff1-7d9fdeca4dc6", "france-3_auvergne-rhone-alpes"),
        france3("france-3-basse-normandie", "France 3 Basse-Normandie", "6874817f-ecf4-453b-9c4c-8c72f59352de", "france-3_normandie"),
        france3("france-3-bourgogne", "France 3 Bourgogne", "ce576715-5360-43a9-a11a-6a0f76b09050", "france-3_bourgogne-franche-comte"),
        france3("france-3-bretagne", "France 3 Bretagne", "feb87a79-eccb-4091-bfe4-bdb1d07c585b", "france-3_bretagne"),
        france3("france-3-centre-val-de-loire", "France 3 Centre-Val de Loire", "8abdcdea-e644-4c17-841a-8d838dc9ec02", "france-3_centre-val-de-loire"),
        france3("france-3-champagne-ardenne", "France 3 Champagne-Ardenne", "fdb92cee-b9df-4ea3-9f6f-0a683b4fb9a5", "france-3_grand-est"),
        france3("france-3-corse", "France 3 Corse ViaStella", "84591f36-2cc3-4ebb-9aba-4192295c4055", "france-3_corse-viastella"),
        france3("france-3-cote-d-azur", "France 3 Côte d'Azur", "a540113e-a0e0-45fd-a7a8-5d0ccee6f2ba", "france-3_provence-alpes-cote-d-azur"),
        france3("france-3-franche-comte", "France 3 Franche-Comté", "b00cb1d6-3792-4fc1-8ccb-0d65cc2167a0", "france-3_bourgogne-franche-comte"),
        france3("france-3-haute-normandie", "France 3 Haute-Normandie", "891e0b91-0b9c-4398-ba26-baa1ef80c55c", "france-3_normandie"),
        france3("france-3-languedoc-roussillon", "France 3 Languedoc-Roussillon", "3c8bf404-d859-4312-b3a8-7e63edbba2e9", "france-3_occitanie"),
        france3("france-3-limousin", "France 3 Limousin", "45e0880a-0d47-4e16-ada6-d6e1e9326a79", "france-3_nouvelle-aquitaine"),
        france3("france-3-lorraine", "France 3 Lorraine", "7e5cbdf4-1c89-48bd-bbf1-d8144bdb5d02", "france-3_grand-est"),
        france3("france-3-midi-pyrenees", "France 3 Midi-Pyrénées", "807d966c-1031-42f4-b0b8-14f4c4d840d8", "france-3_occitanie"),
        france3("noa", "NoA", "ea65a32f-11ed-11ea-8b6e-0050568b2441", "france-3_nouvelle-aquitaine"),
        france3("france-3-nord-pas-de-calais", "France 3 Nord-Pas-de-Calais", "3c7d6c36-68c8-45d8-b919-0911c44b81c6", "france-3_hauts-de-france"),
        france3("france-3-paris-ile-de-france", "France 3 Paris Île-de-France", "df2fbe9f-a666-4af2-bfd6-3213189c2078", "france-3_paris-ile-de-france"),
        france3("france-3-pays-de-la-loire", "France 3 Pays de la Loire", "af5476dd-0164-43d6-8dc8-4f1841bd4cde", "france-3_pays-de-la-loire"),
        france3("france-3-picardie", "France 3 Picardie", "94dd505f-23b5-48c9-ac20-249fc0601b53", "france-3_hauts-de-france"),
        france3("france-3-poitou-charentes", "France 3 Poitou-Charentes", "03fa6a93-c4b7-4616-944b-faa6914bea6e", "france-3_nouvelle-aquitaine"),
        france3("france-3-provence-alpes", "France 3 Provence-Alpes", "4931dbef-64e5-4293-8271-56188e794bcf", "france-3_provence-alpes-cote-d-azur"),
        france3("france-3-rhone-alpes", "France 3 Rhône-Alpes", "08f8633e-4963-4ddc-a2eb-8d5531f5c83f", "france-3_auvergne-rhone-alpes"),
    )

    /** By short name. France TV refuses most of them to a device in mainland France, and changes its mind. */
    val LA_1ERE: List<Antenna> = listOf(
        la1ere("guadeloupe", "Guadeloupe", "1d08fa3f-cf00-481d-a53c-a9d4a46c91ff"),
        la1ere("guyane", "Guyane", "f6f03910-bcf3-4fa9-8ee9-0e07587a0be1"),
        la1ere("martinique", "Martinique", "19b91b27-d508-4597-a1dd-b8b920309785"),
        la1ere("mayotte", "Mayotte", "f108af4a-a82a-4637-a008-c74713036565"),
        la1ere("nouvelle-caledonie", "Nouvelle-Calédonie", "d718bf92-092d-486f-9497-cd8aadeabcee"),
        la1ere("polynesie", "Polynésie", "2416a630-4d98-4954-ad69-18902a030bb1"),
        la1ere("reunion", "Réunion", "5e959b18-89d2-458b-8db7-1f1fba23b98f"),
        la1ere("saint-pierre-et-miquelon", "Saint-Pierre et Miquelon", "cdd50948-0465-4ac6-ab73-c4da11088121"),
        la1ere("wallis-et-futuna", "Wallis et Futuna", "229852d7-0bdc-46c4-aba4-3764d31beec7"),
    )

    /** Every page that lists a local antenna's replay. */
    val PAGES: Set<String> = (FRANCE_3 + LA_1ERE).map { it.page }.toSet()

    /** The caption of a [PAGES] entry that is not listed now: its network, true of every antenna that shares it. */
    val PAGE_NAMES: Map<String, String> = (FRANCE_3 + LA_1ERE).associate { it.page to it.label.network }

    /** The Chaînes that Recherche reads for France TV. */
    fun searched(choice: RegionChoice): List<String> = CatalogStore.FTV_CHANNEL_IDS + chosen(choice).map { it.page }

    /** [channelIds] and every page: what the household pinned or began in a region stays, chosen or not. */
    fun withEveryPage(channelIds: List<String>): List<String> = (channelIds + PAGES).distinct()

    fun of(id: LiveChannelId): Antenna? = (FRANCE_3 + LA_1ERE).firstOrNull { it.id == id }

    /** Null without one, or for an id this version does not know: chosen on a newer one, come by the Sync. */
    fun region(choice: RegionChoice): Antenna? = FRANCE_3.firstOrNull { it.id.value == choice.region }

    /** As [region], for La 1ère. */
    fun territory(choice: RegionChoice): Antenna? = LA_1ERE.firstOrNull { it.id.value == choice.territory }

    /** The antennas of [choice], in the order of the row. */
    fun chosen(choice: RegionChoice): List<Antenna> = listOfNotNull(region(choice), territory(choice))

    /** Home's Genre rails leave the local pages out: their replay is in Genres and Recherche only. */
    fun withoutLocal(channelIds: List<String>): List<String> = channelIds.filter { it !in PAGES }

    private fun france3(id: String, name: String, siId: String, page: String) =
        Antenna(LiveChannelId(id), name, LiveAntenna(FRANCE_3_NAME, name.removePrefix("$FRANCE_3_NAME ")), siId, page, REGION_NUMBER, REGION_PLACE)

    private fun la1ere(slug: String, name: String, siId: String) = Antenna(
        LiveChannelId("la1ere-$slug"), "$name $LA_1ERE_NAME", LiveAntenna(LA_1ERE_NAME, name), siId, "la1ere_$slug", TERRITORY_NUMBER, TERRITORY_NUMBER,
    )

    private const val FRANCE_3_NAME = "France 3"
    private const val LA_1ERE_NAME = "La 1ère"

    private const val REGION_NUMBER = 28

    /** Right after the national Chaîne. */
    private const val REGION_PLACE = 3

    /** Its place too: the last one. */
    private const val TERRITORY_NUMBER = 29
}
