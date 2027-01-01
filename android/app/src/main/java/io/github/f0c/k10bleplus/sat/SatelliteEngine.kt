package io.github.f0c.k10bleplus.sat

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import org.json.JSONArray
import kotlinx.coroutines.CancellationException
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

data class AmateurSatellite(
    val id: String,
    val noradId: Int,
    val name: String,
    val mode: String,
    val downlinkMHz: Double,
    val uplinkMHz: Double,
    val toneHz: Double? = null,
    val tle1: String = "",
    val tle2: String = ""
) {
    val orbitOnly: Boolean get() = downlinkMHz<=0.0
    val isReceiveOnly: Boolean get() = uplinkMHz <= 0.0
    // The combined FM/APRS channel also leaves the receiver audio on the radio.
    val isFm: Boolean get() = mode.startsWith("FM", ignoreCase = true)
    val isSstv: Boolean get() = mode.uppercase(Locale.US).contains("SSTV")
    val shortName: String
        get() {
            val base = satelliteName.substringBefore(" (")
            return base.filter { it.isLetterOrDigit() || it == '-' }
        }

    val satelliteName: String
        get() = when (noradId) {
            25544 -> "ISS (ZARYA)"
            57172 -> "UMKA-1 (RS40S)"
            59112 -> "SONATE-2"
            27607 -> "SO-50 (SaudiSat-1C)"
            43017 -> "AO-91 (RadFxSat)"
            43678 -> "PO-101 (Diwata-2B)"
            40908 -> "LilacSat-2 (CAS-3H)"
            else -> name
        }

    val channelLabel: String
        get() = if (orbitOnly) "轨道观测" else when (id) {
            "iss-fm" -> "FM (437.800 / 145.990)"
            "iss-aprs" -> "APRS (437.825)"
            "iss-sstv-u" -> "SSTV (437.550)"
            "iss-sstv-v" -> "SSTV (145.800)"
            else -> "$mode (${String.format(Locale.US, "%.3f", downlinkMHz)})"
        }
}

data class SatelliteLookAngle(
    val azimuthDeg: Double,
    val elevationDeg: Double,
    val rangeKm: Double,
    val rangeRateKmS: Double
) {
    fun dopplerDownlinkMHz(nominalMHz: Double): Double = nominalMHz * (1.0 - rangeRateKmS / 299_792.458)
    fun dopplerUplinkMHz(nominalMHz: Double): Double = nominalMHz / (1.0 - rangeRateKmS / 299_792.458)
}

data class SkyPoint(val azDeg: Double, val elDeg: Double)

data class SatellitePass(
    val satellite: AmateurSatellite,
    val aosMs: Long,
    val tcaMs: Long,
    val losMs: Long,
    val maxElevationDeg: Double,
    val aosAzimuthDeg: Double,
    val losAzimuthDeg: Double,
    val trackPoints: List<SkyPoint>
) {
    val id: String get() = "${satellite.noradId}-${(tcaMs / 600_000.0).roundToLong()}"
    val durationSec: Int get() = ((losMs - aosMs) / 1000L).toInt()
    val isActiveNow: Boolean
        get() {
            val now = System.currentTimeMillis()
            return now in aosMs..losMs
        }
}

/**
 * Near-Earth SGP4 propagation and cached TLE updates
 * for amateur radio LEO satellites (mirrors K10 BLE Plus catalog & pass prediction).
 */
data class Subpoint(val lat:Double,val lon:Double,val heightKm:Double)

object SatelliteEngine {
    val defaultCatalog: List<AmateurSatellite> = listOf(
        AmateurSatellite("iss-fm", 25544, "ISS (FM Voice)", "FM Voice", 437.800, 145.990, 67.0),
        AmateurSatellite("iss-aprs", 25544, "ISS (APRS 437.825)", "APRS 1200", 437.825, 437.825, null),
        AmateurSatellite("iss-sstv-u", 25544, "ISS (SSTV 437.550)", "SSTV UHF", 437.550, 0.0, null),
        AmateurSatellite("iss-sstv-v", 25544, "ISS (SSTV 145.800)", "SSTV VHF", 145.800, 0.0, null),
        // Observing targets have no preset radio channel. Never tune to 0.
        AmateurSatellite("tiangong",48274,"中国空间站 · 天宫","轨道观测",0.0,0.0),
        AmateurSatellite("hst",20580,"哈勃空间望远镜","轨道观测",0.0,0.0),
        AmateurSatellite("landsat8",39084,"Landsat 8","轨道观测",0.0,0.0),
        AmateurSatellite("landsat9",49260,"Landsat 9","轨道观测",0.0,0.0),
        AmateurSatellite("umka1-sstv", 57172, "UMKA-1 (RS40S · SSTV)", "SSTV", 437.625, 0.0, null),
        AmateurSatellite("sonate2-sstv", 59112, "SONATE-2 (SSTV)", "SSTV", 145.880, 0.0, null),
        AmateurSatellite("so50", 27607, "SO-50 (SaudiSat-1C)", "FM Voice", 436.795, 145.850, 67.0),
        AmateurSatellite("ao91", 43017, "AO-91 (RadFxSat)", "FM Voice", 145.960, 435.250, 67.0),
        AmateurSatellite("po101", 43678, "PO-101 (Diwata-2B)", "FM Voice", 145.900, 437.500, 141.3),
        AmateurSatellite("lilacsat2", 40908, "LilacSat-2 (CAS-3H)", "FM / APRS", 437.200, 144.350, null),
        AmateurSatellite("io86", 40931, "IO-86 (LAPAN-A2)", "FM Voice", 435.880, 145.880, 88.5),
        AmateurSatellite("rs38s-sstv", 57189, "RS38S (VIZARD-meteo)", "SSTV", 437.825, 0.0, null),
        AmateurSatellite("rs57s-sstv", 57182, "RS57S (Monitor-4)", "SSTV", 436.080, 0.0, null),
        AmateurSatellite("rs27s-sstv", 57203, "RS27S (UTMN2)", "SSTV", 436.125, 0.0, null),
        AmateurSatellite("rs18s-sstv", 67290, "RS18S (Cholbon)", "SSTV", 437.350, 0.0, null),
        AmateurSatellite("rs95s-sstv", 67291, "RS95S (QMR-KWT 2)", "SSTV", 436.950, 0.0, null),
        AmateurSatellite("hc1px-sstv", 67279, "HC1PX (Galapagos-UTE)", "SSTV", 437.050, 0.0, null)
    )

    private const val RE = 6378.137 // WGS-84 equatorial radius km
    private const val DEG2RAD = PI / 180.0
    private const val RAD2DEG = 180.0 / PI

    private fun parseTle(line1: String, line2: String): NearEarthOrbit? {
        if (line1.length < 68 || line2.length < 68 || !line1.startsWith("1 ") ||
            !line2.startsWith("2 ") || line1.substring(2,7) != line2.substring(2,7)) return null
        return try {
            val yr2 = line1.substring(18, 20).trim().toInt()
            val year = if (yr2 < 57) 2000 + yr2 else 1900 + yr2
            val dayOfYear = line1.substring(20, 32).trim().toDouble()
            val epochJd = jan1Julian(year) + (dayOfYear - 1.0)

            val inc = line2.substring(8, 16).trim().toDouble() * DEG2RAD
            val raan = line2.substring(17, 25).trim().toDouble() * DEG2RAD
            val ecc = ("0." + line2.substring(26, 33).trim()).toDouble()
            val argp = line2.substring(34, 42).trim().toDouble() * DEG2RAD
            val ma = line2.substring(43, 51).trim().toDouble() * DEG2RAD
            val revPerDay = line2.substring(52, 63).trim().toDouble()
            val bstar = line1.substring(53,61).replace(' ', '0')
            val drag = (if (bstar.first() == '-') -1 else 1) *
                ("0." + bstar.substring(1,6) + "e" + bstar.substring(6)).toDouble()
            if (dayOfYear !in 1.0..<367.0 || ecc !in 0.0..<1.0 || inc !in 0.0..PI ||
                !raan.isFinite() || !argp.isFinite() || !ma.isFinite() ||
                revPerDay !in 6.4..17.0) return null
            NearEarthOrbit(epochJd, inc, raan, ecc, argp, ma, revPerDay * 2 * PI / 1440, drag)
        } catch (_: Exception) {
            null
        }
    }

    private fun jan1Julian(year: Int): Double {
        val y = year - 1
        val a = y / 100
        val b = 2 - a + a / 4
        return kotlin.math.floor(365.25 * (y + 4716)) + kotlin.math.floor(30.6001 * 14) + 1.0 + b - 1524.5
    }

    private fun unixMsToJd(ms: Long): Double = ms / 86_400_000.0 + 2440587.5

    fun tleEpochMs(sat: AmateurSatellite): Long? =
        parseTle(sat.tle1, sat.tle2)?.let { ((it.epochJd-2440587.5)*86_400_000).roundToLong() }

    fun isCurrent(sat: AmateurSatellite, now: Long): Boolean {
        val epoch = tleEpochMs(sat) ?: return false
        return now-epoch in -86_400_000L..7*86_400_000L
    }

    private fun gmstRad(jd: Double): Double {
        val t = (jd - 2451545.0) / 36525.0
        var gmstDeg = 280.46061837 + 360.98564736629 * (jd - 2451545.0) + 0.000387933 * t * t - t * t * t / 38710000.0
        gmstDeg %= 360.0
        if (gmstDeg < 0) gmstDeg += 360.0
        return gmstDeg * DEG2RAD
    }

    private fun satEcefKm(el: NearEarthOrbit, jd: Double): DoubleArray? {
        val (xEci, yEci, zEci) = el.position(jd) ?: return null
        val gmst = gmstRad(jd)
        val cosG = cos(gmst); val sinG = sin(gmst)
        val xEcef = cosG * xEci + sinG * yEci
        val yEcef = -sinG * xEci + cosG * yEci
        return doubleArrayOf(xEcef, yEcef, zEci)
    }

    private fun geodetic(el: NearEarthOrbit, ms:Long):Subpoint? {
        val (x,y,z)=satEcefKm(el,unixMsToJd(ms)) ?: return null
        val p=sqrt(x*x+y*y)
        val e2=0.0066943799901413165
        var lat=atan2(z,p*(1-e2))
        var n=RE
        repeat(6) {
            n=RE/sqrt(1-e2*sin(lat)*sin(lat))
            lat=atan2(z+e2*n*sin(lat),p)
        }
        val h=if(abs(cos(lat))>1e-7)p/cos(lat)-n else abs(z)-n*(1-e2)
        return Subpoint(lat*RAD2DEG,atan2(y,x)*RAD2DEG,h)
    }
    fun subpoint(sat:AmateurSatellite,time:Long):Subpoint? =
        parseTle(sat.tle1,sat.tle2)?.let{geodetic(it,time)}

    /** Segments stop at the date line to avoid drawing a line across the world. */
    fun groundTrack(sat:AmateurSatellite,start:Long,end:Long):List<List<Subpoint>> {
        if(end<=start || end-start>4*3600000L)return emptyList()
        val orbit=parseTle(sat.tle1,sat.tle2) ?: return emptyList()
        val segments=mutableListOf<MutableList<Subpoint>>()
        var t=start
        while(true){
            val point=geodetic(orbit,t) ?: break
            val old=segments.lastOrNull()?.lastOrNull()
            if(old==null || abs(old.lon-point.lon)>180)segments.add(mutableListOf())
            segments.last().add(point)
            if(t==end)break
            t=minOf(end,t+30000)
        }
        return segments
    }

    private fun observerEcefKm(latDeg: Double, lonDeg: Double, altKm: Double): DoubleArray {
        val lat = latDeg * DEG2RAD
        val lon = lonDeg * DEG2RAD
        val f = 1.0 / 298.257223563
        val e2 = f * (2.0 - f)
        val sinLat = sin(lat); val cosLat = cos(lat)
        val n = RE / sqrt(1.0 - e2 * sinLat * sinLat)
        val x = (n + altKm) * cosLat * cos(lon)
        val y = (n + altKm) * cosLat * sin(lon)
        val z = (n * (1.0 - e2) + altKm) * sinLat
        return doubleArrayOf(x, y, z)
    }

    private fun computeLook(el: NearEarthOrbit, ms: Long, obsLat: Double, obsLon: Double, altKm: Double = 0.05): SatelliteLookAngle? {
        val jd = unixMsToJd(ms)
        val sat = satEcefKm(el, jd) ?: return null
        val satNext = satEcefKm(el, unixMsToJd(ms + 1000L)) ?: return null
        val obs = observerEcefKm(obsLat, obsLon, altKm)

        val dx = sat[0] - obs[0]; val dy = sat[1] - obs[1]; val dz = sat[2] - obs[2]
        val range = sqrt(dx * dx + dy * dy + dz * dz)

        val dx2 = satNext[0] - obs[0]; val dy2 = satNext[1] - obs[1]; val dz2 = satNext[2] - obs[2]
        val range2 = sqrt(dx2 * dx2 + dy2 * dy2 + dz2 * dz2)
        val rangeRate = range2 - range // km/s

        val lat = obsLat * DEG2RAD; val lon = obsLon * DEG2RAD
        val sinLat = sin(lat); val cosLat = cos(lat)
        val sinLon = sin(lon); val cosLon = cos(lon)

        val east = -sinLon * dx + cosLon * dy
        val north = -sinLat * cosLon * dx - sinLat * sinLon * dy + cosLat * dz
        val up = cosLat * cosLon * dx + cosLat * sinLon * dy + sinLat * dz

        var az = atan2(east, north) * RAD2DEG
        if (az < 0) az += 360.0
        val elev = asin((up / range).coerceIn(-1.0, 1.0)) * RAD2DEG
        return SatelliteLookAngle(az, elev, range, rangeRate)
    }

    fun lookAngle(sat: AmateurSatellite, timeMs: Long, obsLat: Double, obsLon: Double, altKm: Double = 0.05): SatelliteLookAngle? {
        val el = parseTle(sat.tle1, sat.tle2) ?: return null
        return computeLook(el, timeMs, obsLat, obsLon, altKm)
    }

    fun predictPasses(
        satellites: List<AmateurSatellite>,
        obsLat: Double,
        obsLon: Double,
        hours: Int = 24,
        minElDeg: Double = 10.0,
        altKm: Double = 0.05
    ): List<SatellitePass> {
        val start = System.currentTimeMillis()
        val end = start + hours * 3_600_000L
        val passes = mutableListOf<SatellitePass>()
        val seenNorad = HashSet<Int>()

        for (sat in satellites) {
            if (!seenNorad.add(sat.noradId)) continue
            val el = parseTle(sat.tle1, sat.tle2) ?: continue
            var t = start
            while (t <= end) {
                val la = computeLook(el, t, obsLat, obsLon, altKm) ?: break
                if (la.elevationDeg >= 0.0) {
                    val pass = buildFullPass(sat, el, t, obsLat, obsLon, altKm)
                    if (pass != null) {
                        if (pass.maxElevationDeg >= minElDeg) passes.add(pass)
                        t = pass.losMs + 120_000L
                        continue
                    }
                }
                t += 30_000L
            }
        }
        return passes.sortedBy { it.aosMs }
    }

    private fun buildFullPass(
        sat: AmateurSatellite,
        el: NearEarthOrbit,
        seedMs: Long,
        obsLat: Double,
        obsLon: Double,
        altKm: Double
    ): SatellitePass? {
        var aos = seedMs
        var step = 10_000L
        while (step <= 1_800_000L) {
            val t = seedMs - step
            if ((computeLook(el, t, obsLat, obsLon, altKm)?.elevationDeg ?: return null) >= 0.0) aos = t else break
            step += 10_000L
        }
        var los = seedMs
        step = 10_000L
        while (step <= 1_800_000L) {
            val t = seedMs + step
            if ((computeLook(el, t, obsLat, obsLon, altKm)?.elevationDeg ?: return null) >= 0.0) los = t else break
            step += 10_000L
        }
        // Refine the horizon crossing between consecutive ten-second samples.
        fun horizon(above: Long, below: Long): Long {
            var high = above
            var low = below
            repeat(9) {
                val mid = (high + low) / 2
                if ((computeLook(el, mid, obsLat, obsLon, altKm)?.elevationDeg ?: -90.0) >= 0)
                    high = mid else low = mid
            }
            return high
        }
        aos = horizon(aos, aos - 10_000)
        los = horizon(los, los + 10_000)
        if (los <= aos) return null

        val pts = mutableListOf<SkyPoint>()
        var maxEl = -90.0
        var tca = aos
        var sampleT = aos
        while (sampleT <= los) {
            val la = computeLook(el, sampleT, obsLat, obsLon, altKm) ?: return null
            pts.add(SkyPoint(la.azimuthDeg, la.elevationDeg.coerceAtLeast(0.0)))
            if (la.elevationDeg > maxEl) {
                maxEl = la.elevationDeg
                tca = sampleT
            }
            if (sampleT == los) break
            sampleT = minOf(sampleT + 5000L, los)
        }
        if (pts.size < 2) return null
        return SatellitePass(
            satellite = sat,
            aosMs = aos,
            tcaMs = tca,
            losMs = los,
            maxElevationDeg = maxEl,
            aosAzimuthDeg = pts.first().azDeg,
            losAzimuthDeg = pts.last().azDeg,
            trackPoints = pts
        )
    }

    private fun download(url: String): String? {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 12_000
            setRequestProperty("User-Agent", "K10Pro-Companion/0.7.0")
        }
        return try {
            connection.inputStream.bufferedReader().use { it.readText() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: java.io.IOException) {
            null
        } finally {
            connection.disconnect()
        }
    }

    suspend fun fetchTles(noradIds: Set<Int>): Map<Int, Pair<String, String>> = withContext(Dispatchers.IO) {
        val out = mutableMapOf<Int, Pair<String, String>>()
        fun add(first: String, second: String) {
            if (first.length < 69 || second.length < 69) return
            val id = first.substring(2,7).trim().toIntOrNull() ?: return
            if (id !in noradIds) return
            for (line in listOf(first, second)) {
                val sum = line.take(68).sumOf { it.digitToIntOrNull() ?: if (it == '-') 1 else 0 }
                if (sum % 10 != line[68].digitToIntOrNull()) return
            }
            val epoch = parseTle(first, second)?.epochJd ?: return
            val old = out[id]
            if (old == null || epoch > (parseTle(old.first,old.second)?.epochJd ?: 0.0)) out[id] = first to second
        }
        val groups=mutableListOf("amateur")
        if (48274 in noradIds || 25544 in noradIds) groups.add("stations")
        if (20580 in noradIds) groups.add("tdrss")
        if (39084 in noradIds || 49260 in noradIds) groups.add("resource")
        kotlinx.coroutines.coroutineScope {
            groups.map { group -> async {
                download("https://celestrak.org/NORAD/elements/gp.php?GROUP=$group&FORMAT=tle")
            } }.forEach { task ->
                task.await()?.lineSequence()?.zipWithNext()?.forEach { (a,b) ->
                    if (a.startsWith("1 ") && b.startsWith("2 ")) add(a,b)
                }
            }
        }
        val missing=listOf(48274,20580,39084,49260,25544).filter { it in noradIds && it !in out }
        kotlinx.coroutines.coroutineScope {
            missing.map { id -> async {
                download("https://celestrak.org/NORAD/elements/gp.php?CATNR=$id&FORMAT=tle")
            } }.forEach { task ->
                task.await()?.lineSequence()?.zipWithNext()?.forEach { (a,b) ->
                    if (a.startsWith("1 ") && b.startsWith("2 ")) add(a,b)
                }
            }
        }
        val today = unixMsToJd(System.currentTimeMillis())
        if (out.size < noradIds.size || out.values.any { (a,b) ->
                today - (parseTle(a,b)?.epochJd ?: 0.0) > 2 }) {
            val json = download("https://db.satnogs.org/api/tle/?format=json")
            if (json != null) try {
                val rows = JSONArray(json)
                for (i in 0 until rows.length()) {
                    val row = rows.optJSONObject(i) ?: continue
                    if (row.optInt("norad_cat_id") in noradIds)
                        add(row.optString("tle1"), row.optString("tle2"))
                }
            } catch (_: org.json.JSONException) {
                // Keep the validated CelesTrak entries on a partial update.
            }
        }
        out
    }
}
