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
import java.net.InetSocketAddress
import java.net.Socket
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.RejectedExecutionException

class DnsFilterService:VpnService() {
    private var tunnel:ParcelFileDescriptor?=null
    private val work=Executors.newSingleThreadExecutor()
    private val resolvers=ThreadPoolExecutor(4,4,0,TimeUnit.MILLISECONDS,ArrayBlockingQueue<Runnable>(64))
    @Volatile private var active=false
    private var token=""
    private lateinit var store:SecureStore
    private val lastBlocked=mutableMapOf<String,Long>()
    private val safeAddresses=mutableMapOf<String,Pair<Long,ByteArray?>>()
    override fun onCreate() { super.onCreate(); store=SecureStore(this) }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        if(!store.enrolled() || !store.read().optBoolean("vpn_consent") || prepare(this)!=null) { stopSelf(); return START_NOT_STICKY }
        if(active) return START_NOT_STICKY
        token=store.read().optString("token")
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
            active=true; current=this
            val connectivity=getSystemService(ConnectivityManager::class.java)
            val privateDns=if(Build.VERSION.SDK_INT>=28) connectivity.getLinkProperties(connectivity.activeNetwork)?.isPrivateDnsActive==true else false
            store.edit { it.put("vpn_error",if(privateDns) "DNS privado detectado: puede evitar el filtrado. Revisa DNS privado en Ajustes." else "") }
            work.execute { filterLoop() }
        } catch(e:Exception) { store.edit { it.put("vpn_error","No se pudo activar el filtro DNS: ${e.message?.take(100)}") }; stopSelf() }
        return START_NOT_STICKY
    }
    private fun upstream(bytes:ByteArray):ByteArray? {
        val udp=runCatching { DatagramSocket().use { socket ->
            if(!protect(socket)) return@use null
            socket.soTimeout=3000
            socket.connect(InetAddress.getByAddress(byteArrayOf(1,1,1,1)),53)
            socket.send(DatagramPacket(bytes,bytes.size))
            val answer=DatagramPacket(ByteArray(32740),32740); socket.receive(answer)
            answer.data.copyOf(answer.length).takeIf { DnsPacket.responseMatches(bytes,it) }
        } }.getOrNull()
        if(udp!=null && !DnsPacket.truncated(udp)) return udp
        // Recover truncated/blocked UDP upstream without asking Android for unsupported TCP-to-TUN.
        return runCatching { Socket().use { socket ->
            if(!protect(socket)) return@use null
            socket.connect(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(1,1,1,1)),53),3000)
            socket.soTimeout=3000
            val out=DataOutputStream(socket.getOutputStream()); out.writeShort(bytes.size); out.write(bytes); out.flush()
            val input=DataInputStream(socket.getInputStream()); val length=input.readUnsignedShort()
            if(length !in 12..32740) return@use null
            val reply=ByteArray(length); input.readFully(reply)
            reply.takeIf { DnsPacket.responseMatches(bytes,it) && !DnsPacket.truncated(it) }
        } }.getOrNull()
    }
    private fun resolveSafe(host:String):ByteArray? {
        synchronized(safeAddresses) { safeAddresses[host]?.let { if(SystemClock.elapsedRealtime()-it.first<120_000) return it.second } }
        val response=upstream(DnsPacket.makeQuery(host,(System.nanoTime() and 65535).toInt()))
        val address=response?.let { DnsPacket.firstAddress(it) }
        if(address!=null) synchronized(safeAddresses) { safeAddresses[host]=SystemClock.elapsedRealtime() to address }
        return address
    }
    private fun filterLoop() {
        try {
            val fd=tunnel?.fileDescriptor ?: return
            FileInputStream(fd).use { input -> FileOutputStream(fd).use { output ->
                val packet=ByteArray(32767)
                while(active && !Thread.currentThread().isInterrupted) {
                    val length=input.read(packet)
                    if(length<0) break
                    if(length==0) continue
                    val q=DnsPacket.parse(packet,length) ?: continue
                    try { resolvers.execute {
                        if(!active || store.read().optString("token")!=token) return@execute
                        val response=runCatching { resolve(q) }.getOrElse { DnsPacket.error(q,2) }
                        runCatching { synchronized(output) { if(active) output.write(DnsPacket.responsePacket(q,response)) } }
                    } } catch(_:RejectedExecutionException) { synchronized(output) { output.write(DnsPacket.responsePacket(q,DnsPacket.error(q,2))) } }
                }
            } }
        } catch(_:Exception) { if(active) store.editSession(token) { it.put("vpn_error","El filtro DNS se detuvo. Ábrelo de nuevo para revisar los permisos.") } }
        finally { active=false; if(current===this) current=null; stopSelf() }
    }
    private fun resolve(q:DnsPacket.Query):ByteArray {
        val p=store.policy()
        val controlHost=try { java.net.URI(store.read().optString("base_url",ApiClient.DEFAULT_URL)).host.orEmpty() } catch(_:Exception) { "family.cloudata.solutions" }
        if(DnsPolicy.blocked(p,q.name,controlHost)) {
            val now=SystemClock.elapsedRealtime()
            val report=synchronized(lastBlocked) {
                val due=now-(lastBlocked[q.name] ?: -60_000L)>30_000
                if(due) { if(lastBlocked.size>500)lastBlocked.clear(); lastBlocked[q.name]=now }; due
            }
            if(report && q.name.matches(Regex("[a-z0-9.-]{1,253}"))) store.eventForSession(token,"blocked_web",JSONObject().put("domain",q.name))
            return DnsPacket.error(q,3)
        }
        val redirect=DnsPolicy.redirect(p,q.name,controlHost)
        if(redirect!=null) {
            // Suppress AAAA, HTTPS/SVCB and alternate-record hints which could bypass the restricted A record.
            if(q.type!=1 || q.dnsClass!=1) return DnsPacket.addressAnswer(q,null)
            val address=resolveSafe(redirect) ?: return DnsPacket.error(q,2)
            return DnsPacket.addressAnswer(q,address)
        }
        return upstream(q.dns) ?: DnsPacket.error(q,2)
    }
    override fun onRevoke() {
        if(current===this) store.editSession(token) { it.put("vpn_consent",false).put("vpn_error","Android retiró el permiso VPN o se activó otra VPN.") }
        stopSelf(); super.onRevoke()
    }
    override fun onDestroy() {
        active=false; if(current===this) current=null
        try { tunnel?.close() } catch(_:Exception) { }
        tunnel=null; work.shutdownNow(); resolvers.shutdownNow(); super.onDestroy()
    }
    companion object { @Volatile private var current:DnsFilterService?=null; val running:Boolean get()=current?.active==true }
}
