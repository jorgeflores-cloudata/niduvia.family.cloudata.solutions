package com.cloudata.niduvia

import android.content.Context
import android.content.Intent
import android.telecom.TelecomManager

/** The same recovery/emergency exclusions are applied by monitoring and enforcement. */
object ProtectedPackages {
    private val always = setOf("android", "com.android.systemui", "com.android.settings", "com.android.permissioncontroller",
        "com.google.android.permissioncontroller", "com.android.packageinstaller", "com.google.android.packageinstaller",
        "com.google.android.dialer", "com.android.dialer", "com.android.phone", "com.android.emergency")
    fun all(context:Context):Set<String> = always + context.packageName +
        context.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),0).map { it.activityInfo.packageName } +
        listOfNotNull(context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage)
}
