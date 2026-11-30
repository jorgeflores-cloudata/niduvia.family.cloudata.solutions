package com.cloudata.niduvia

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.*
import org.json.JSONObject
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.Executors

class DnsFilterService:VpnService() {
    private var tunnel:ParcelFileDescriptor?=null
    private val work=Executors.newSingleThreadExecutor()
    private lateinit var store:SecureStore
    private val lastBlocked=mutableMapOf<String,Long>()
    private val safeAddresses=mutableMapOf<String,Pair<Long,ByteArray?>>()
    override fun onCreate() { super.onCreate(); store=SecureStore(this) }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        if(!store.enrolled() || !store.read().optBoolean("vpn_consent") || prepare(this)!=null) { stopSelf(); return START_NOT_STICKY }
        if(running) return START_NOT_STICKY
        val manager=getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("niduvia_dns","Filtro de sitios",NotificationManager.IMPORTANCE_LOW))
        val open=PendingIntent.getActivity(this,2,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val note=Notification.Builder(this,"niduvia_dns").setSmallIcon(R.drawable.ic_niduvia).setContentTitle("Niduvia · filtro DNS local")
            .setContentText("Filtra dominios según las reglas de tu familia. No inspecciona mensajes.").setContentIntent(open).setOngoing(true).setVisibility(Notification.VISIBILITY_PRIVATE).build()
        if(Build.VERSION.SDK_INT>=34) startForeground(101,note,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(101,note)
        try {
            val builder=Builder().setSession("Niduvia · filtro familiar").setMtu(32767).addAddress("10.111.0.2",32).addDnsServer("10.111.0.1").addRoute("10.111.0.1",32).setBlocking(true)
            builder.addDisallowedApplication(packageName) // Parent API and recovery never route through our DNS tunnel.
            tunnel=builder.establish() ?: throw IllegalStateException("Android no autorizó el filtro VPN.")
            running=true
            val connectivity=getSystemService(ConnectivityManager::class.java)
            val privateDns=if(Build.VERSION.SDK_INT>=28) connectivity.getLinkProperties(connectivity.activeNetwork)?.isPrivateDnsActive==true else false
            store.edit { it.put("vpn_error",if(privateDns) "DNS privado detectado: puede evitar el filtrado. Revisa DNS privado en Ajustes." else "") }
            work.execute { filterLoop() }
        } catch(e:Exception) { store.edit { it.put("vpn_error","No se pudo activar el filtro DNS: ${e.message?.take(100)}") }; stopSelf() }
        return START_NOT_STICKY
    }
    private fun upstream(bytes:ByteArray):ByteArray? {
        DatagramSocket().use { socket ->
            if(!protect(socket)) return null
            socket.soTimeout=4000
            socket.connect(InetAddress.getByAddress(byteArrayOf(1,1,1,1)),53)
            socket.send(DatagramPacket(bytes,bytes.size))
            val answer=DatagramPacket(ByteArray(32740),32740)
            socket.receive(answer)
            if(answer.length<12 || answer.data[0]!=bytes[0] || answer.data[1]!=bytes[1]) return null
            return answer.data.copyOf(answer.length)
        }
    }
    private fun redirectFor(host:String):String? = when {
        host.matches(Regex("^(www\\.)?google\\.[a-z.]+$")) -> "forcesafesearch.google.com"
        host=="bing.com" || host=="www.bing.com" -> "strict.bing.com"
        host in setOf("youtube.com","www.youtube.com","m.youtube.com","youtubei.googleapis.com","youtube.googleapis.com","www.youtube-nocookie.com") -> "restrict.youtube.com"
        else -> null
    }
    private fun resolveSafe(host:String):ByteArray? {
        safeAddresses[host]?.let { if(SystemClock.elapsedRealtime()-it.first<600_000) return it.second }
        val response=upstream(DnsPacket.makeQuery(host,(System.nanoTime() and 65535).toInt()))
        val address=response?.let { DnsPacket.firstAddress(it) }
        safeAddresses[host]=SystemClock.elapsedRealtime() to address
        return address
    }
    private fun filterLoop() {
        try {
            val fd=tunnel?.fileDescriptor ?: return
            FileInputStream(fd).use { input -> FileOutputStream(fd).use { output ->
                val packet=ByteArray(32767)
                while(running && !Thread.currentThread().isInterrupted) {
                    val length=input.read(packet)
                    if(length<=0) continue
                    val q=DnsPacket.parse(packet,length) ?: continue
                    val p=store.policy()
                    val response=try {
                        val controlHost=try { java.net.URI(store.read().optString("base_url",ApiClient.DEFAULT_URL)).host.orEmpty() } catch(_:Exception) { "family.cloudata.solutions" }
                        if(!PolicyEngine.matches(q.name,controlHost) && PolicyEngine.domainBlocked(p,q.name)) {
                            val now=SystemClock.elapsedRealtime()
                            if(now-(lastBlocked[q.name] ?: -60_000L)>30_000) {
                                lastBlocked[q.name]=now
                                if(lastBlocked.size>500) lastBlocked.clear()
                                if(q.name.matches(Regex("[a-z0-9.-]{1,253}"))) store.event("blocked_web",JSONObject().put("domain",q.name))
                            }
                            DnsPacket.error(q,3)
                        } else {
                            val redirect=if(p.safeSearch) redirectFor(q.name) else null
                            if(redirect!=null && q.type in setOf(1,28)) {
                                if(q.type==28) DnsPacket.addressAnswer(q,null) else {
                                    val address=resolveSafe(redirect)
                                    if(address==null) DnsPacket.error(q,2) else DnsPacket.addressAnswer(q,address)
                                }
                            } else upstream(q.dns) ?: DnsPacket.error(q,2)
                        }
                    } catch(_:Exception) { DnsPacket.error(q,2) }
                    output.write(DnsPacket.responsePacket(q,response))
                }
            } }
        } catch(_:Exception) { if(running) store.edit { it.put("vpn_error","El filtro DNS se detuvo. Ábrelo de nuevo para revisar los permisos.") } }
        finally { running=false; stopSelf() }
    }
    override fun onRevoke() {
        store.edit { it.put("vpn_consent",false).put("vpn_error","Android retiró el permiso VPN o se activó otra VPN.") }
        stopSelf(); super.onRevoke()
    }
    override fun onDestroy() {
        running=false
        try { tunnel?.close() } catch(_:Exception) { }
        tunnel=null; work.shutdownNow(); super.onDestroy()
    }
    companion object { @Volatile var running=false }
}
