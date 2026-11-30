package com.cloudata.niduvia

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import org.json.JSONObject
import android.os.SystemClock

class FamilyAccessibilityService:AccessibilityService() {
    private var exemptions=emptySet<String>()
    override fun onServiceConnected() {
        active=this
        exemptions=ProtectedPackages.all(this)
    }
    override fun onAccessibilityEvent(event:AccessibilityEvent?) {
        if(event?.eventType!=AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val name=event.packageName?.toString() ?: return
        ProtectionState.foregroundPackage=name; ProtectionState.foregroundAt=SystemClock.elapsedRealtime()
        if(name==packageName || name in exemptions || !ProtectionState.running) return
        val store=SecureStore(this); if(!store.enrolled()) return
        val s=store.read()
        val now=store.now()
        val reason=PolicyEngine.blockedReason(store.policy(),name,s.optLong("daily_used"),s.optJSONObject("app_used")?.optLong(name) ?: 0,AgentStateLogic.activeBonusMinutes(s,now),now)
        if(reason!=null) block(name,reason)
    }
    fun block(app:String,reason:String):Boolean {
        if(app==packageName || app in exemptions) return false
        val now=SystemClock.elapsedRealtime()
        if(ProtectionState.blockedPackage==app && now-ProtectionState.lastBlockedAt<2000) return false
        ProtectionState.blockedPackage=app; ProtectionState.blockedReason=reason; ProtectionState.lastBlockedAt=now
        // No node tree is inspected. Only a foreground package ID is used.
        val stopped=performGlobalAction(GLOBAL_ACTION_HOME)
        try { startActivity(Intent(this,BlockedActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra("reason",reason).putExtra("app",app)) } catch(_:Exception) { }
        val store=SecureStore(this)
        if(stopped) {
            store.edit { it.remove("protection_error") }
            store.event("blocked_app",JSONObject().put("app_name",app).put("payload",JSONObject().put("reason",reason)))
        } else store.edit { it.put("protection_error","Android no confirmó el bloqueo de una aplicación. Revisa el permiso de Accesibilidad.") }
        return stopped
    }
    override fun onInterrupt() { }
    override fun onDestroy() { if(active===this) active=null; super.onDestroy() }
    companion object {
        @Volatile var active:FamilyAccessibilityService?=null
    }
}
