package com.cloudata.niduvia

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import org.json.JSONObject
import java.time.Instant

class FamilyAccessibilityService:AccessibilityService() {
    private var exemptions=SYSTEM_EXEMPT
    override fun onServiceConnected() {
        active=this
        exemptions=SYSTEM_EXEMPT + packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),0).map { it.activityInfo.packageName } + listOfNotNull(getSystemService(android.telecom.TelecomManager::class.java)?.defaultDialerPackage)
    }
    override fun onAccessibilityEvent(event:AccessibilityEvent?) {
        if(event?.eventType!=AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val name=event.packageName?.toString() ?: return
        ProtectionState.foregroundPackage=name; ProtectionState.foregroundAt=System.currentTimeMillis()
        if(name==packageName || name in exemptions || !ProtectionState.running) return
        val store=SecureStore(this); if(!store.enrolled()) return
        val s=store.read()
        val reason=PolicyEngine.blockedReason(store.policy(),name,s.optLong("daily_used"),s.optJSONObject("app_used")?.optLong(name) ?: 0,s.optInt("bonus_minutes"),store.now())
        if(reason!=null) block(name,reason)
    }
    fun block(app:String,reason:String) {
        if(app==packageName || app in exemptions) return
        val now=System.currentTimeMillis()
        if(ProtectionState.blockedPackage==app && now-ProtectionState.lastBlockedAt<2000) return
        ProtectionState.blockedPackage=app; ProtectionState.blockedReason=reason; ProtectionState.lastBlockedAt=now
        // No node tree is inspected. Only a foreground package ID is used.
        performGlobalAction(GLOBAL_ACTION_HOME)
        try { startActivity(Intent(this,BlockedActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra("reason",reason)) } catch(_:Exception) { }
        SecureStore(this).event("blocked_app",JSONObject().put("app_name",app).put("payload",JSONObject().put("reason",reason)))
    }
    override fun onInterrupt() { }
    override fun onDestroy() { if(active===this) active=null; super.onDestroy() }
    companion object {
        @Volatile var active:FamilyAccessibilityService?=null
        private val SYSTEM_EXEMPT=setOf("android","com.android.systemui","com.android.settings","com.android.permissioncontroller","com.google.android.permissioncontroller","com.android.packageinstaller","com.google.android.packageinstaller","com.google.android.dialer","com.android.dialer","com.android.phone","com.android.emergency")
    }
}
