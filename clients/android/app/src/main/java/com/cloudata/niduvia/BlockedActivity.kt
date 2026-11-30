package com.cloudata.niduvia

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.graphics.Typeface
import android.widget.*

class BlockedActivity:Activity() {
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        val p=(resources.displayMetrics.density*28).toInt()
        val layout=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(p,p*2,p,p); setBackgroundColor(MainActivity.SOFT) }
        layout.addView(TextView(this).apply { text="NIDUVIA"; textSize=30f; setTextColor(MainActivity.BLUE); setTypeface(typeface,Typeface.BOLD) })
        layout.addView(TextView(this).apply { text="Un momento para otra cosa"; textSize=24f; setTextColor(MainActivity.INK); setPadding(0,p,0,p) })
        layout.addView(TextView(this).apply { text=intent.getStringExtra("reason") ?: ProtectionState.blockedReason; textSize=18f; setTextColor(MainActivity.MUTED) })
        layout.addView(Button(this).apply { text="Pedir más tiempo o avisar a mi familia"; isAllCaps=false; setOnClickListener { startActivity(Intent(this@BlockedActivity,MainActivity::class.java)); finish() } })
        layout.addView(Button(this).apply { text="Volver a Inicio"; isAllCaps=false; setOnClickListener { goHome() } })
        layout.addView(TextView(this).apply { text="Las llamadas de emergencia y los ajustes del teléfono siguen disponibles."; textSize=13f; setPadding(0,p,0,0); setTextColor(MainActivity.MUTED) })
        setContentView(layout)
    }
    private fun goHome() { startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); finish() }
    @Deprecated("Platform-only activity") override fun onBackPressed() { goHome() }
}
