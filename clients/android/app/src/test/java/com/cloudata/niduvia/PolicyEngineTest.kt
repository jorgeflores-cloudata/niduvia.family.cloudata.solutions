package com.cloudata.niduvia

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class PolicyEngineTest {
    @Test fun overnightBedtimeUsesFamilyTimezone() {
        val p=Policy(timezone="America/Lima",bedtimeStart="21:00",bedtimeEnd="07:00")
        assertTrue(PolicyEngine.bedtime(p,Instant.parse("2026-11-30T03:00:00Z")))
        assertTrue(PolicyEngine.bedtime(p,Instant.parse("2026-11-30T11:59:59Z")))
        assertFalse(PolicyEngine.bedtime(p,Instant.parse("2026-11-30T12:00:00Z")))
    }
    @Test fun equalTimesDisableSchedule() {
        val p=Policy(bedtimeStart="00:00",bedtimeEnd="00:00")
        assertFalse(PolicyEngine.bedtime(p,Instant.parse("2026-11-30T03:00:00Z")))
    }
    @Test fun allowlistWinsButDoesNotAllowSiblingDomain() {
        val p=Policy(blockedDomains=setOf("example.com"),allowedDomains=setOf("school.example.com"))
        assertFalse(PolicyEngine.domainBlocked(p,"school.example.com"))
        assertFalse(PolicyEngine.domainBlocked(p,"www.school.example.com"))
        assertTrue(PolicyEngine.domainBlocked(p,"games.example.com"))
        assertFalse(PolicyEngine.domainBlocked(p,"notexample.com"))
    }
    @Test fun appAndDailyBudgetsApplyAtBoundaryAndHonorBonus() {
        val now=Instant.parse("2026-11-30T18:00:00Z")
        val p=Policy(dailyLimitMinutes=60,appLimits=mapOf("game" to 10))
        assertNull(PolicyEngine.blockedReason(p,"game",3599,599,0,now))
        assertNotNull(PolicyEngine.blockedReason(p,"game",3599,600,0,now))
        assertNotNull(PolicyEngine.blockedReason(p,"reader",3600,0,0,now))
        assertNull(PolicyEngine.blockedReason(p,"reader",3600,0,15,now))
    }
    @Test fun pauseAndExplicitAppBlockAreIndependentOfBudget() {
        val now=Instant.parse("2026-11-30T18:00:00Z")
        assertNotNull(PolicyEngine.blockedReason(Policy(paused=true),"reader",0,0,15,now))
        assertNotNull(PolicyEngine.blockedReason(Policy(blockedApps=setOf("game")),"game",0,0,15,now))
    }
}
