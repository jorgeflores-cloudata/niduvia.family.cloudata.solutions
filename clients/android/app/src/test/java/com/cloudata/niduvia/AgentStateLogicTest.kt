package com.cloudata.niduvia

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class AgentStateLogicTest {
    private val at=Instant.parse("2026-11-30T18:00:00Z")
    private val zone=ZoneId.of("America/Lima")
    private val policy=Policy()
    private fun state()=JSONObject().put("usage_day","2026-11-30").put("daily_used",0).put("app_used",JSONObject()).put("events",JSONArray())
    private fun event(id:String,type:String="usage",seconds:Int=10,time:Instant=at)=JSONObject().put("event_id",id).put("type",type).put("duration_seconds",seconds).put("app_name","reader").put("occurred_at",time.toString())
    @Test fun continuousForegroundStillCountsAfterFifteenSeconds() {
        val tracker=ForegroundUsageTracker(); var seconds=0L
        tracker.sample(0,at,"reader",zone)
        for(i in 1..45) seconds+=tracker.sample(i*1000L,at.plusSeconds(i.toLong()),"reader",zone).sumOf { it.seconds }
        assertEquals(45L,seconds)
    }
    @Test fun subsecondSchedulingDriftIsPreserved() {
        val tracker=ForegroundUsageTracker(); var seconds=0L
        tracker.sample(0,at,"reader",zone)
        for(i in 1..20) seconds+=tracker.sample(i*1050L,at.plusMillis(i*1050L),"reader",zone).sumOf { it.seconds }
        assertEquals(21L,seconds)
    }
    @Test fun appSwitchCountsPreviousIntervalAndDoesNotChargeUnobservedSleep() {
        val tracker=ForegroundUsageTracker(); tracker.sample(0,at,"reader",zone)
        assertEquals("reader",tracker.sample(1000,at.plusSeconds(1),"game",zone).single().app)
        assertTrue(tracker.sample(60_000,at.plusSeconds(60),null,zone).isEmpty())
        assertTrue(tracker.sample(61_000,at.plusSeconds(61),"game",zone).isEmpty())
    }
    @Test fun usageSplitsAcrossMidnightWithEndTimestamps() {
        val tracker=ForegroundUsageTracker(); val start=Instant.parse("2026-12-01T04:59:58Z")
        tracker.sample(0,start,"reader",zone)
        val slices=tracker.sample(4000,start.plusSeconds(4),null,zone)
        assertEquals(listOf(2L,2L),slices.map { it.seconds })
        assertEquals(listOf("2026-11-30","2026-12-01"),slices.map { PolicyEngine.day(policy,it.at.minusNanos(1)) })
        val s=state(); AgentStateLogic.recordUsage(s,slices,"2026-12-01",policy); AgentStateLogic.flushUsage(s)
        assertEquals(2L,s.getLong("daily_used"))
        val events=s.getJSONArray("events")
        assertEquals(2,events.length()); assertEquals("2026-12-01T05:00:00Z",events.getJSONObject(0).getString("occurred_at"))
    }
    @Test fun countersAndPendingBufferSurviveAStateRoundTripTogether() {
        val s=state()
        AgentStateLogic.recordUsage(s,listOf(UsageSlice("reader",12,at)),"2026-11-30",policy)
        val restored=JSONObject(s.toString())
        assertEquals(12L,restored.getLong("daily_used")); assertEquals(12L,restored.getJSONObject("usage_buffer").getLong("duration_seconds"))
        AgentStateLogic.flushUsage(restored)
        assertEquals(12L,restored.getJSONArray("events").getJSONObject(0).getLong("duration_seconds")); assertFalse(restored.has("usage_buffer"))
    }
    @Test fun thirtySecondsAreFinalizedOnceWithTheLatestEndTimestamp() {
        val s=state()
        for(i in 1..30) AgentStateLogic.recordUsage(s,listOf(UsageSlice("reader",1,at.plusSeconds(i.toLong()))),"2026-11-30",policy)
        assertEquals(30L,s.getLong("daily_used")); assertEquals(1,s.getJSONArray("events").length())
        assertEquals(at.plusSeconds(30).toString(),s.getJSONArray("events").getJSONObject(0).getString("occurred_at"))
        AgentStateLogic.flushUsage(s); assertEquals(1,s.getJSONArray("events").length())
    }
    @Test fun reconciliationAddsOnlyUnsentUsageAndIsIdempotent() {
        val s=state().put("daily_used",120)
        s.put("app_used",JSONObject().put("reader",120)).put("events",JSONArray().put(event("pending")))
        s.put("usage_buffer",JSONObject().put("app_name","reader").put("duration_seconds",10).put("occurred_at",at.toString()))
        val server=JSONObject().put("usage_today_seconds",100).put("app_usage_today_seconds",JSONObject().put("reader",100))
        repeat(2) { AgentStateLogic.reconcileUsage(s,server,policy,at) }
        assertEquals(120L,s.getLong("daily_used")); assertEquals(120L,s.getJSONObject("app_used").getLong("reader"))
    }
    @Test fun rolloverRetainsUnsentCurrentDayUsageWithoutCarryingYesterday() {
        val s=state().put("daily_used",500).put("events",JSONArray().put(event("old",time=at)).put(event("new",seconds=7,time=Instant.parse("2026-12-01T15:00:00Z"))))
        AgentStateLogic.reconcileUsage(s,JSONObject().put("usage_today_seconds",8),policy,Instant.parse("2026-12-01T18:00:00Z"))
        assertEquals(15L,s.getLong("daily_used")); assertEquals("2026-12-01",s.getString("usage_day"))
    }
    @Test fun incompleteAcknowledgmentNeverDropsEvents() {
        val submitted=JSONArray().put(event("a")).put(event("b")); val s=state().put("events",submitted)
        assertFalse(AgentStateLogic.acknowledge(s,submitted,JSONObject().put("accepted",1).put("duplicates",0)))
        assertEquals(2,s.getJSONArray("events").length())
    }
    @Test fun retriesDuplicatesAndConcurrentNewEventsAreHandledExactlyOnce() {
        val batch=JSONArray().put(event("a")).put(event("b"))
        val s=state().put("events",JSONArray(batch.toString()).put(event("new")))
        assertTrue(AgentStateLogic.acknowledge(s,batch,JSONObject().put("accepted",1).put("duplicates",1)))
        assertEquals("new",s.getJSONArray("events").getJSONObject(0).getString("event_id"))
    }
    @Test fun withdrawingLocationConsentPurgesQueuedLocationsOnly() {
        val s=state().put("events",JSONArray().put(event("loc","location")).put(event("use")))
        AgentStateLogic.pruneEvents(s,at,false)
        assertEquals(1,s.getJSONArray("events").length()); assertEquals("use",s.getJSONArray("events").getJSONObject(0).getString("event_id"))
    }
    @Test fun expiredAndFutureEventsCannotPoisonUploadQueue() {
        val s=state().put("events",JSONArray().put(event("old",time=at.minusSeconds(31L*86400))).put(event("future",time=at.plusSeconds(301))).put(event("valid")))
        AgentStateLogic.pruneEvents(s,at,true)
        assertEquals(1,s.getJSONArray("events").length()); assertTrue(s.getBoolean("queue_overflow"))
    }
    @Test fun oldSessionResponseCannotChangeReenrolledDevice() {
        val s=state().put("token","new").put("policy","new-policy")
        assertFalse(AgentStateLogic.updateSession(s,"old") { it.put("policy","old-policy") })
        assertEquals("new-policy",s.getString("policy"))
        assertTrue(AgentStateLogic.updateSession(s,"new") { it.put("policy","fresh") })
        s.put("revoked",true); assertFalse(AgentStateLogic.updateSession(s,"new") { it.put("policy","bad") })
    }
    @Test fun monotonicClockIgnoresWallChangesButInvalidatesOnReboot() {
        val tampered=at.plusSeconds(86400)
        assertEquals(at.plusSeconds(5),ReliableClock.now(tampered,6000,4,at.toEpochMilli(),1000,4))
        assertEquals(tampered,ReliableClock.now(tampered,6000,5,at.toEpochMilli(),1000,4))
    }
    @Test fun absoluteBonusExpiryUsesInstantAndExcludesBoundary() {
        val s=state().put("bonus_minutes",99).put("bonus_grants",JSONArray()
            .put(JSONObject().put("minutes",15).put("expires_at",at.toString()))
            .put(JSONObject().put("minutes",20).put("expires_at",at.plusSeconds(1).toString())))
        assertEquals(20,AgentStateLogic.activeBonusMinutes(s,at))
        assertEquals(0,AgentStateLogic.activeBonusMinutes(s,at.plusSeconds(1)))
    }
    @Test fun emptyGrantListOverridesLegacyBonus() {
        assertEquals(0,AgentStateLogic.activeBonusMinutes(state().put("bonus_minutes",100).put("bonus_grants",JSONArray()),at))
        assertEquals(12,AgentStateLogic.activeBonusMinutes(state().put("bonus_minutes",12),at))
    }
    @Test fun timezoneRolloverDoesNotExtendAbsoluteGrant() {
        val expiry=at.plusSeconds(3600)
        val s=state(); val result=JSONObject().put("bonus_minutes",10).put("bonus_grants",JSONArray().put(JSONObject().put("minutes",10).put("expires_at",expiry.toString())))
        AgentStateLogic.reconcileUsage(s,result,policy.copy(timezone="Pacific/Kiritimati"),at)
        assertEquals(10,AgentStateLogic.activeBonusMinutes(s,at))
        AgentStateLogic.recordUsage(s,emptyList(),"2026-12-02",policy)
        assertEquals(0,AgentStateLogic.activeBonusMinutes(s,expiry))
    }
    @Test fun newServerWithoutGrantsUsesExplicitLegacyFallback() {
        val s=state().put("bonus_grants",JSONArray())
        AgentStateLogic.reconcileUsage(s,JSONObject().put("bonus_minutes",7),policy,at)
        assertFalse(s.has("bonus_grants")); assertEquals(7,AgentStateLogic.activeBonusMinutes(s,at))
    }
    @Test fun sosIsIncludedInNextBatchDespiteOrdinaryBacklog() {
        val events=JSONArray(); for(i in 1..150)events.put(event("usage$i")); events.put(event("urgent","sos"))
        val batch=AgentStateLogic.pendingBatch(state().put("events",events))
        assertEquals(100,batch.length()); assertEquals("urgent",batch.getJSONObject(0).getString("event_id")); assertEquals("usage1",batch.getJSONObject(1).getString("event_id"))
    }
}
