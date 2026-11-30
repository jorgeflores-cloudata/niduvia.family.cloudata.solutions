package com.cloudata.niduvia

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.graphics.Typeface
import android.widget.*

class BlockedActivity:Activity() {
    private lateinit var reasonText:TextView
    private val handler=Handler(Looper.getMainLooper())
    private val refresh=object:Runnable { override fun run() { refreshReason(); handler.postDelayed(this,2000) } }
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        val p=(resources.displayMetrics.density*28).toInt()
        val layout=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(p,p*2,p,p); setBackgroundColor(MainActivity.SOFT) }
        layout.addView(TextView(this).apply { text="NIDUVIA"; textSize=30f; setTextColor(MainActivity.BLUE); setTypeface(typeface,Typeface.BOLD) })
        layout.addView(TextView(this).apply { text="Un momento para otra cosa"; textSize=24f; setTextColor(MainActivity.INK); setPadding(0,p,0,p) })
        reasonText=TextView(this).apply { text=intent.getStringExtra("reason") ?: ProtectionState.blockedReason; textSize=18f; setTextColor(MainActivity.MUTED) }
        layout.addView(reasonText)
        layout.addView(Button(this).apply { text="Pedir más tiempo o avisar a mi familia"; isAllCaps=false; setOnClickListener { startActivity(Intent(this@BlockedActivity,MainActivity::class.java)); finish() } })
        layout.addView(Button(this).apply { text="Volver a Inicio"; isAllCaps=false; setOnClickListener { goHome() } })
        layout.addView(TextView(this).apply { text="Las llamadas de emergencia y los ajustes del teléfono siguen disponibles."; textSize=13f; setPadding(0,p,0,0); setTextColor(MainActivity.MUTED) })
        setContentView(layout)
    }
    override fun onNewIntent(intent:Intent) { super.onNewIntent(intent); setIntent(intent); refreshReason() }
    override fun onResume() { super.onResume(); handler.post(refresh) }
    override fun onPause() { handler.removeCallbacks(refresh); super.onPause() }
    private fun refreshReason() {
        val store=SecureStore(this)
        if(!store.enrolled()) { finish(); return }
        val app=intent.getStringExtra("app") ?: ProtectionState.blockedPackage
        val s=store.read()
        val now=store.now()
        val reason=PolicyEngine.blockedReason(store.policy(),app,s.optLong("daily_used"),s.optJSONObject("app_used")?.optLong(app) ?: 0,AgentStateLogic.activeBonusMinutes(s,now),now)
        if(reason==null) { Toast.makeText(this,"Ya tienes tiempo disponible. Puedes continuar.",Toast.LENGTH_SHORT).show(); finish() }
        else reasonText.text=reason
    }
    private fun goHome() { startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); finish() }
    @Deprecated("Platform-only activity") override fun onBackPressed() { goHome() }
}
