package com.brakebol.engine.osm

import com.brakebol.engine.EngineConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.util.Locale
import kotlin.math.cos
import kotlin.math.floor

data class LatLon(val lat: Double, val lon: Double)

data class BBox(val south: Double, val west: Double, val north: Double, val east: Double) {
    fun contains(lat: Double, lon: Double) = lat in south..north && lon in west..east
    fun union(o: BBox) = BBox(minOf(south, o.south), minOf(west, o.west), maxOf(north, o.north), maxOf(east, o.east))
}

data class OsmNode(val id: Long, val lat: Double, val lon: Double, val tags: Map<String, String>)

/** A way with its geometry (Overpass `out geom`). [nodeIds] may be empty if the server omitted them. */
data class OsmWay(val id: Long, val nodeIds: List<Long>, val geometry: List<LatLon>, val tags: Map<String, String>) {
    val highway: String? get() = tags["highway"]
}

/** A point-like feature that only matters for its position (school, marketplace, shop) – ways/relations via `center`. */
data class OsmPlace(val type: String, val id: Long, val lat: Double, val lon: Double, val tags: Map<String, String>)

data class OverpassResult(
    val nodes: List<OsmNode>,
    val ways: List<OsmWay>,
    val places: List<OsmPlace>,
    /** `osm3s.timestamp_osm_base` – how fresh the OSM data on the server was. */
    val osmBase: String?,
)

/** Builds the Overpass QL query for one bounding box. One request per area keeps us within the usage policy. */
object OverpassQuery {
    private const val ROADS =
        "motorway|trunk|primary|secondary|tertiary|unclassified|residential|living_street|" +
            "motorway_link|trunk_link|primary_link|secondary_link|tertiary_link"

    fun build(b: BBox, timeoutS: Int = 25): String {
        val bbox = String.format(Locale.US, "%.5f,%.5f,%.5f,%.5f", b.south, b.west, b.north, b.east)
        return """
            [out:json][timeout:$timeoutS][bbox:$bbox];
            (
              node["traffic_calming"];
              node["highway"="crossing"];
              node["crossing"]["crossing"!="no"];
              node["hazard"];
              way["hazard"];
            );
            out body geom;
            way["highway"~"^($ROADS)$"];
            out body geom;
            nwr["amenity"~"^(school|kindergarten|college|marketplace)$"];
            out center tags;
            node["shop"];
            out skel;
        """.trimIndent()
    }
}

/** Parses Overpass JSON (kotlinx.serialization, no Android). Unknown element types are ignored. */
object OverpassParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(text: String): OverpassResult {
        val root = json.parseToJsonElement(text).jsonObject
        val nodes = ArrayList<OsmNode>()
        val ways = ArrayList<OsmWay>()
        val places = ArrayList<OsmPlace>()
        val seenNodes = HashSet<Long>()
        val seenWays = HashSet<Long>()
        val elements = root["elements"]?.jsonArray ?: JsonArray(emptyList())
        for (el in elements) {
            val o = el.jsonObject
            val type = o.str("type") ?: continue
            val id = o["id"]?.jsonPrimitive?.longOrNull ?: continue
            val tags = o["tags"]?.jsonObject?.mapValues { it.value.jsonPrimitive.contentOrNull ?: "" } ?: emptyMap()
            when {
                type == "node" -> {
                    val lat = o.num("lat") ?: continue
                    val lon = o.num("lon") ?: continue
                    // `out skel` shop nodes arrive without tags; schools/markets carry their amenity tag
                    if (tags.isEmpty() || tags["amenity"] in PLACE_AMENITIES) places += OsmPlace(type, id, lat, lon, tags)
                    if (isHazardNode(tags) && seenNodes.add(id)) nodes += OsmNode(id, lat, lon, tags)
                }
                (type == "way" || type == "relation") && tags["amenity"] in PLACE_AMENITIES -> {
                    val c = o["center"]?.jsonObject ?: continue
                    places += OsmPlace(type, id, c.num("lat") ?: continue, c.num("lon") ?: continue, tags)
                }
                type == "way" -> {
                    val geom = o["geometry"]?.jsonArray?.mapNotNull { g ->
                        val go = g as? JsonObject ?: return@mapNotNull null
                        val la = go.num("lat"); val lo = go.num("lon")
                        if (la == null || lo == null) null else LatLon(la, lo)
                    } ?: emptyList()
                    val ids = o["nodes"]?.jsonArray?.mapNotNull { it.jsonPrimitive.longOrNull } ?: emptyList()
                    if (geom.size >= 2 && seenWays.add(id)) ways += OsmWay(id, ids, geom, tags)
                }
            }
        }
        val base = root["osm3s"]?.jsonObject?.str("timestamp_osm_base")
        return OverpassResult(nodes, ways, places, base)
    }

    private val PLACE_AMENITIES = setOf("school", "kindergarten", "college", "marketplace")

    private fun isHazardNode(t: Map<String, String>) =
        "traffic_calming" in t || "hazard" in t || t["highway"] == "crossing" || "crossing" in t

    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.contentOrNull
    private fun JsonObject.num(k: String) = this[k]?.jsonPrimitive?.doubleOrNull
}

/** Square area tiles used to cache OSM hazards offline and to decide when to refresh. */
object AreaTiles {
    fun key(lat: Double, lon: Double, cfg: EngineConfig = EngineConfig.DEFAULT): String {
        val d = cfg.osmTileDeg
        return "${floor(lat / d).toLong()}:${floor(lon / d).toLong()}"
    }

    fun bbox(key: String, cfg: EngineConfig = EngineConfig.DEFAULT): BBox {
        val (y, x) = key.split(':').map { it.toLong() }
        val d = cfg.osmTileDeg
        return BBox(y * d, x * d, (y + 1) * d, (x + 1) * d)
    }

    /** Tiles touching the square of ±[radiusM] around a point, nearest first. */
    fun around(lat: Double, lon: Double, radiusM: Double, cfg: EngineConfig = EngineConfig.DEFAULT): List<String> {
        val dLat = radiusM / 111_320.0
        val dLon = radiusM / (111_320.0 * cos(Math.toRadians(lat)).coerceAtLeast(0.01))
        val d = cfg.osmTileDeg
        val y0 = floor((lat - dLat) / d).toLong(); val y1 = floor((lat + dLat) / d).toLong()
        val x0 = floor((lon - dLon) / d).toLong(); val x1 = floor((lon + dLon) / d).toLong()
        val out = ArrayList<String>()
        for (y in y0..y1) for (x in x0..x1) out += "$y:$x"
        return out.sortedBy { k -> val b = bbox(k, cfg); val cy = (b.south + b.north) / 2; val cx = (b.west + b.east) / 2
            (cy - lat) * (cy - lat) + (cx - lon) * (cx - lon) }
    }

    fun union(keys: Collection<String>, cfg: EngineConfig = EngineConfig.DEFAULT): BBox =
        keys.map { bbox(it, cfg) }.reduce { a, b -> a.union(b) }
}
