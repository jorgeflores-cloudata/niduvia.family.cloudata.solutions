package com.cloudata.niduvia

/** Minimal, bounds-checked IPv4/UDP DNS codec; does not inspect HTTPS payloads. */
object DnsPacket {
    data class Query(val packet: ByteArray, val dns: ByteArray, val name: String, val type: Int, val questionEnd: Int, val dnsClass:Int=1)
    private fun u16(b:ByteArray,i:Int)=((b[i].toInt() and 255) shl 8) or (b[i+1].toInt() and 255)
    private fun put16(b:ByteArray,i:Int,n:Int) { b[i]=(n ushr 8).toByte(); b[i+1]=n.toByte() }
    fun parse(packet:ByteArray,length:Int):Query? {
        if(length<40 || length>packet.size || packet[0].toInt() ushr 4 !=4) return null
        val ihl=(packet[0].toInt() and 15)*4
        if(ihl<20 || length<ihl+20 || packet[9].toInt()!=17 || u16(packet,ihl+2)!=53) return null
        if(u16(packet,6) and 0x3fff !=0) return null // fragments require full IP reassembly
        val total=u16(packet,2); val udpLength=u16(packet,ihl+4)
        if(total>length || udpLength<20 || ihl+udpLength>total) return null
        val dns=packet.copyOfRange(ihl+8,ihl+udpLength)
        if(u16(dns,4)!=1 || dns[2].toInt() and 0x80 !=0) return null
        var pos=12; val labels=mutableListOf<String>()
        while(pos<dns.size) {
            val size=dns[pos++].toInt() and 255
            if(size==0) break
            if(size>63 || pos+size>dns.size) return null
            labels.add(String(dns,pos,size,Charsets.US_ASCII)); pos+=size
        }
        if(pos+4>dns.size || labels.isEmpty() || labels.joinToString(".").length>253) return null
        return Query(packet.copyOfRange(0,total),dns,labels.joinToString(".").lowercase(),u16(dns,pos),pos+4,u16(dns,pos+2))
    }
    fun error(q:Query,rcode:Int):ByteArray {
        val d=q.dns.copyOf(q.questionEnd)
        d[2]=0x81.toByte(); d[3]=(0x80 or (rcode and 15)).toByte()
        put16(d,6,0); put16(d,8,0); put16(d,10,0)
        return d
    }
    fun addressAnswer(q:Query,address:ByteArray?):ByteArray {
        val d=error(q,0)
        if(q.type!=1 || q.dnsClass!=1 || address?.size!=4) return d
        val result=d.copyOf(d.size+16); put16(result,6,1)
        var p=d.size
        result[p++]=0xc0.toByte(); result[p++]=12
        put16(result,p,1); p+=2; put16(result,p,1); p+=2
        result[p++]=0; result[p++]=0; result[p++]=0; result[p++]=60
        put16(result,p,4); p+=2; address.copyInto(result,p)
        return result
    }
    fun makeQuery(name:String,id:Int):ByteArray {
        val out=java.io.ByteArrayOutputStream()
        out.write(byteArrayOf((id ushr 8).toByte(),id.toByte(),1,0,0,1,0,0,0,0,0,0))
        name.split('.').forEach { val b=it.toByteArray(Charsets.US_ASCII); require(b.size in 1..63); out.write(b.size); out.write(b) }
        out.write(byteArrayOf(0,0,1,0,1)); return out.toByteArray()
    }
    fun firstAddress(dns:ByteArray):ByteArray? {
        if(dns.size<12 || dns[3].toInt() and 15 !=0) return null
        fun skipName(start:Int):Int {
            var p=start
            repeat(128) {
                if(p>=dns.size) return -1
                val n=dns[p].toInt() and 255
                if(n==0) return p+1
                if(n and 0xc0==0xc0) return if(p+2<=dns.size) p+2 else -1
                if(n>63 || p+1+n>dns.size) return -1
                p+=n+1
            }; return -1
        }
        var p=12
        repeat(u16(dns,4).coerceAtMost(20)) { p=skipName(p); if(p<0 || p+4>dns.size) return null; p+=4 }
        repeat(u16(dns,6).coerceAtMost(100)) {
            p=skipName(p); if(p<0 || p+10>dns.size) return null
            val type=u16(dns,p); val dnsClass=u16(dns,p+2); val length=u16(dns,p+8); p+=10
            if(p+length>dns.size) return null
            if(type==1 && dnsClass==1 && length==4) return dns.copyOfRange(p,p+4)
            p+=length
        }
        return null
    }
    fun truncated(dns:ByteArray):Boolean = dns.size>=12 && (dns[2].toInt() and 2)!=0
    fun responseMatches(request:ByteArray,response:ByteArray):Boolean {
        if(request.size<12 || response.size<12 || request[0]!=response[0] || request[1]!=response[1] || (response[2].toInt() and 128)==0 || u16(response,4)!=1) return false
        fun questionEnd(bytes:ByteArray):Int {
            var p=12
            while(p<bytes.size) {
                val n=bytes[p++].toInt() and 255
                if(n==0) return if(p+4<=bytes.size) p+4 else -1
                if(n>63 || p+n>bytes.size) return -1
                p+=n
            }
            return -1
        }
        val a=questionEnd(request); val b=questionEnd(response)
        if(a<0 || a!=b) return false
        fun folded(n:Byte):Int { val v=n.toInt() and 255; return if(v in 65..90)v+32 else v }
        for(i in 12 until a-4) if(folded(request[i])!=folded(response[i])) return false
        return request.copyOfRange(a-4,a).contentEquals(response.copyOfRange(b-4,b))
    }
    private fun checksum(b:ByteArray,start:Int,length:Int,initial:Long=0):Int {
        var sum=initial; var p=start
        while(p+1<start+length) { sum+=u16(b,p); p+=2 }
        if(p<start+length) sum+=(b[p].toInt() and 255) shl 8
        while(sum ushr 16 !=0L) sum=(sum and 65535)+(sum ushr 16)
        return sum.inv().toInt() and 65535
    }
    fun responsePacket(q:Query,dns:ByteArray):ByteArray {
        require(dns.size<=32740)
        val original=q.packet; val originalIhl=(original[0].toInt() and 15)*4
        val b=ByteArray(28+dns.size)
        b[0]=0x45; put16(b,2,b.size); b[8]=64; b[9]=17
        original.copyInto(b,12,16,20); original.copyInto(b,16,12,16)
        put16(b,20,53); put16(b,22,u16(original,originalIhl)); put16(b,24,8+dns.size)
        dns.copyInto(b,28); put16(b,10,checksum(b,0,20))
        val pseudo=(u16(b,12)+u16(b,14)+u16(b,16)+u16(b,18)+17+8+dns.size).toLong()
        val c=checksum(b,20,8+dns.size,pseudo); put16(b,26,if(c==0) 65535 else c)
        return b
    }
}
