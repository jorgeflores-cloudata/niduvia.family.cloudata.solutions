package com.cloudata.niduvia

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView

/** Emulator-only first-install smoke. No permissions are auto-granted and no enrollment request is sent. */
class SmokeInstrumentation:Instrumentation() {
    private val className="com.cloudata.niduvia.AndroidLifecycleSmoke"
    override fun onCreate(arguments:Bundle?) { super.onCreate(arguments); start() }
    override fun onStart() {
        val tests=listOf("firstLaunchHasSafeEnrollment","emptyPairingCodeShowsValidation","httpServerIsRejectedLocally","permissionsRemainDeniedAfterLifecycle")
        val result=Bundle()
        val emulator=Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk_gphone") || Build.HARDWARE in setOf("ranchu","goldfish")
        if(!targetContext.packageName.endsWith(".debug") || !emulator) {
            result.putString("stream","Refusing to run smoke instrumentation outside a debug emulator.")
            finish(Activity.RESULT_CANCELED,result); return
        }
        if(SecureStore(targetContext).enrolled()) {
            result.putString("stream","Smoke requires a fresh, unenrolled emulator installation; no user state is erased.")
            finish(Activity.RESULT_CANCELED,result); return
        }
        var failures=0
        for((index,name) in tests.withIndex()) {
            val status=Bundle().apply { putString("class",className); putString("test",name); putInt("numtests",tests.size); putInt("current",index+1); putString("id","InstrumentationTestRunner") }
            sendStatus(1,status)
            var activity:Activity?=null
            try {
                activity=launch()
                when(name) {
                    "firstLaunchHasSafeEnrollment" -> {
                        onUi { check(find(activity!!.window.decorView,"NIDUVIA")!=null); check(find(activity!!.window.decorView,"Vincular teléfono")!=null); check(find(activity!!.window.decorView,"Buscar actualizaciones")!=null) }
                        check(!ProtectionState.running); check(!DnsFilterService.running)
                    }
                    "emptyPairingCodeShowsValidation" -> {
                        onUi { (find(activity!!.window.decorView,"Vincular teléfono") as Button).performClick() }
                        waitForIdleSync()
                        onUi { check(find(activity!!.window.decorView,"Ingresa el código que aparece en el panel familiar.")!=null) }
                        check(!SecureStore(targetContext).enrolled())
                    }
                    "httpServerIsRejectedLocally" -> {
                        onUi {
                            (find(activity!!.window.decorView,"Opciones de servidor") as Button).performClick()
                            edits(activity!!.window.decorView).first { it.hint?.toString()=="Código del panel familiar" }.setText("AUDIT-CODE")
                            edits(activity!!.window.decorView).first { it.hint?.toString()=="Dirección de la API HTTPS" }.setText("http://127.0.0.1/niduvia/api")
                            (find(activity!!.window.decorView,"Vincular teléfono") as Button).performClick()
                        }
                        val deadline=SystemClock.elapsedRealtime()+5000; var found=false
                        while(SystemClock.elapsedRealtime()<deadline && !found) { waitForIdleSync(); onUi { found=find(activity!!.window.decorView,"La dirección del servidor debe usar HTTPS.")!=null }; if(!found)SystemClock.sleep(50) }
                        check(found); check(!SecureStore(targetContext).enrolled())
                    }
                    "permissionsRemainDeniedAfterLifecycle" -> {
                        check(!MainActivity.hasUsageAccess(targetContext)); check(!MainActivity.hasAccessibility(targetContext)); check(!MainActivity.hasLocation(targetContext))
                        onUi { activity!!.finish() }; waitForIdleSync(); activity=launch()
                        onUi { check(find(activity!!.window.decorView,"Vincular teléfono")!=null) }
                        check(!ProtectionState.running); check(!DnsFilterService.running)
                    }
                }
                sendStatus(0,status)
            } catch(e:Throwable) {
                failures++; status.putString("stack",e.stackTraceToString()); sendStatus(-2,status)
            } finally { activity?.let { onUi { it.finish() }; waitForIdleSync() } }
        }
        result.putString("stream",if(failures==0) "\nOK (${tests.size} tests)\n" else "\nFAILURES!!! Tests run: ${tests.size}, Failures: $failures\n")
        finish(if(failures==0) Activity.RESULT_OK else Activity.RESULT_CANCELED,result)
    }
    private fun launch():Activity = startActivitySync(Intent().setClassName(targetContext.packageName,"com.cloudata.niduvia.MainActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).also { waitForIdleSync() }
    private fun onUi(block:()->Unit) { runOnMainSync(block) }
    private fun find(view:View,text:String):TextView? {
        if(view is TextView && view.text.toString()==text) return view
        if(view is ViewGroup) for(i in 0 until view.childCount) find(view.getChildAt(i),text)?.let { return it }
        return null
    }
    private fun edits(view:View):List<EditText> = if(view is EditText) listOf(view) else if(view is ViewGroup) (0 until view.childCount).flatMap { edits(view.getChildAt(it)) } else emptyList()
}
