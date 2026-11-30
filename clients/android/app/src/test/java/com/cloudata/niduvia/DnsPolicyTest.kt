package com.cloudata.niduvia

import org.junit.Assert.*
import org.junit.Test

class DnsPolicyTest {
    private fun query(name:String,type:Int=1):DnsPacket.Query {
        val dns=DnsPacket.makeQuery(name,42)
        dns[dns.size-4]=(type ushr 8).toByte(); dns[dns.size-3]=type.toByte()
        return DnsPacket.Query(ByteArray(0),dns,name,type,dns.size)
    }
    @Test fun controlServerAndAllowedSubdomainRemainReachable() {
        val p=Policy(blockedDomains=setOf("cloudata.solutions","example.com"),allowedDomains=setOf("school.example.com"))
        assertFalse(DnsPolicy.blocked(p,"family.cloudata.solutions","family.cloudata.solutions"))
        assertFalse(DnsPolicy.blocked(p,"www.school.example.com","family.cloudata.solutions"))
        assertTrue(DnsPolicy.blocked(p,"games.example.com","family.cloudata.solutions"))
    }
    @Test fun allSearchResourceTypesUseRestrictedResolutionNotHttpsHints() {
        val p=Policy(safeSearch=true)
        assertEquals("forcesafesearch.google.com",DnsPolicy.redirect(p,"www.google.com","family.cloudata.solutions"))
        assertEquals("strict.bing.com",DnsPolicy.redirect(p,"www.bing.com","family.cloudata.solutions"))
        for(type in listOf(5,28,64,65)) {
            val q=query("www.google.com",type)
            val response=DnsPacket.addressAnswer(q,byteArrayOf(1,2,3,4))
            assertEquals(0,response[6].toInt()); assertEquals(0,response[7].toInt())
            assertEquals(q.questionEnd,response.size)
        }
        assertNull(DnsPolicy.redirect(p.copy(safeSearch=false),"www.google.com","family.cloudata.solutions"))
    }
    @Test fun dnsReplyMustMatchIdQuestionTypeAndResponseFlag() {
        val q=query("example.com")
        val response=DnsPacket.error(q,0)
        assertTrue(DnsPacket.responseMatches(q.dns,response))
        val wrongId=response.copyOf().also { it[1]=0 }
        assertFalse(DnsPacket.responseMatches(q.dns,wrongId))
        assertFalse(DnsPacket.responseMatches(q.dns,q.dns))
        assertFalse(DnsPacket.responseMatches(q.dns,DnsPacket.error(query("other.example"),0)))
        assertFalse(DnsPacket.responseMatches(q.dns,DnsPacket.error(query("example.com",28),0)))
    }
    @Test fun upstreamQuestionCaseIsComparedCaseInsensitively() {
        val q=query("Example.COM")
        val response=DnsPacket.error(q,0)
        for(i in 12 until response.size-4) if(response[i].toInt() in 65..90) response[i]=(response[i]+32).toByte()
        assertTrue(DnsPacket.responseMatches(q.dns,response))
    }
    @Test fun truncatedDnsIsDetectedForTcpRecovery() {
        val response=DnsPacket.error(query("example.com"),0)
        assertFalse(DnsPacket.truncated(response))
        response[2]=(response[2].toInt() or 2).toByte()
        assertTrue(DnsPacket.truncated(response))
    }
    @Test fun addressRecordMustBelongToInternetClass() {
        val q=query("example.com")
        val response=DnsPacket.addressAnswer(q,byteArrayOf(1,2,3,4))
        response[q.questionEnd+5]=3
        assertNull(DnsPacket.firstAddress(response))
    }
}
