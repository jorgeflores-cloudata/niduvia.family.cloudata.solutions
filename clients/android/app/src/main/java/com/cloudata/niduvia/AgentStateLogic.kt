package com.cloudata.niduvia

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

data class UsageSlice(val app: String, val seconds: Long, val at: Instant)

/** Measures the preceding observed foreground interval, using elapsed time, not a mutable wall clock. */
class ForegroundUsageTracker {
    private data class Sample(val elapsed: Long, val at: Instant, val app: String?, val zone: ZoneId)
    private var previous: Sample? = null
    private val fractions = mutableMapOf<Pair<String, String>, Long>()
    fun sample(elapsed: Long, at: Instant, app: String?, zone: ZoneId): List<UsageSlice> {
        val old = previous
        previous = Sample(elapsed, at, app, zone)
        if (old?.app == null) return emptyList()
        val delta = elapsed - old.elapsed
        if (delta !in 1..5000) return emptyList() // A suspended observer cannot infer foreground use.
        val result = mutableListOf<UsageSlice>()
        var cursor = old.at
        var left = delta
        while (left > 0) {
            val date = cursor.atZone(old.zone).toLocalDate()
            val nextDay = date.plusDays(1).atStartOfDay(old.zone).toInstant()
            val chunk = minOf(left, java.time.Duration.between(cursor, nextDay).toMillis().coerceAtLeast(1))
            val key = old.app to date.toString()
            val millis = (fractions[key] ?: 0) + chunk
            val whole = millis / 1000
            fractions[key] = millis % 1000
            if (whole > 0) result.add(UsageSlice(old.app, whole, cursor.plusMillis(chunk)))
            cursor = cursor.plusMillis(chunk); left -= chunk
        }
        if (fractions.size > 100) fractions.keys.removeAll { it.second < at.atZone(zone).toLocalDate().minusDays(1).toString() }
        return result
    }
    fun disallowCurrent() { previous = previous?.copy(app = null) }
    fun reset() { previous = null; fractions.clear() }
}

object ReliableClock {
    fun now(wall: Instant, elapsed: Long, boot: Int, anchorEpoch: Long?, anchorElapsed: Long?, anchorBoot: Int): Instant {
        if (anchorEpoch == null || anchorElapsed == null || boot < 0 || boot != anchorBoot || elapsed < anchorElapsed) return wall
        return Instant.ofEpochMilli(anchorEpoch).plusMillis(elapsed - anchorElapsed)
    }
}

/** Mutates a single encrypted-state transaction; the buffer is never uploaded before it is finalized. */
object AgentStateLogic {
    private const val MAX_EVENTS = 5000
    fun updateSession(state:JSONObject,token:String,update:(JSONObject)->Unit):Boolean {
        if(token.isEmpty() || state.optString("token")!=token || state.optBoolean("revoked")) return false
        update(state); return true
    }
    fun appendEvent(state: JSONObject, event: JSONObject) {
        val events = state.optJSONArray("events") ?: JSONArray()
        if (events.length() >= MAX_EVENTS) {
            val ordinary=(0 until events.length()).firstOrNull { events.getJSONObject(it).optString("type")!="sos" } ?: 0
            events.remove(ordinary); state.put("queue_overflow", true); state.put("discarded_events", state.optInt("discarded_events") + 1)
        }
        events.put(event); state.put("events", events)
    }
    fun pendingBatch(state:JSONObject,limit:Int=100):JSONArray {
        val all=state.optJSONArray("events") ?: JSONArray(); val result=JSONArray()
        val indices=(0 until all.length()).sortedBy { if(all.getJSONObject(it).optString("type")=="sos") 0 else 1 }
        indices.take(limit).forEach { result.put(all.getJSONObject(it)) }; return result
    }
    fun activeBonusMinutes(state:JSONObject,now:Instant):Int {
        if(!state.has("bonus_grants")) return state.optInt("bonus_minutes").coerceAtLeast(0)
        val grants=state.optJSONArray("bonus_grants") ?: return 0
        var total=0L
        for(i in 0 until grants.length()) {
            val grant=grants.optJSONObject(i) ?: continue
            val expiry=try { Instant.parse(grant.optString("expires_at")) } catch(_:Exception) { continue }
            if(now<expiry) total+=grant.optInt("minutes").coerceAtLeast(0)
        }
        return total.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
    fun flushUsage(state: JSONObject) {
        val b = state.optJSONObject("usage_buffer") ?: return
        val seconds = b.optLong("duration_seconds")
        if (seconds > 0) appendEvent(state, JSONObject().put("event_id", UUID.randomUUID().toString()).put("type", "usage")
            .put("occurred_at", b.getString("occurred_at")).put("app_name", b.getString("app_name")).put("duration_seconds", seconds))
        state.remove("usage_buffer")
    }
    fun recordUsage(state: JSONObject, slices: List<UsageSlice>, today: String, policy: Policy) {
        for (slice in slices) {
            if (slice.seconds <= 0) continue
            val day = PolicyEngine.day(policy, slice.at.minusNanos(1))
            val oldDay = state.optString("usage_day")
            if (oldDay.isEmpty() || day > oldDay) {
                flushUsage(state)
                state.put("usage_day", day).put("daily_used", 0).put("app_used", JSONObject()).put("bonus_minutes", 0)
            }
            if (day == state.optString("usage_day")) {
                state.put("daily_used", state.optLong("daily_used") + slice.seconds)
                val apps = state.optJSONObject("app_used") ?: JSONObject()
                apps.put(slice.app, apps.optLong(slice.app) + slice.seconds); state.put("app_used", apps)
            }
            var buffer = state.optJSONObject("usage_buffer")
            if (buffer != null && (buffer.optString("app_name") != slice.app || buffer.optString("day") != day || buffer.optLong("duration_seconds") + slice.seconds > 300)) {
                flushUsage(state); buffer = null
            }
            if (buffer == null) buffer = JSONObject().put("app_name", slice.app).put("day", day).put("occurred_at", slice.at.toString()).put("duration_seconds", 0)
            buffer.put("duration_seconds", buffer.optLong("duration_seconds") + slice.seconds)
            buffer.put("occurred_at",slice.at.toString()) // API timestamp is the END of the measured interval.
            state.put("usage_buffer", buffer)
            if (buffer.optLong("duration_seconds") >= 30) flushUsage(state)
        }
        if (today > state.optString("usage_day")) {
            flushUsage(state)
            state.put("usage_day", today).put("daily_used", 0).put("app_used", JSONObject()).put("bonus_minutes", 0)
        }
    }
    fun pruneEvents(state: JSONObject, now: Instant, locationAllowed: Boolean) {
        val all = state.optJSONArray("events") ?: JSONArray(); val kept = JSONArray()
        for (i in 0 until all.length()) {
            val event = all.getJSONObject(i)
            val at = try { Instant.parse(event.optString("occurred_at")) } catch (_: Exception) { Instant.EPOCH }
            val expired = at.isBefore(now.minusSeconds(30L * 86400)) || at.isAfter(now.plusSeconds(300))
            if (expired || (!locationAllowed && event.optString("type") == "location")) {
                state.put("discarded_events", state.optInt("discarded_events") + 1)
                if (expired) state.put("queue_overflow", true)
            } else kept.put(event)
        }
        state.put("events", kept)
    }
    fun acknowledge(state: JSONObject, submitted: JSONArray, result: JSONObject): Boolean {
        val rejected = result.optJSONArray("rejected")?.length() ?: 0
        if (result.optInt("accepted", -1) + result.optInt("duplicates", -1) + rejected != submitted.length()) return false
        val ids = (0 until submitted.length()).map { submitted.getJSONObject(it).getString("event_id") }.toSet()
        val all = state.optJSONArray("events") ?: JSONArray(); val rest = JSONArray()
        for (i in 0 until all.length()) if (all.getJSONObject(i).optString("event_id") !in ids) rest.put(all.getJSONObject(i))
        state.put("events", rest).put("discarded_events", state.optInt("discarded_events") + rejected)
        return true
    }
    fun reconcileUsage(state: JSONObject, result: JSONObject, policy: Policy, now: Instant) {
        val day = PolicyEngine.day(policy, now)
        val pending = mutableMapOf<String, Long>()
        val all = state.optJSONArray("events") ?: JSONArray()
        val items = (0 until all.length()).map { all.getJSONObject(it) } + listOfNotNull(state.optJSONObject("usage_buffer")?.let { JSONObject(it.toString()).put("type", "usage") })
        for (event in items) {
            val at = try { Instant.parse(event.optString("occurred_at")) } catch (_: Exception) { continue }
            if (event.optString("type") == "usage" && PolicyEngine.day(policy, at.minusNanos(1)) == day) {
                val app = event.optString("app_name"); pending[app] = (pending[app] ?: 0) + event.optLong("duration_seconds")
            }
        }
        val sameDay = state.optString("usage_day") == day
        val local = if (sameDay) state.optJSONObject("app_used") ?: JSONObject() else JSONObject()
        val remote = result.optJSONObject("app_usage_today_seconds") ?: JSONObject()
        for (key in remote.keys().asSequence().toSet() + pending.keys) local.put(key, maxOf(local.optLong(key), remote.optLong(key) + (pending[key] ?: 0)))
        val total = maxOf(if (sameDay) state.optLong("daily_used") else 0, result.optLong("usage_today_seconds") + pending.values.sum())
        state.put("usage_day", day).put("daily_used", total).put("app_used", local).put("bonus_minutes", result.optInt("bonus_minutes"))
        if(result.has("bonus_grants")) state.put("bonus_grants",result.optJSONArray("bonus_grants") ?: JSONArray()) else state.remove("bonus_grants")
    }
}
