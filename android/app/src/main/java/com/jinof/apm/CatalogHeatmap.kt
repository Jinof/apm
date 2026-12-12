package com.jinof.apm

import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import androidx.core.database.sqlite.transaction
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal data class PreparedHeatmap(val today: LocalDate, val byEndYear: Map<Int, PhotoHeatmapYear>) {
    // An already-open wall filter keeps its exact dates as the anniversary boundary moves.
    fun refresh(selection: PhotoHeatmapSelection): PhotoHeatmapSelection? {
        val count = byEndYear.values.sumOf { model ->
            val first = maxOf(selection.startDate, model.window.start)
            val last = minOf(selection.endDate, model.window.endInclusive)
            if (first > last) 0 else {
                val base = model.gridStart.toEpochDay()
                model.dayCells.subList((first.toEpochDay() - base).toInt(), (last.toEpochDay() - base).toInt() + 1).sumOf { it.count }
            }
        }
        return selection.copy(count = count).takeIf { count > 0 }
    }
}

/** A committed change of dated catalog membership. A date correction emits a removal and an addition. */
private data class CaptureDateEvent(val capturedAt: Long, val delta: Int)

/** The writer delivers events to the daily counter in the same SQLite transaction as its catalog changes. */
internal class CatalogHeatmap {
    private var revision = -1L
    private var previousDays = emptyMap<Int, Map<LocalDate, Int>>()
    private var prepared: PreparedHeatmap? = null

    companion object {
        fun createSchema(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE IF NOT EXISTS picker_locations(uri TEXT PRIMARY KEY)")
            db.execSQL("""INSERT OR IGNORE INTO picker_locations
                SELECT uri FROM media_locations WHERE uri NOT LIKE '$MEDIA_URI'""")
            db.execSQL("CREATE TABLE IF NOT EXISTS heatmap_days(day TEXT PRIMARY KEY, count INTEGER NOT NULL CHECK(count >= 0))")
            db.execSQL("CREATE TABLE IF NOT EXISTS heatmap_state(id INTEGER PRIMARY KEY CHECK(id = 1), zone TEXT NOT NULL, revision INTEGER NOT NULL)")
            db.execSQL("INSERT OR IGNORE INTO heatmap_state VALUES(1, '', 0)")
        }
    }

    /** A null ID set denotes the full MediaStore visibility scan. */
    fun <T> track(db: SQLiteDatabase, affected: Set<String>?, write: () -> T): T {
        val zone = ZoneId.systemDefault()
        ensureZone(db, zone)
        val before = captures(db, affected)
        val result = write()
        val after = captures(db, affected)
        val events = sequence {
            for ((id, time) in before) if (after[id] != time) yield(CaptureDateEvent(time, -1))
            for ((id, time) in after) if (before[id] != time) yield(CaptureDateEvent(time, 1))
        }
        consume(db, zone, events)
        return result
    }

    private fun captures(db: SQLiteDatabase, ids: Set<String>?): Map<String, Long> = buildMap {
        fun read(batch: List<String>?) {
            val sql = "SELECT l.photo_id, l.date_taken_millis ${chosenLocations(batch)} WHERE l.date_taken_millis IS NOT NULL"
            db.rawQuery(sql, batch?.toTypedArray()).use { c ->
                while (c.moveToNext()) put(c.getString(0), c.getLong(1))
            }
        }
        if (ids == null) read(null) else ids.chunked(CATALOG_BATCH_SIZE).forEach(::read)
    }

    private fun consume(db: SQLiteDatabase, zone: ZoneId, events: Sequence<CaptureDateEvent>) {
        val changes = mutableMapOf<LocalDate, Int>()
        for (event in events) {
            val day = Instant.ofEpochMilli(event.capturedAt).atZone(zone).toLocalDate()
            changes[day] = changes.getOrDefault(day, 0) + event.delta
        }
        val net = changes.filterValues { it != 0 }
        if (net.isEmpty()) return
        for ((day, delta) in net) {
            val key = day.toString()
            db.execSQL("INSERT OR IGNORE INTO heatmap_days VALUES(?, 0)", arrayOf(key))
            db.execSQL("UPDATE heatmap_days SET count = count + ? WHERE day = ?", arrayOf(delta, key))
            if (delta < 0) db.delete("heatmap_days", "day = ? AND count = 0", arrayOf(key))
        }
        db.execSQL("UPDATE heatmap_state SET revision = revision + 1 WHERE id = 1")
    }

    private fun ensureZone(db: SQLiteDatabase, zone: ZoneId) {
        val stored = DatabaseUtils.stringForQuery(db, "SELECT zone FROM heatmap_state WHERE id = 1", null)
        if (stored == zone.id) return
        db.delete("heatmap_days", null, null)
        consume(db, zone, captures(db, null).values.asSequence().map { CaptureDateEvent(it, 1) })
        db.execSQL("UPDATE heatmap_state SET zone = ?, revision = revision + 1 WHERE id = 1", arrayOf(zone.id))
    }

    /** Called on the catalog worker. Page entry only reads this immutable result. */
    fun prepare(db: SQLiteDatabase, zone: ZoneId, today: LocalDate): PreparedHeatmap {
        val days = mutableMapOf<Int, MutableMap<LocalDate, Int>>()
        val currentRevision = db.transaction(exclusive = false) {
            ensureZone(this, zone)
            val current = DatabaseUtils.longForQuery(this, "SELECT revision FROM heatmap_state WHERE id = 1", null)
            if (current == revision && prepared?.today == today) return@transaction null
            rawQuery("SELECT day, count FROM heatmap_days", null).use { c ->
                while (c.moveToNext()) {
                    val date = LocalDate.parse(c.getString(0))
                    if (date <= today) days.getOrPut(heatmapEndYear(today, date)) { mutableMapOf() }[date] = c.getInt(1)
                }
            }
            current
        } ?: return checkNotNull(prepared)
        val years = (days.keys + today.year).associateWith { year ->
            val window = heatmapWindow(today, year)
            val counts = days[year].orEmpty()
            prepared?.byEndYear?.get(year)?.takeIf { it.window == window && previousDays[year].orEmpty() == counts }
                ?: PhotoWallOrganizer.heatmap(window, counts)
        }
        previousDays = days
        revision = currentRevision
        return PreparedHeatmap(today, years).also { prepared = it }
    }
}
