package com.cloudata.niduvia

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.AppOpsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.*
import org.json.JSONObject
import java.util.concurrent.Executors
import java.time.Instant

class MainActivity : Activity() {
    private lateinit var store: SecureStore
    private lateinit var page: LinearLayout
    private val worker = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private var status: TextView? = null
    private var details: TextView? = null
    private var permissionDetails: TextView? = null
    private var didRenderEnrolled = false
    private var checkingUpdates=false
    private var updateButton:Button?=null
    private var updateStatus:TextView?=null
    private val refresh = object: Runnable { override fun run() { refreshStatus(); handler.postDelayed(this, 3000) } }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state); store = SecureStore(this)
        val scroll = ScrollView(this).apply { isFillViewport = true; setBackgroundColor(SOFT) }
        page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(32), dp(24), dp(32)) }
        scroll.addView(page)
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
        scroll.setOnApplyWindowInsetsListener { view, insets ->
            if(Build.VERSION.SDK_INT>=30) { val bars=insets.getInsets(android.view.WindowInsets.Type.systemBars()); view.setPadding(bars.left,bars.top,bars.right,bars.bottom) }
            else { @Suppress("DEPRECATION") view.setPadding(insets.systemWindowInsetLeft,insets.systemWindowInsetTop,insets.systemWindowInsetRight,insets.systemWindowInsetBottom) }
            insets
        }
        setContentView(scroll)
        if (store.enrolled()) renderHome() else renderEnrollment()
    }
    override fun onResume() {
        super.onResume()
        if (store.enrolled() && !didRenderEnrolled) renderHome()
        refreshStatus(); handler.post(refresh)
    }
    override fun onPause() { handler.removeCallbacks(refresh); super.onPause() }
    override fun onDestroy() { worker.shutdown(); super.onDestroy() }
    private fun dp(v: Int) = (resources.displayMetrics.density * v).toInt()
    private fun text(content: String, size: Float = 16f, color: Int = INK, bold: Boolean = false, parent: LinearLayout = page): TextView {
        return TextView(this).apply {
            text = content; textSize = size; setTextColor(color); setLineSpacing(dp(3).toFloat(),1f)
            if (bold) setTypeface(typeface,Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(-1,-2).apply { bottomMargin = dp(12) }
            parent.addView(this)
        }
    }
    private fun button(title: String, parent: LinearLayout = page, action: () -> Unit): Button {
        return Button(this).apply {
            text = title; isAllCaps = false; textSize = 15f; setTextColor(Color.WHITE)
            backgroundTintList = android.content.res.ColorStateList.valueOf(BLUE)
            layoutParams = LinearLayout.LayoutParams(-1,dp(54)).apply { topMargin = dp(5); bottomMargin = dp(8) }
            setOnClickListener { action() }; parent.addView(this)
        }
    }
    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(18),dp(18),dp(18),dp(18))
        background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(18).toFloat(); setStroke(dp(1),Color.rgb(221,227,239)) }
        layoutParams = LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(12); bottomMargin=dp(12) }; page.addView(this)
    }
    private fun header(subtitle: String) {
        page.removeAllViews(); status=null; details=null; permissionDetails=null; updateButton=null; updateStatus=null
        text("NIDUVIA",32f,BLUE,true)
        text("Un producto de Cloudata · ${BuildConfig.VERSION_NAME}",12f,MUTED)
        text(subtitle,22f,INK,true)
    }
    private fun renderEnrollment() {
        didRenderEnrolled=false
        header("Cuidamos tu tiempo digital")
        text("Configura este teléfono con el código que un adulto genera en el panel familiar. Son tres pasos: vincular, revisar permisos y activar.",16f,MUTED)
        if(store.read().optBoolean("storage_error")) text("No se pudo abrir la configuración cifrada. Un adulto debe volver a vincular este dispositivo.",14f,DANGER)
        val c=card()
        text("1. Vincular este dispositivo",18f,INK,true,c)
        val code=EditText(this).apply { hint="Código del panel familiar"; isSingleLine=true; inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS; c.addView(this) }
        val name=EditText(this).apply { hint="Nombre del teléfono"; setText("${Build.MANUFACTURER} ${Build.MODEL}"); isSingleLine=true; c.addView(this) }
        val server=EditText(this).apply { hint="Dirección de la API HTTPS"; setText(ApiClient.DEFAULT_URL); isSingleLine=true; visibility=View.GONE; c.addView(this) }
        text("Este teléfono compartirá con tu familia el tiempo de uso, nombres de aplicaciones y bloqueos. La ubicación es opcional. No lee tus mensajes ni graba audio, cámara o pulsaciones.",14f,MUTED,false,c)
        button("Opciones de servidor",c) { server.visibility=if(server.visibility==View.GONE) View.VISIBLE else View.GONE }
        val message=text("",14f,DANGER,false,c)
        lateinit var enroll: Button
        enroll=button("Vincular teléfono",c) {
            val enteredCode=code.text.toString().trim()
            if (enteredCode.isEmpty()) { message.text="Ingresa el código que aparece en el panel familiar."; return@button }
            val url=server.text.toString().trim().trimEnd('/')
            val deviceName=name.text.toString().trim().take(100).ifEmpty { Build.MODEL }
            enroll.isEnabled=false; message.text="Conectando de forma segura…"
            worker.execute {
                try {
                    val result=ApiClient(url).call("/devices/enroll",JSONObject().put("code",enteredCode).put("platform","android").put("name",deviceName).put("agent_version",BuildConfig.VERSION_NAME))
                    require(result.optString("device_token").isNotBlank()) { "El servidor no devolvió una autorización válida." }
                    store.edit { s ->
                        s.keys().asSequence().toList().forEach { s.remove(it) }
                        s.put("base_url",url).put("token",result.getString("device_token")).put("device_id",result.getString("device_id"))
                        s.put("child",result.getJSONObject("child")).put("policy",result.getJSONObject("policy")).put("revoked",false)
                        s.put("events",org.json.JSONArray()).put("daily_used",0).put("app_used",JSONObject()).put("usage_day",PolicyEngine.day(SecureStore.parsePolicy(result.getJSONObject("policy")),Instant.now()))
                    }
                    runOnUiThread { if(!isFinishing && !isDestroyed) { renderHome(); askNotificationPermission(); startProtection() } }
                } catch(e: Exception) { runOnUiThread { if(!isFinishing && !isDestroyed) { message.text=e.message?.take(250) ?: "No se pudo vincular el teléfono."; enroll.isEnabled=true } } }
            }
        }
        button("Abrir panel para padres") { startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://family.cloudata.solutions/niduvia"))) }
        addUpdateControls()
    }
    private fun renderHome() {
        didRenderEnrolled=true
        val child=store.read().optJSONObject("child")?.optString("name","Familia") ?: "Familia"
        header("Hola, $child")
        val c=card()
        status=text("Revisando protección…",22f,INK,true,c)
        details=text("",14f,MUTED,false,c)
        button("Activar y sincronizar",c) { askNotificationPermission(); startProtection(); refreshStatus() }
        button("Pedir 15 minutos más",c) { extraTimeDialog() }
        button("Necesito ayuda · SOS",c) { sosDialog() }
        val p=card()
        text("Permisos, claros y bajo tu control",18f,INK,true,p)
        permissionDetails=text("",14f,MUTED,false,p)
        button("2. Permitir acceso al uso",p) { openSettings(Settings.ACTION_USAGE_ACCESS_SETTINGS) }
        button("3. Activar protección de aplicaciones",p) {
            AlertDialog.Builder(this).setTitle("Protección de aplicaciones")
                .setMessage("Niduvia usa Accesibilidad únicamente para identificar el nombre de la app visible y volver a Inicio cuando tu familia la restringe. No obtiene el contenido de la pantalla ni puede leer mensajes, contraseñas o pulsaciones. Activa ‘Niduvia’ en la siguiente pantalla.")
                .setNegativeButton("Ahora no",null).setPositiveButton("Revisar permiso") { _,_->openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS) }.show()
        }
        button("Configurar filtro de sitios",p) { vpnDialog() }
        button("Configurar ubicación opcional",p) { locationDialog() }
        text("Puedes abrir Ajustes para revisar los permisos. Sin ellos, algunas funciones no podrán proteger este dispositivo. Android puede limitar la actividad en segundo plano según el fabricante.",13f,MUTED,false,p)
        button("Ver Niduvia para padres") { startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://family.cloudata.solutions/niduvia"))) }
        text("La protección usa las últimas reglas recibidas cuando no hay conexión. La ubicación sólo se comparte con tu permiso y si tu familia la habilita.",13f,MUTED)
        addUpdateControls()
        refreshStatus()
    }
    private fun addUpdateControls() {
        val box=card()
        text("Actualizaciones",18f,INK,true,box)
        text("Versión instalada: ${BuildConfig.VERSION_NAME}. Puedes actualizar encima de esta app para conservar el vínculo y la configuración.",14f,MUTED,false,box)
        updateStatus=text(if(checkingUpdates) "Consultando el canal oficial…" else "La búsqueda sólo se realiza cuando tú la solicitas.",14f,MUTED,false,box)
        updateButton=button("Buscar actualizaciones",box) { checkForUpdates() }.apply { isEnabled=!checkingUpdates }
    }
    private fun checkForUpdates() {
        if(checkingUpdates)return
        checkingUpdates=true; updateButton?.isEnabled=false; updateStatus?.text="Consultando el canal oficial…"
        worker.execute {
            val result=runCatching { UpdateChannel.check(BuildConfig.VERSION_NAME) }
            runOnUiThread {
                checkingUpdates=false
                if(isFinishing || isDestroyed)return@runOnUiThread
                updateButton?.isEnabled=true
                result.onFailure { updateStatus?.text=it.message?.take(250) ?: "No se pudieron buscar actualizaciones. Revisa tu conexión e inténtalo de nuevo." }
                result.onSuccess { update ->
                    if(update==null) updateStatus?.text="Niduvia está actualizada. No hay un APK más reciente en el canal oficial."
                    else {
                        updateStatus?.text="Nueva versión disponible: ${update.version}"
                        AlertDialog.Builder(this).setTitle("Niduvia ${update.version} disponible")
                            .setMessage("Se abrirá la descarga oficial de GitHub. Abre el APK descargado y confirma ‘Actualizar’ en Android. No desinstales Niduvia: instalar encima conserva el vínculo y la configuración. Android comprobará que la firma sea compatible. La descarga y la instalación requieren tu acción.")
                            .setNegativeButton("Ahora no",null).setPositiveButton("Abrir descarga") { _,_->
                                try { startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(update.downloadUrl))) }
                                catch(_:Exception) { updateStatus?.text="No hay un navegador disponible para abrir la descarga oficial." }
                            }.show()
                    }
                }
            }
        }
    }
    private fun refreshStatus() {
        if (!::store.isInitialized) return
        if(store.enrolled() && !didRenderEnrolled) { renderHome(); return }
        if(!didRenderEnrolled) return
        if(!store.enrolled()) { renderEnrollment(); return }
        val s=store.read(); val policy=store.policy()
        val used=s.optLong("daily_used"); val max=(policy.dailyLimitMinutes.toLong()+AgentStateLogic.activeBonusMinutes(s,store.now()))*60L
        val remaining=(max-used).coerceAtLeast(0)
        status?.text=when {
            !ProtectionState.running -> "Protección detenida"
            s.optString("protection_error").isNotBlank() -> "Revisa la protección"
            !hasUsageAccess(this) || !hasAccessibility(this) || FamilyAccessibilityService.active==null -> "Faltan permisos de protección"
            policy.paused -> "Tiempo en pausa"
            PolicyEngine.bedtime(policy,store.now()) -> "Es hora de descansar"
            remaining==0L -> "Tiempo de hoy utilizado"
            else -> "${remaining/60} min disponibles hoy"
        }
        val sync=s.optString("last_sync")
        details?.text="Reglas recibidas: v${policy.version}\nÚltima sincronización: ${if(sync.isEmpty()) "pendiente" else sync.replace('T',' ').take(16)+" UTC"}\n${s.optString("sync_error")}\n${s.optString("protection_error")}\n${if(s.optBoolean("queue_overflow")) "Hay eventos antiguos sin conservar por falta prolongada de conexión." else ""}".trim()
        permissionDetails?.text=listOf(
            "Acceso al uso: ${yes(hasUsageAccess(this))}",
            "Protección de apps: ${yes(hasAccessibility(this))}",
            "Notificaciones: ${yes(Build.VERSION.SDK_INT<33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED)}",
            "Filtro DNS: ${if(DnsFilterService.running) "activo" else "no activo"}",
            "Ubicación: ${if(s.optBoolean("location_consent") && hasLocation(this) && policy.locationEnabled) "permitida por ti y tu familia" else "no compartida"}",
            s.optString("location_status"),
            "${s.optString("vpn_error")}"
        ).filter { it.isNotBlank() }.joinToString("\n")
    }
    private fun yes(ok: Boolean)=if(ok) "permitido" else "pendiente"
    private fun openSettings(action:String) { try { startActivity(Intent(action)) } catch (_:Exception) { startActivity(Intent(Settings.ACTION_SETTINGS)) } }
    private fun askNotificationPermission() { if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),200) }
    private fun startProtection() {
        try { startForegroundService(Intent(this,ProtectionService::class.java)); if(store.read().optBoolean("vpn_consent") && VpnService.prepare(this)==null) startForegroundService(Intent(this,DnsFilterService::class.java)) }
        catch(e:Exception) { Toast.makeText(this,"Abre Niduvia para activar la protección: ${e.message?.take(120)}",Toast.LENGTH_LONG).show() }
    }
    private fun extraTimeDialog() {
        val reason=EditText(this).apply { hint="Cuéntale a tu familia para qué lo necesitas"; maxLines=3 }
        AlertDialog.Builder(this).setTitle("Pedir 15 minutos más").setView(reason).setNegativeButton("Cancelar",null).setPositiveButton("Enviar") { _,_->
            val explanation=reason.text.toString().take(300)
            worker.execute {
                try {
                    val s=store.read()
                    ApiClient(s.getString("base_url"),s.getString("token")).call("/agent/requests",JSONObject().put("type","extra_time").put("minutes",15).put("reason",explanation))
                    runOnUiThread { Toast.makeText(this,"Solicitud enviada a tu familia.",Toast.LENGTH_LONG).show() }
                } catch(e:Exception) { runOnUiThread { Toast.makeText(this,e.message ?: "La solicitud necesita conexión.",Toast.LENGTH_LONG).show() } }
            }
        }.show()
    }
    private fun sosDialog() {
        AlertDialog.Builder(this).setTitle("Avisar a tu familia")
            .setMessage("Enviaremos un aviso al panel de tu familia. No llama a servicios de emergencia y necesita conexión para llegar.")
            .setNegativeButton("Cancelar",null).setPositiveButton("Enviar aviso") { _,_->
                try {
                    if(!store.eventForSession(store.read().optString("token"),"sos",JSONObject().put("payload",JSONObject().put("reason","El menor solicita ayuda desde Android")))) throw IllegalStateException("Dispositivo sin vinculación")
                    startProtection(); Toast.makeText(this,"Aviso guardado. Se enviará en la próxima sincronización.",Toast.LENGTH_LONG).show()
                } catch(_:Exception) { Toast.makeText(this,"No se pudo guardar el aviso. Busca ayuda directamente.",Toast.LENGTH_LONG).show() }
            }.show()
    }
    private fun vpnDialog() {
        AlertDialog.Builder(this).setTitle("Filtro local de sitios")
            .setMessage("Niduvia crea una conexión VPN local para filtrar consultas DNS. Las consultas permitidas se resuelven con Cloudflare (1.1.1.1). No envía todo tu tráfico a un servidor ni inspecciona páginas HTTPS. Las apps con DNS propio, DNS privado o VPN adicional pueden evitar este filtro. Android admite una VPN a la vez.")
            .setNeutralButton("Desactivar") { _,_-> store.edit { it.put("vpn_consent",false) }; stopService(Intent(this,DnsFilterService::class.java)); refreshStatus() }
            .setNegativeButton("Ahora no",null).setPositiveButton("Activar filtro") { _,_->
                val intent=VpnService.prepare(this)
                if(intent!=null) startActivityForResult(intent,201) else enableVpn()
            }.show()
    }
    private fun enableVpn() {
        if(!store.enrolled()) return
        store.edit { it.put("vpn_consent",true) }
        try { startForegroundService(Intent(this,DnsFilterService::class.java)) }
        catch(_:Exception) { store.edit { it.put("vpn_error","No se pudo iniciar el filtro. Abre de nuevo Niduvia e inténtalo.") } }
        refreshStatus()
    }
    @Deprecated("Activity callback retained for platform-only Android client")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==201 && resultCode==RESULT_OK) enableVpn()
    }
    private fun locationDialog() {
        AlertDialog.Builder(this).setTitle("Ubicación opcional")
            .setMessage("Permite compartir la ubicación del teléfono para zonas seguras y avisos familiares. Sólo se envía cuando tu familia también habilita ubicación en el panel. Aparecerá un aviso de ubicación de Android.")
            .setNeutralButton("Dejar de compartir") { _,_-> store.edit { it.put("location_consent",false).put("location_status","Ubicación desactivada en este dispositivo."); AgentStateLogic.pruneEvents(it,store.now(),false) }; startProtection(); refreshStatus() }
            .setNegativeButton("Ahora no",null).setPositiveButton("Permitir") { _,_->
                store.edit { it.put("location_consent",true) }
                if(!hasLocation(this)) requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION),202) else startProtection()
            }.show()
    }
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray) {
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if(requestCode==202) startProtection()
        refreshStatus()
    }
    companion object {
        val BLUE=Color.rgb(49,87,213); val INK=Color.rgb(23,32,51); val MUTED=Color.rgb(102,112,133); val SOFT=Color.rgb(246,248,252); val DANGER=Color.rgb(180,35,24)
        fun hasLocation(c:Context)=c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED || c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)==PackageManager.PERMISSION_GRANTED
        fun hasUsageAccess(c:Context):Boolean {
            val ops=c.getSystemService(AppOpsManager::class.java)
            return ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,android.os.Process.myUid(),c.packageName)==AppOpsManager.MODE_ALLOWED
        }
        fun hasAccessibility(c:Context):Boolean {
            val enabled=Settings.Secure.getString(c.contentResolver,Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            return enabled.split(':').any { ComponentName.unflattenFromString(it)==ComponentName(c,FamilyAccessibilityService::class.java) }
        }
    }
}
