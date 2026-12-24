package com.octetproof.sample

import com.octetproof.sdk.api.LatLon
import com.octetproof.sdk.api.OctetRegion
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

// The Generate screen's region: a type from the dropdown plus its parameters.
// Validation, the display label and the OctetRegion it builds all live here, so
// Generate stays disabled until `problem` is null and a region factory is never
// called with input it would reject. LOCKSTEP with iOS RegionChoice.swift: same
// types, labels, defaults and messages.

/** The region types the Generate screen can prove, in dropdown order. */
enum class RegionKind(val title: String) {
    COUNTRY("Country"),
    SUBDIVISION("Subdivision"),
    CITY("City"),
    CIRCLE("Circle"),
    ELLIPSE("Ellipse"),
    BOX("Box (3D)"),
    CELLS("Cell set (S2)"),
    EARTH("Earth"),
    VOXELS("Voxel set");

    /** Lower-case name, as stored with the proof ("circle", …), same as iOS. */
    val key: String get() = name.lowercase(Locale.ROOT)

    /** Finer than a subdivision: the types "Answer area questions at PLAUSIBLE" can help. */
    val belowSubdivision: Boolean get() = this != COUNTRY && this != SUBDIVISION && this != EARTH

    companion object {
        private val BASE = setOf(COUNTRY, SUBDIVISION, CITY, CIRCLE, ELLIPSE, BOX, EARTH)

        /** Types this app offers: those every SDK build has, plus any the channel adds. */
        val offered: List<RegionKind> get() = entries.filter { it in BASE || it in channelRegionKinds }
    }
}

/** Circle radius choices, in metres. */
val circleRadiiM = listOf(25, 50, 100, 500, 5_000)

/** Height range of one voxel-set entry, in bins of 2^(25 − zoom) m. */
data class HeightBins(val zoom: Int, val fMin: Long, val fMax: Long)

/**
 * The selected region type and its parameters. Persisted in [AppSettings]
 * WITHOUT the coordinate fields (centre, box bounds, all @Transient): those are
 * refilled from the current location, so the device's position is never written
 * to disk.
 */
@Serializable
data class RegionChoice(
    val kind: RegionKind = RegionKind.COUNTRY,
    /** The country the user picked; null = follow the GPS country. */
    val countryISO: String? = null,
    val subdivision: String = "GB-ENG",
    val city: String = "London",
    val radiusM: Int = 50,
    val semiMajorM: String = "200",
    val semiMinorM: String = "100",
    val rotationDeg: String = "0",
    val altMinM: String = "-100",
    val altMaxM: String = "1000",
    val s2Token: String = S2Token.token(S2Token.parent(S2Token.SAMPLE_LEAF, 13)),
    val earthMaxAltM: String = "10000",
    // Never persisted.
    @Transient val gpsCountryISO: String? = null,
    @Transient val lat: String = "",
    @Transient val lon: String = "",
    @Transient val latMin: String = "",
    @Transient val latMax: String = "",
    @Transient val lonMin: String = "",
    @Transient val lonMax: String = "",
) {
    // MARK: - parsed parameters

    val effectiveCountryISO: String get() = countryISO ?: gpsCountryISO ?: defaultCountry.iso
    val subdivisionCode: String get() = subdivision.trim().uppercase(Locale.ROOT)
    val cityName: String get() = city.trim()

    val centre: Pair<Double, Double>?
        get() {
            val la = num(lat) ?: return null
            val lo = num(lon) ?: return null
            return if (la in -90.0..90.0 && lo in -180.0..180.0) la to lo else null
        }

    val cellId: ULong? get() = S2Token.parse(s2Token)

    val heightBins: HeightBins?
        get() {
            val lo = num(altMinM) ?: return null
            val hi = num(altMaxM) ?: return null
            return S2Token.heightBins(lo, hi)
        }

    // MARK: - validation

    /** Why Generate is disabled, or null when the parameters make a valid region. */
    val problem: String?
        get() = when (kind) {
            RegionKind.COUNTRY -> if (isCountryCode(effectiveCountryISO)) null else "Pick a country"
            RegionKind.SUBDIVISION ->
                if (isSubdivisionCode(subdivisionCode)) null else "Enter an ISO 3166-2 code such as GB-ENG or US-NY"
            RegionKind.CITY -> if (cityName.isEmpty()) "Enter a city name" else null
            RegionKind.CIRCLE -> when {
                centre == null -> CENTRE_PROBLEM
                radiusM !in circleRadiiM -> "Pick a radius"
                else -> null
            }
            RegionKind.ELLIPSE -> {
                val major = num(semiMajorM)
                val minor = num(semiMinorM)
                val rot = num(rotationDeg)
                when {
                    centre == null -> CENTRE_PROBLEM
                    major == null || minor == null || minor <= 0 || major < minor ->
                        "Semi-axes must be above 0 m, the first at least the second"
                    rot == null || rot < 0 || rot >= 360 -> "Rotation must be 0 to 359.9°"
                    else -> null
                }
            }
            RegionKind.BOX -> {
                val a = num(latMin); val b = num(latMax); val c = num(lonMin); val d = num(lonMax)
                val lo = num(altMinM); val hi = num(altMaxM)
                when {
                    a == null || b == null || a >= b || a < -90 || b > 90 ||
                        c == null || d == null || c >= d || c < -180 || d > 180 ->
                        "Set the box: min below max, latitude −90 to 90, longitude −180 to 180"
                    lo == null || hi == null || lo >= hi -> "Altitude min must be below max"
                    else -> null
                }
            }
            RegionKind.CELLS -> if (cellId == null) CELL_PROBLEM else null
            RegionKind.EARTH -> {
                val m = num(earthMaxAltM)
                if (m == null || m <= 0) "Max altitude must be above 0 m" else null
            }
            RegionKind.VOXELS -> when {
                cellId == null -> CELL_PROBLEM
                heightBins == null -> "Altitude min must be below max, within ±100,000 m"
                else -> null
            }
        }

    // MARK: - the region

    /** The region to prove, or null while [problem] is set (or the channel lacks the type). */
    fun makeRegion(): OctetRegion? {
        if (problem != null) return null
        return when (kind) {
            RegionKind.COUNTRY -> OctetRegion.country(effectiveCountryISO)
            RegionKind.SUBDIVISION -> OctetRegion.subdivision(subdivisionCode)
            RegionKind.CITY -> OctetRegion.city(cityName)
            RegionKind.CIRCLE -> centre?.let { (la, lo) -> OctetRegion.disc(LatLon(la, lo), radiusM.toDouble()) }
            RegionKind.ELLIPSE -> {
                val (la, lo) = centre ?: return null
                OctetRegion.ellipse(
                    LatLon(la, lo), num(semiMajorM) ?: return null,
                    num(semiMinorM) ?: return null, num(rotationDeg) ?: return null,
                )
            }
            RegionKind.BOX -> OctetRegion.box3D(
                (num(latMin) ?: return null)..(num(latMax) ?: return null),
                (num(lonMin) ?: return null)..(num(lonMax) ?: return null),
                (num(altMinM) ?: return null)..(num(altMaxM) ?: return null),
            )
            RegionKind.EARTH -> OctetRegion.earth(num(earthMaxAltM) ?: return null)
            RegionKind.CELLS -> channelS2Region(cellId ?: return null, null)
            RegionKind.VOXELS -> channelS2Region(cellId ?: return null, heightBins ?: return null)
        }
    }

    // MARK: - labels (non-sensitive: coordinates rounded to 2 decimals, about 1 km)

    /** Result-card and stored-proof label, e.g. "Within 50 m of 51.50, −0.12". */
    val label: String
        get() = when (kind) {
            RegionKind.COUNTRY -> "In ${countryName(effectiveCountryISO)}"
            RegionKind.SUBDIVISION -> "In $subdivisionCode"
            RegionKind.CITY -> "In $cityName"
            RegionKind.CIRCLE -> "Within ${distance(radiusM.toDouble())} of $centreText"
            RegionKind.ELLIPSE ->
                "In ${metres(semiMajorM)} × ${metres(semiMinorM)} m ellipse at $centreText, rotated ${metres(rotationDeg)}°"
            RegionKind.BOX ->
                "In box ${coord(latMin)}…${coord(latMax)}, ${coord(lonMin)}…${coord(lonMax)}, $altText m"
            RegionKind.CELLS -> "In S2 cell $cellText"
            RegionKind.EARTH -> "On Earth, up to ${metres(earthMaxAltM)} m"
            RegionKind.VOXELS -> "In S2 voxel $cellText, $altText m"
        }

    /** Stored with the proof: the type's parameters, coordinates rounded like [label]. */
    val params: String
        get() = when (kind) {
            RegionKind.COUNTRY -> "iso=$effectiveCountryISO"
            RegionKind.SUBDIVISION -> "iso=$subdivisionCode"
            RegionKind.CITY -> "name=$cityName"
            RegionKind.CIRCLE -> "centre=$plainCentre;radius_m=$radiusM"
            RegionKind.ELLIPSE ->
                "centre=$plainCentre;semi_major_m=${metres(semiMajorM)};semi_minor_m=${metres(semiMinorM)};rotation_deg=${metres(rotationDeg)}"
            RegionKind.BOX ->
                "lat=${plain(latMin)}..${plain(latMax)};lon=${plain(lonMin)}..${plain(lonMax)};alt_m=${metres(altMinM)}..${metres(altMaxM)}"
            RegionKind.CELLS -> "token=${s2Token.lowercase(Locale.ROOT)};level=${cellId?.let(S2Token::level) ?: 0}"
            RegionKind.EARTH -> "max_alt_m=${metres(earthMaxAltM)}"
            RegionKind.VOXELS ->
                "token=${s2Token.lowercase(Locale.ROOT)};level=${cellId?.let(S2Token::level) ?: 0};alt_m=${metres(altMinM)}..${metres(altMaxM)}"
        }

    /** For the sanitized debug feed: never a coordinate. */
    val logTag: String
        get() = when (kind) {
            RegionKind.COUNTRY -> effectiveCountryISO
            RegionKind.SUBDIVISION -> subdivisionCode
            else -> kind.key
        }

    private val centreText: String get() = "${coord(lat)}, ${coord(lon)}"
    private val plainCentre: String get() = "${plain(lat)},${plain(lon)}"
    private val altText: String get() = "${metres(altMinM)}…${metres(altMaxM)}"
    private val cellText: String
        get() = cellId?.let { "${S2Token.token(it)} (level ${S2Token.level(it)})" } ?: s2Token

    // MARK: - location

    /** Fill the centre and the box (±0.005° around the fix) from a location. */
    fun withLocation(la: Double, lo: Double): RegionChoice = copy(
        lat = fmt5(la), lon = fmt5(lo),
        latMin = fmt5(max(-90.0, la - 0.005)), latMax = fmt5(min(90.0, la + 0.005)),
        lonMin = fmt5(max(-180.0, lo - 0.005)), lonMax = fmt5(min(180.0, lo + 0.005)),
    )

    /** First fix: default the centre to the current location unless one is set. */
    fun withLocationIfEmpty(la: Double, lo: Double): RegionChoice =
        if (listOf(lat, lon, latMin, latMax, lonMin, lonMax).all { it.isEmpty() }) withLocation(la, lo) else this
}

private const val CENTRE_PROBLEM = "Set a centre: latitude −90 to 90, longitude −180 to 180"
private const val CELL_PROBLEM = "Enter an S2 cell token (1 to 16 hex digits)"

// MARK: - parsing + formatting helpers

/** A finite number from a text field ("−" accepted for minus), else null. */
private fun num(s: String): Double? =
    s.trim().replace('−', '-').toDoubleOrNull()?.takeIf { it.isFinite() }

private fun isCountryCode(s: String) = s.length == 2 && s.all { it in 'A'..'Z' }

/** ISO 3166-2 shape the SDK accepts: two letters, a hyphen, 1–3 letters or digits. */
fun isSubdivisionCode(s: String): Boolean {
    if (s.length !in 4..6 || s[2] != '-') return false
    return s.substring(0, 2).all { it in 'A'..'Z' } &&
        s.substring(3).all { it in 'A'..'Z' || it in '0'..'9' }
}

private fun fmt5(v: Double) = String.format(Locale.US, "%.5f", v)

/** Coordinate for a label: 2 decimals, typographic minus. */
private fun coord(s: String): String =
    num(s)?.let { String.format(Locale.US, "%.2f", it).replace('-', '−') } ?: "?"

/** Coordinate for stored params: 2 decimals, ASCII minus. */
private fun plain(s: String): String = num(s)?.let { String.format(Locale.US, "%.2f", it) } ?: "?"

/** A metre value for a label: whole numbers plain, else one decimal. */
private fun metres(s: String): String {
    val v = num(s) ?: return "?"
    val text = if (v == Math.rint(v) && abs(v) < 1e15) v.toLong().toString() else String.format(Locale.US, "%.1f", v)
    return text.replace('-', '−')
}

private fun distance(m: Double): String =
    if (m >= 1_000) "${metres((m / 1_000).toString())} km" else "${metres(m.toString())} m"

// MARK: - S2 tokens (sample-side: the SDK has no public lat/lon → cell helper)

object S2Token {
    /** The level-30 cell at London (51.5074, −0.1278), from the SDK's S2 test vectors.
     *  Its ancestors are the sample cells the level menu offers. */
    const val SAMPLE_LEAF: ULong = 0x487604ce36748fa9uL
    val sampleLevels = (10..16).toList()

    /** A cell id from its token (1–16 hex digits, trailing zeros dropped), or null when
     *  it is not a valid S2 cell: face 0–5 and the lowest set bit at an even position. */
    fun parse(token: String): ULong? {
        val t = token.trim().lowercase(Locale.ROOT)
        if (t.length !in 1..16 || !t.all { it in '0'..'9' || it in 'a'..'f' }) return null
        val id = t.padEnd(16, '0').toULongOrNull(16) ?: return null
        val lsb = id and (0uL - id)
        return if ((id shr 61) < 6uL && (lsb and 0x1555555555555555uL) != 0uL) id else null
    }

    fun token(id: ULong): String = id.toString(16).padStart(16, '0').trimEnd('0')

    fun level(id: ULong): Int = 30 - id.countTrailingZeroBits() / 2

    /** The ancestor of [id] at [level] (not deeper than [id]'s own level). */
    fun parent(id: ULong, level: Int): ULong {
        val l = 1uL shl (2 * (30 - level))
        return (id and (0uL - l)) or l
    }

    /** `[altMin, altMax)` m as one voxel-set height range: 1 m bins (zoom 25), then
     *  merged to the coarsest zoom that still states it exactly, as the SDK requires. */
    fun heightBins(altMinM: Double, altMaxM: Double): HeightBins? {
        if (altMinM >= altMaxM || abs(altMinM) > 100_000 || abs(altMaxM) > 100_000) return null
        var zoom = 25
        var lo = floor(altMinM).toLong()
        var hi = ceil(altMaxM).toLong() - 1
        while (zoom > 0 && (lo and 1L) == 0L && (hi and 1L) == 1L) {
            lo = lo shr 1
            hi = (hi - 1) shr 1
            zoom -= 1
        }
        return HeightBins(zoom, lo, hi)
    }
}
