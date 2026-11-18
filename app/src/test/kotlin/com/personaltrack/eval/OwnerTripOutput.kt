package com.personaltrack.eval

import com.personaltrack.core.Geo
import com.personaltrack.core.MAX_MOVING_GAP_MILLIS
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.map.TrackRenderer
import com.personaltrack.stats.smoothing.HoleChords
import com.personaltrack.stats.smoothing.SmoothedTotals
import com.personaltrack.stats.smoothing.SmoothedTrack
import java.io.File
import java.util.IdentityHashMap

/** CSV writers of [OwnerTripReplay]; an empty field is a null value. */
internal object OwnerTripOutput {
    private fun Any?.cell(): String = this?.toString() ?: ""

    private fun Boolean.bit(): String = if (this) "1" else "0"

    /** The GPX as parsed, plus the walks the positions show ([com.personaltrack.stats.smoothing.PositionWalks]) and the
     *  placeholder bearings ([com.personaltrack.stats.smoothing.FakeBearing]), for the criterion's references. */
    fun writeInput(
        file: File,
        points: List<TrackPointEntity>,
        walks: BooleanArray,
        fakeBearing: BooleanArray,
    ) = file.printWriter().use { w ->
        w.println("ts_ms,segment,lat,lon,alt,accuracy_m,speed_mps,speed_acc,bearing,vacc_m,provider,position_walk,fake_bearing")
        points.forEachIndexed { i, p ->
            w.println(
                "${p.ts},${p.segment},${p.lat},${p.lon},${p.altitude.cell()},${p.accuracyMeters.cell()},${p.speedMps.cell()}," +
                    "${p.speedAccuracyMps.cell()},${p.bearingDeg.cell()},${p.verticalAccuracyMeters.cell()},${p.provider.cell()}," +
                    "${walks[i].bit()},${fakeBearing[i].bit()}",
            )
        }
    }

    fun writeSmoothed(
        file: File,
        points: List<TrackPointEntity>,
        presented: List<TrackPointEntity>,
        track: SmoothedTrack,
    ) = file.printWriter().use { w ->
        w.println("ts_ms,segment,lat,lon,accuracy_m,speed_mps,s_lat,s_lon,s_heading,s_speed,weight,long_still")
        points.indices.forEach { i ->
            val p = points[i]
            w.println(
                "${p.ts},${p.segment},${p.lat},${p.lon},${p.accuracyMeters.cell()},${p.speedMps.cell()},${presented[i].lat}," +
                    "${presented[i].lon},${presented[i].bearingDeg.cell()},${track.speedMps[i]},${track.positionWeight[i]}," +
                    track.longStillStep[i].bit(),
            )
        }
    }

    /** Per stored pair, what [SmoothedTotals.of] credits: drawn distance, counted distance, moving time, why it rests. */
    fun writePairs(
        file: File,
        points: List<TrackPointEntity>,
        track: SmoothedTrack,
        stopped: BooleanArray,
    ) = file.printWriter().use { w ->
        val resting = SmoothedTotals.restingPairs(points, track)
        val dopplerKnown = SmoothedTotals.carriesDoppler(points)
        val holes = HoleChords.contexts(points)
        w.println("ts_ms,dt_ms,pair_m,counted_m,moving_ms,resting,short_stop,hole_chord")
        for (i in 1 until points.size) {
            val start = SmoothedTotals.End(track.lat[i - 1], track.lon[i - 1], track.headingDeg(i - 1), track.speedMps[i - 1])
            val end = SmoothedTotals.End(track.lat[i], track.lon[i], track.headingDeg(i), track.speedMps[i])
            val pair =
                SmoothedTotals.pairDistanceMeters(
                    points[i - 1],
                    start.lat,
                    start.lon,
                    start.heading,
                    points[i],
                    end.lat,
                    end.lon,
                    end.heading,
                )
            val counted = SmoothedTotals.pairTotals(points, i, holes::get, start, end, resting[i], stopped[i], dopplerKnown)
            val dt = points[i].ts - points[i - 1].ts
            val crossed = points[i].segment != points[i - 1].segment && dt > MAX_MOVING_GAP_MILLIS && counted.distanceMeters > 0.0
            val hole = crossed || (holes[i - 1].frozen && counted.movingTimeMillis > dt)
            w.println(
                "${points[i].ts},${points[i].ts - points[i - 1].ts},$pair,${counted.distanceMeters},${counted.movingTimeMillis}," +
                    "${(resting[i] || holes[i].frozen).bit()},${stopped[i].bit()},${hole.bit()}",
            )
        }
    }

    /** The recorder's stored points with their drawn (presented) position. */
    fun writeStored(
        file: File,
        stored: List<TrackPointEntity>,
        presented: List<TrackPointEntity>,
    ) = file.printWriter().use { w ->
        w.println("ts_ms,segment,lat,lon,accuracy_m,speed_mps,s_lat,s_lon")
        stored.forEachIndexed { i, p ->
            w.println(
                "${p.ts},${p.segment},${p.lat},${p.lon},${p.accuracyMeters.cell()},${p.speedMps.cell()}," +
                    "${presented[i].lat},${presented[i].lon}",
            )
        }
    }

    /** A drawn line's vertices; `inserted` marks a vertex that is not one of [points] (a curve vertex). */
    fun writeLine(
        file: File,
        points: List<TrackRenderer.TrackPoint>,
        line: List<TrackRenderer.TrackPoint>,
    ) = file.printWriter().use { w ->
        val originals = IdentityHashMap<TrackRenderer.TrackPoint, Boolean>()
        points.forEach { originals[it] = true }
        w.println("ts_ms,segment,lat,lon,inserted")
        line.forEach { v -> w.println("${v.ts.cell()},${v.segment},${v.lat},${v.lon},${(!originals.containsKey(v)).bit()}") }
    }

    /** Live totals over time: rows of (ts, distance m, moving ms). */
    fun writeLive(
        file: File,
        rows: List<LongArray>,
    ) = file.printWriter().use { w ->
        w.println("ts_ms,live_distance_m,live_moving_ms")
        rows.forEach { w.println(it.joinToString(",")) }
    }

    /** One row per segment of each named point list: span, net and path length, Doppler readings. */
    fun writeSegments(
        file: File,
        lists: Map<String, List<TrackPointEntity>>,
    ) = file.printWriter().use { w ->
        w.println("path,segment,points,t0_ms,t1_ms,net_m,path_m,moving_readings,null_speeds,max_speed_mps")
        lists.forEach { (name, points) ->
            var from = 0
            while (from < points.size) {
                var to = from
                while (to + 1 < points.size && points[to + 1].segment == points[from].segment) to++
                val seg = points.subList(from, to + 1)
                val path = (1 until seg.size).sumOf { Geo.haversineMeters(seg[it - 1].lat, seg[it - 1].lon, seg[it].lat, seg[it].lon) }
                val net = Geo.haversineMeters(seg.first().lat, seg.first().lon, seg.last().lat, seg.last().lon)
                w.println(
                    "$name,${seg.first().segment},${seg.size},${seg.first().ts},${seg.last().ts},$net,$path," +
                        "${seg.count { (it.speedMps ?: 0f) >= 0.5f }},${seg.count { it.speedMps == null }}," +
                        seg.mapNotNull { it.speedMps }.maxOrNull().cell(),
                )
                from = to + 1
            }
        }
    }
}
