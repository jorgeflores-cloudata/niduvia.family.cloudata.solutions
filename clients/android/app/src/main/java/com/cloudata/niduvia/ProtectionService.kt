package com.cloudata.niduvia

import android.Manifest
import android.app.*
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.*
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.*
import android.telecom.TelecomManager
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object ProtectionState {
    @Volatile var running=false
    @Volatile var foregroundPackage=""
    @Volatile var foregroundAt=0L
    @Volatile var blockedReason=""
    @Volatile var blockedPackage=""
    @Volatile var lastBlockedAt=0L
}

class ProtectionService : Service(), LocationListener {
    private lateinit var store: SecureStore
    private val handler=Handler(Looper.getMainLooper())
    private val network=Executors.newSingleThreadScheduledExecutor()
    private val usageTracker=ForegroundUsageTracker()
    private var observedToken=""
    private var lastLocation=0L
    private var usageForeground=""
    private var usageScanAt=0L
    @Volatile private var locationActive=false
    private var exemptPackages=setOf<String>()
    private val tick=object:Runnable { override fun run() {
        runCatching { observe() }.onFailure { runCatching { store.edit { it.put("protection_error","No se pudo guardar o aplicar la protección. Abre Niduvia para revisarla.") } } }
        handler.postDelayed(this,1000)
    } }

    override fun onCreate() {
        super.onCreate(); store=SecureStore(this)
        exemptPackages=ProtectedPackages.all(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("niduvia_protection","Protección familiar",NotificationManager.IMPORTANCE_LOW))
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        if(!store.enrolled()) { stopSelf(); return START_NOT_STICKY }
        promote(locationActive && locationPermitted())
        if(!ProtectionState.running) {
            ProtectionState.running=true
            handler.post(tick)
            network.scheduleWithFixedDelay({ runCatching { sync() } },0,25,TimeUnit.SECONDS)
        }
        configureLocation()
        return START_STICKY
    }
    private fun notification():Notification {
        val open=PendingIntent.getActivity(this,1,Intent(this,MainActivity::class.java),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this,"niduvia_protection").setSmallIcon(com.cloudata.niduvia.R.drawable.ic_niduvia)
            .setContentTitle("Niduvia · protección familiar")
            .setContentText("Horarios y límites activos según tus permisos. Toca para revisar.")
            .setOngoing(true).setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(open).build()
    }
    private fun promote(location:Boolean) {
        val type = if(Build.VERSION.SDK_INT>=34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or (if(location) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0)
            else if(Build.VERSION.SDK_INT>=29 && location) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
        if(Build.VERSION.SDK_INT>=29) startForeground(100,notification(),type) else startForeground(100,notification())
    }
    private fun foreground():String {
        val now=System.currentTimeMillis()
        // Accessibility window events are more immediate; UsageStats is the supported fallback.
        if(MainActivity.hasAccessibility(this) && ProtectionState.foregroundPackage.isNotEmpty()) return ProtectionState.foregroundPackage
        if(!MainActivity.hasUsageAccess(this)) return ""
        val events=getSystemService(UsageStatsManager::class.java).queryEvents(if(usageScanAt==0L) now-3_600_000 else usageScanAt,now)
        usageScanAt=now
        val event=UsageEvents.Event()
        while(events.hasNextEvent()) {
            events.getNextEvent(event)
            if(event.eventType==UsageEvents.Event.MOVE_TO_FOREGROUND) usageForeground=event.packageName
            if(event.eventType==UsageEvents.Event.MOVE_TO_BACKGROUND && usageForeground==event.packageName) usageForeground=""
        }
        return usageForeground
    }
    private fun observe() {
        if(!store.enrolled()) { stopSelf(); return }
        val elapsed=SystemClock.elapsedRealtime()
        val power=getSystemService(PowerManager::class.java)
        val locked=getSystemService(KeyguardManager::class.java).isKeyguardLocked
        val app=if(power.isInteractive && !locked) foreground() else ""
        val snapshot=store.read(); val token=snapshot.optString("token"); val policy=store.policy(); val now=store.now()
        if(token!=observedToken) { usageTracker.reset(); observedToken=token }
        val recoverable=app.isBlank() || app in exemptPackages
        val monitored=if(!recoverable && MainActivity.hasUsageAccess(this)) app else null
        val slices=usageTracker.sample(elapsed,now,monitored,PolicyEngine.zone(policy))
        if(slices.isNotEmpty() || snapshot.optString("usage_day")!=PolicyEngine.day(policy,now) || (monitored==null && snapshot.has("usage_buffer"))) store.editSession(token) { state ->
            AgentStateLogic.recordUsage(state,slices,PolicyEngine.day(policy,now),policy)
            if(monitored==null) AgentStateLogic.flushUsage(state)
        }
        if(recoverable) return
        val current=store.read(); val used=current.optLong("daily_used"); val apps=current.optJSONObject("app_used") ?: JSONObject()
        val appSeconds=apps.optLong(app)
        val reason=PolicyEngine.blockedReason(policy,app,used,appSeconds,AgentStateLogic.activeBonusMinutes(current,now),now)
        if(reason!=null) {
            usageTracker.disallowCurrent()
            FamilyAccessibilityService.active?.block(app,reason)
        }
    }
    private fun flushUsage() {
        val policy=store.policy(); val now=store.now()
        val slices=usageTracker.sample(SystemClock.elapsedRealtime(),now,null,PolicyEngine.zone(policy))
        store.editSession(observedToken) { state -> AgentStateLogic.recordUsage(state,slices,PolicyEngine.day(policy,now),policy); AgentStateLogic.flushUsage(state) }
    }
    private fun sync() {
        if(!store.enrolled()) return
        val token=store.read().optString("token")
        try {
            val s=store.read(); if(s.optString("token")!=token) return
            val api=ApiClient(s.getString("base_url"),token); val p=store.policy()
            val permissions=JSONObject().put("usage_access",MainActivity.hasUsageAccess(this)).put("accessibility",MainActivity.hasAccessibility(this) && FamilyAccessibilityService.active!=null)
                .put("notifications",Build.VERSION.SDK_INT<33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED)
                .put("location",locationActive && MainActivity.hasLocation(this) && s.optBoolean("location_consent") && p.locationEnabled)
                .put("vpn",DnsFilterService.running).put("service",ProtectionState.running)
            val apps=JSONArray()
            packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0)
                .distinctBy { it.activityInfo.packageName }.take(200).forEach {
                    val label=it.loadLabel(packageManager).toString().replace(Regex("[\\p{Cntrl}]")," ").trim().ifEmpty { it.activityInfo.packageName }.take(100)
                    apps.put(JSONObject().put("id",it.activityInfo.packageName).put("name",label))
                }
            val battery=getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            val heartbeat=api.call("/agent/heartbeat",JSONObject().put("battery_level",if(battery in 0..100) battery else JSONObject.NULL).put("permissions",permissions)
                .put("agent_version",BuildConfig.VERSION_NAME).put("status","active").put("applied_policy_version",p.version).put("applications",apps))
            try {
                val serverNow=Instant.parse(heartbeat.getString("server_time"))
                if(!store.editSession(token) { it.put("server_epoch",serverNow.toEpochMilli()).put("server_elapsed",SystemClock.elapsedRealtime()).put("server_boot_count",SecureStore.bootCount(this)) }) return
            } catch(_:Exception) { }
            if(!store.editSession(token) { state -> AgentStateLogic.flushUsage(state); AgentStateLogic.pruneEvents(state,store.now(),locationPermitted()) }) return
            val pending=AgentStateLogic.pendingBatch(store.read())
            if(pending.length()>0) {
                val batch=JSONArray()
                for(i in 0 until pending.length()) {
                    val e=pending.getJSONObject(i)
                    if(e.optString("type")!="location" || locationPermitted()) batch.put(e)
                }
                if(batch.length()>0 && store.read().optString("token")==token) {
                    val upload=api.call("/agent/events",JSONObject().put("events",batch))
                    if(!store.editSession(token) { state -> check(AgentStateLogic.acknowledge(state,batch,upload)) { "El servidor no confirmó todo el lote." } }) return
                }
            }
            if(store.read().optString("token")!=token) return
            val result=api.call("/agent/policy")
            if(!store.editSession(token) { state ->
                val serverNow=try { Instant.parse(result.optString("server_time")) } catch(_:Exception) { Instant.now() }
                val received=result.getJSONObject("policy")
                state.put("server_epoch",serverNow.toEpochMilli()).put("server_elapsed",SystemClock.elapsedRealtime()).put("server_boot_count",SecureStore.bootCount(this))
                state.put("policy",received).put("last_sync",serverNow.toString()).put("sync_error","")
                if(result.has("child")) state.put("child",result.getJSONObject("child"))
                AgentStateLogic.reconcileUsage(state,result,SecureStore.parsePolicy(received),serverNow)
                AgentStateLogic.pruneEvents(state,serverNow,received.optBoolean("location_enabled") && state.optBoolean("location_consent") && MainActivity.hasLocation(this))
            }) return
            handler.post { configureLocation() }
        } catch(e:Exception) {
            if(e is ApiFailure && e.status==401) {
                store.editSession(token) { it.remove("token"); it.remove("events"); it.remove("usage_buffer"); it.put("revoked",true).put("sync_error","Tu familia desvinculó este dispositivo.") }
                handler.post { if(!store.enrolled()) { stopService(Intent(this,DnsFilterService::class.java)); stopSelf() } }
            } else store.editSession(token) { it.put("sync_error","Sin conexión reciente. Se mantienen las últimas reglas recibidas.") }
        }
    }
    private fun locationPermitted() = store.enrolled() && store.policy().locationEnabled && store.read().optBoolean("location_consent") && MainActivity.hasLocation(this)
    private fun configureLocation(force:Boolean=false) {
        val wanted=locationPermitted()
        val manager=getSystemService(LocationManager::class.java)
        if((!wanted || force) && locationActive) {
            runCatching { manager.removeUpdates(this) }; locationActive=false
            runCatching { promote(false) }
        }
        if(!wanted) { store.edit { it.put("location_status","Ubicación no compartida.") }; return }
        if(locationActive) return
        try {
            val fine=checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED
            val providers=(if(fine) listOf(LocationManager.NETWORK_PROVIDER,LocationManager.GPS_PROVIDER) else listOf(LocationManager.NETWORK_PROVIDER)).filter { manager.isProviderEnabled(it) }
            if(providers.isEmpty()) { store.edit { it.put("location_status","Activa Ubicación en los ajustes de Android.") }; return }
            promote(true)
            for(provider in providers) manager.requestLocationUpdates(provider,60_000,50f,this,Looper.getMainLooper())
            locationActive=true; store.edit { it.put("location_status","Ubicación activa con tu consentimiento.") }
        } catch(_:Exception) {
            runCatching { manager.removeUpdates(this) }; locationActive=false; runCatching { promote(false) }
            store.edit { it.put("location_status","Abre Niduvia para activar la ubicación con los permisos actuales de Android.") }
        }
    }
    override fun onLocationChanged(location:Location) {
        if(!locationActive || !locationPermitted()) return
        if(lastLocation!=0L && SystemClock.elapsedRealtime()-lastLocation<60_000) return
        if(!location.accuracy.isFinite() || location.accuracy>250 || location.accuracy<0 || !location.latitude.isFinite() || !location.longitude.isFinite()) return
        if(location.latitude !in -90.0..90.0 || location.longitude !in -180.0..180.0) return
        val age=(SystemClock.elapsedRealtimeNanos()-location.elapsedRealtimeNanos)/1_000_000
        if(age !in 0..120_000) return
        lastLocation=SystemClock.elapsedRealtime()
        store.event("location",JSONObject().put("latitude",location.latitude).put("longitude",location.longitude).put("payload",JSONObject().put("accuracy_meters",location.accuracy.toDouble())))
    }
    override fun onProviderEnabled(provider:String) { configureLocation(true) }
    override fun onProviderDisabled(provider:String) { configureLocation(true) }
    @Deprecated("Android location callback") override fun onStatusChanged(provider:String?,status:Int,extras:Bundle?) {}
    override fun onDestroy() {
        handler.removeCallbacks(tick); network.shutdownNow(); flushUsage()
        if(locationActive) getSystemService(LocationManager::class.java).removeUpdates(this)
        ProtectionState.running=false; super.onDestroy()
    }
    override fun onBind(intent:Intent?) : IBinder? = null
}

class BootReceiver:BroadcastReceiver() {
    override fun onReceive(context:Context,intent:Intent) {
        if(intent.action !in setOf(Intent.ACTION_BOOT_COMPLETED,Intent.ACTION_MY_PACKAGE_REPLACED)) return
        if(SecureStore(context).enrolled()) {
            try { context.startForegroundService(Intent(context,ProtectionService::class.java)) } catch(_:Exception) { /* Android/OEM may require the user to open the app again. */ }
        }
    }
}
