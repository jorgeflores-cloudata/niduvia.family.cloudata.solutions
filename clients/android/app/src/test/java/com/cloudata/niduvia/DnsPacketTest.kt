package com.cloudata.niduvia

import org.junit.Assert.*
import org.junit.Test

class DnsPacketTest {
    private fun packet(dns:ByteArray):ByteArray {
        val b=ByteArray(28+dns.size)
        b[0]=0x45; b[2]=(b.size ushr 8).toByte(); b[3]=b.size.toByte(); b[9]=17
        b[12]=10; b[15]=2; b[16]=10; b[19]=1
        b[20]=0x12; b[21]=0x34; b[22]=0; b[23]=53
        b[24]=((dns.size+8) ushr 8).toByte(); b[25]=(dns.size+8).toByte()
        dns.copyInto(b,28); return b
    }
    @Test fun parseQuestionAndProduceNxDomainWithoutLeakingExtraRecords() {
        val b=packet(DnsPacket.makeQuery("games.example.com",25)); val q=DnsPacket.parse(b,b.size)!!
        assertEquals("games.example.com",q.name); assertEquals(1,q.type)
        val deny=DnsPacket.error(q,3)
        assertEquals(3,deny[3].toInt() and 15); assertEquals(q.questionEnd,deny.size)
        val answer=DnsPacket.responsePacket(q,deny)
        assertEquals(53,answer[21].toInt() and 255)
        assertEquals(0x12,answer[22].toInt() and 255)
        assertEquals(0x34,answer[23].toInt() and 255)
    }
    @Test fun safeSearchAnswerContainsExpectedAddress() {
        val b=packet(DnsPacket.makeQuery("www.google.com",1)); val q=DnsPacket.parse(b,b.size)!!
        val ip=byteArrayOf(216.toByte(),239.toByte(),38,120)
        assertArrayEquals(ip,DnsPacket.firstAddress(DnsPacket.addressAnswer(q,ip)))
    }
    @Test fun malformedOrFragmentedPacketIsRejected() {
        assertNull(DnsPacket.parse(byteArrayOf(1,2,3),3))
        val b=packet(DnsPacket.makeQuery("example.com",1)); b[6]=0x20
        assertNull(DnsPacket.parse(b,b.size))
        val c=packet(DnsPacket.makeQuery("example.com",1)); c[28+12]=100
        assertNull(DnsPacket.parse(c,c.size))
    }
}
