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
    private var lastTick=0L
    private var pendingApp=""
    private var pendingSeconds=0L
    private var lastPersist=0L
    private var lastLocation=0L
    private var usageForeground=""
    private var usageScanAt=0L
    @Volatile private var locationActive=false
    private var exemptPackages=setOf<String>()
    private val tick=object:Runnable { override fun run() { try { observe() } catch(_:Exception) { /* UI reports missing permissions; retain last policy. */ }; handler.postDelayed(this,1000) } }

    override fun onCreate() {
        super.onCreate(); store=SecureStore(this)
        exemptPackages=buildSet {
            add(packageName); add("android"); add("com.android.systemui"); add("com.android.settings")
            add("com.google.android.permissioncontroller"); add("com.android.permissioncontroller")
            add("com.google.android.packageinstaller"); add("com.android.packageinstaller")
            getSystemService(TelecomManager::class.java)?.defaultDialerPackage?.let { add(it) }
            packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),0).forEach { add(it.activityInfo.packageName) }
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("niduvia_protection","Protección familiar",NotificationManager.IMPORTANCE_LOW))
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        if(!store.enrolled()) { stopSelf(); return START_NOT_STICKY }
        val n=notification()
        if(Build.VERSION.SDK_INT>=34) startForeground(100,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(100,n)
        if(!ProtectionState.running) {
            ProtectionState.running=true; lastTick=SystemClock.elapsedRealtime()
            handler.post(tick)
            network.scheduleWithFixedDelay({ sync() },0,25,TimeUnit.SECONDS)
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
        val delta=((elapsed-lastTick)/1000).coerceIn(0,5); lastTick=elapsed
        val power=getSystemService(PowerManager::class.java)
        val locked=getSystemService(KeyguardManager::class.java).isKeyguardLocked
        val app=if(power.isInteractive && !locked) foreground() else ""
        val s=store.read(); val policy=store.policy(); val day=PolicyEngine.day(policy,store.now())
        val oldDay=s.optString("usage_day")
        if(oldDay.isEmpty() || day>oldDay) {
            flushUsage()
            store.edit { it.put("usage_day",day).put("daily_used",0).put("app_used",JSONObject()).put("bonus_minutes",0) }
        }
        if(app.isBlank() || app in exemptPackages || !MainActivity.hasUsageAccess(this)) { flushUsage(); return }
        val current=store.read(); val used=current.optLong("daily_used"); val apps=current.optJSONObject("app_used") ?: JSONObject()
        val appSeconds=apps.optLong(app)
        val reason=PolicyEngine.blockedReason(policy,app,used,appSeconds,current.optInt("bonus_minutes"),store.now())
        if(reason!=null) {
            flushUsage()
            FamilyAccessibilityService.active?.block(app,reason)
            return
        }
        if(pendingApp.isNotEmpty() && pendingApp!=app) flushUsage()
        pendingApp=app; pendingSeconds+=delta
        if(elapsed-lastPersist>=5000) {
            val increment=pendingSeconds
            // Persist accounting every five seconds; queue it in the same transaction.
            if(increment>0) {
                store.edit { state ->
                    state.put("daily_used",state.optLong("daily_used")+increment)
                    val byApp=state.optJSONObject("app_used") ?: JSONObject()
                    byApp.put(app,byApp.optLong(app)+increment); state.put("app_used",byApp)
                }
                store.event("usage",JSONObject().put("app_name",app).put("duration_seconds",increment))
                pendingSeconds=0
            }
            lastPersist=elapsed
        }
    }
    private fun flushUsage() {
        if(pendingSeconds>0 && pendingApp.isNotBlank()) {
            val app=pendingApp; val amount=pendingSeconds
            store.edit { s -> s.put("daily_used",s.optLong("daily_used")+amount); val a=s.optJSONObject("app_used") ?: JSONObject(); a.put(app,a.optLong(app)+amount); s.put("app_used",a) }
            store.event("usage",JSONObject().put("app_name",app).put("duration_seconds",amount))
        }
        pendingSeconds=0; pendingApp=""
    }
    private fun sync() {
        if(!store.enrolled()) return
        try {
            val s=store.read(); val api=ApiClient(s.getString("base_url"),s.getString("token")); val p=store.policy()
            val permissions=JSONObject().put("usage_access",MainActivity.hasUsageAccess(this)).put("accessibility",MainActivity.hasAccessibility(this))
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
                .put("agent_version","1.0.0").put("status","active").put("applied_policy_version",p.version).put("applications",apps))
            try {
                val serverNow=Instant.parse(heartbeat.getString("server_time"))
                store.edit { it.put("server_epoch",serverNow.toEpochMilli()).put("server_elapsed",SystemClock.elapsedRealtime()).put("server_boot_count",SecureStore.bootCount(this)) }
            } catch(_:Exception) { }
            store.edit { state ->
                val all=state.optJSONArray("events") ?: JSONArray(); val kept=JSONArray(); val now=store.now()
                for(i in 0 until all.length()) {
                    val event=all.getJSONObject(i)
                    val at=try { Instant.parse(event.optString("occurred_at")) } catch(_:Exception) { Instant.EPOCH }
                    if(at.isBefore(now.minusSeconds(30L*86400)) || at.isAfter(now.plusSeconds(300))) state.put("queue_overflow",true) else kept.put(event)
                }
                state.put("events",kept)
            }
            val pending=store.read().optJSONArray("events") ?: JSONArray()
            if(pending.length()>0) {
                val batch=JSONArray(); val ids=mutableSetOf<String>()
                for(i in 0 until minOf(100,pending.length())) { val e=pending.getJSONObject(i); batch.put(e); ids.add(e.optString("event_id")) }
                val upload=api.call("/agent/events",JSONObject().put("events",batch))
                store.edit { state ->
                    val all=state.optJSONArray("events") ?: JSONArray(); val rest=JSONArray()
                    for(i in 0 until all.length()) if(all.getJSONObject(i).optString("event_id") !in ids) rest.put(all.getJSONObject(i))
                    state.put("events",rest)
                    val rejected=upload.optJSONArray("rejected")?.length() ?: 0
                    if(rejected>0) state.put("discarded_events",state.optInt("discarded_events")+rejected)
                }
            }
            val result=api.call("/agent/policy")
            store.edit { state ->
                val serverNow=try { Instant.parse(result.optString("server_time")) } catch(_:Exception) { Instant.now() }
                val received=result.getJSONObject("policy"); val date=PolicyEngine.day(SecureStore.parsePolicy(received),serverNow)
                state.put("server_epoch",serverNow.toEpochMilli()).put("server_elapsed",SystemClock.elapsedRealtime()).put("server_boot_count",SecureStore.bootCount(this))
                state.put("policy",received).put("last_sync",serverNow.toString()).put("sync_error","")
                if(result.has("child")) state.put("child",result.getJSONObject("child"))
                if(date!=state.optString("usage_day")) {
                    state.put("usage_day",date).put("daily_used",result.optLong("usage_today_seconds")).put("app_used",result.optJSONObject("app_usage_today_seconds") ?: JSONObject())
                } else {
                    // API totals already contain acknowledged local events; never add the same usage twice.
                    val unsent=state.optJSONArray("events") ?: JSONArray()
                    var pendingUsage=0L; val pendingApps=mutableMapOf<String,Long>()
                    for(i in 0 until unsent.length()) {
                        val event=unsent.getJSONObject(i)
                        val eventDate=try { PolicyEngine.day(SecureStore.parsePolicy(received),Instant.parse(event.optString("occurred_at"))) } catch(_:Exception) { "" }
                        if(event.optString("type")=="usage" && eventDate==date) {
                            val duration=event.optLong("duration_seconds"); val app=event.optString("app_name")
                            pendingUsage+=duration; pendingApps[app]=(pendingApps[app] ?: 0)+duration
                        }
                    }
                    state.put("daily_used",maxOf(state.optLong("daily_used"),result.optLong("usage_today_seconds")+pendingUsage))
                    val appUsage=state.optJSONObject("app_used") ?: JSONObject(); val serverApps=result.optJSONObject("app_usage_today_seconds") ?: JSONObject()
                    serverApps.keys().forEach { name -> appUsage.put(name,maxOf(appUsage.optLong(name),serverApps.optLong(name)+(pendingApps[name] ?: 0))) }
                    state.put("app_used",appUsage)
                }
                state.put("bonus_minutes",result.optInt("bonus_minutes"))
            }
            handler.post { configureLocation() }
        } catch(e:Exception) {
            if(e is ApiFailure && e.status==401) {
                store.edit { it.remove("token"); it.put("revoked",true).put("sync_error","Tu familia desvinculó este dispositivo.") }
                handler.post { stopService(Intent(this,DnsFilterService::class.java)); stopSelf() }
            } else store.edit { it.put("sync_error","Sin conexión reciente. Se mantienen las últimas reglas recibidas.") }
        }
    }
    private fun configureLocation() {
        val wanted=store.enrolled() && store.policy().locationEnabled && store.read().optBoolean("location_consent") && MainActivity.hasLocation(this)
        val manager=getSystemService(LocationManager::class.java)
        if(!wanted && locationActive) { manager.removeUpdates(this); locationActive=false }
        if(!wanted || locationActive) return
        try {
            if(Build.VERSION.SDK_INT>=34) startForeground(100,notification(),ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            else if(Build.VERSION.SDK_INT>=29) startForeground(100,notification(),ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            for(provider in listOf(LocationManager.NETWORK_PROVIDER,LocationManager.GPS_PROVIDER)) if(manager.isProviderEnabled(provider)) manager.requestLocationUpdates(provider,60_000,50f,this,Looper.getMainLooper())
            locationActive=true
        } catch(_:SecurityException) { locationActive=false }
    }
    override fun onLocationChanged(location:Location) {
        if(!locationActive || !store.policy().locationEnabled || !store.read().optBoolean("location_consent")) return
        if(SystemClock.elapsedRealtime()-lastLocation<60_000 || location.accuracy>250) return
        lastLocation=SystemClock.elapsedRealtime()
        store.event("location",JSONObject().put("latitude",location.latitude).put("longitude",location.longitude).put("payload",JSONObject().put("accuracy_meters",location.accuracy.toDouble())))
    }
    override fun onProviderEnabled(provider:String) {}
    override fun onProviderDisabled(provider:String) {}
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
