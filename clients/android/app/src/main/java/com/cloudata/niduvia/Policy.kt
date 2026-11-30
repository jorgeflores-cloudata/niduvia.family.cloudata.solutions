package com.cloudata.niduvia

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.net.IDN

data class Policy(
    val version: Int = 0,
    val timezone: String = "America/Lima",
    val dailyLimitMinutes: Int = 120,
    val bedtimeStart: String = "21:00",
    val bedtimeEnd: String = "07:00",
    val blockedApps: Set<String> = emptySet(),
    val appLimits: Map<String, Int> = emptyMap(),
    val blockedDomains: Set<String> = emptySet(),
    val allowedDomains: Set<String> = emptySet(),
    val effectiveBlockedDomains: Set<String> = emptySet(),
    val paused: Boolean = false,
    val safeSearch: Boolean = true,
    val locationEnabled: Boolean = false
)

object PolicyEngine {
    fun zone(policy: Policy): ZoneId = try { ZoneId.of(policy.timezone) } catch (_: Exception) { ZoneId.of("America/Lima") }
    fun day(policy: Policy, instant: Instant): String = instant.atZone(zone(policy)).toLocalDate().toString()
    fun bedtime(policy: Policy, instant: Instant): Boolean {
        val start = try { LocalTime.parse(policy.bedtimeStart) } catch (_: Exception) { return false }
        val end = try { LocalTime.parse(policy.bedtimeEnd) } catch (_: Exception) { return false }
        if (start == end) return false
        val time = instant.atZone(zone(policy)).toLocalTime()
        return if (start < end) time >= start && time < end else time >= start || time < end
    }
    fun blockedReason(policy: Policy, app: String, totalSeconds: Long, appSeconds: Long, bonusMinutes: Int, instant: Instant): String? = when {
        policy.paused -> "Tu familia ha pausado el uso del dispositivo."
        bedtime(policy, instant) -> "Es hora de descansar. Tu horario volverá a abrirse después del descanso."
        totalSeconds >= (policy.dailyLimitMinutes.toLong() + bonusMinutes).coerceAtLeast(0) * 60 -> "Usaste el tiempo disponible de hoy."
        app in policy.blockedApps -> "Tu familia ha restringido esta aplicación."
        policy.appLimits[app]?.let { appSeconds >= it.toLong() * 60 } == true -> "Alcanzaste el límite de hoy para esta aplicación."
        else -> null
    }
    fun normalizedHost(host: String): String = try { IDN.toASCII(host.trim().trimEnd('.').lowercase()) } catch (_: Exception) { "" }
    fun matches(host: String, rule: String): Boolean {
        val h = normalizedHost(host)
        val r = normalizedHost(rule.removePrefix("*."))
        return h.isNotEmpty() && r.isNotEmpty() && (h == r || h.endsWith(".$r"))
    }
    fun domainBlocked(policy: Policy, host: String): Boolean {
        if (policy.allowedDomains.any { matches(host, it) }) return false
        return (policy.blockedDomains + policy.effectiveBlockedDomains).any { matches(host, it) }
    }
}
