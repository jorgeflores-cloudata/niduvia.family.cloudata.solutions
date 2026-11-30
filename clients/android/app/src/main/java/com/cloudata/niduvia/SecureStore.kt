package com.cloudata.niduvia

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.time.Instant
import java.util.UUID

/** Device credentials and offline data remain in app-private storage, encrypted by Android Keystore. */
class SecureStore(context: Context) {
    private val appContext=context.applicationContext
    private val prefs = appContext.getSharedPreferences("niduvia_private", Context.MODE_PRIVATE)
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("niduvia_state_v1", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder("niduvia_state_v1", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
    fun read(): JSONObject = synchronized(lock) {
        val data = prefs.getString("cipher", null) ?: return@synchronized JSONObject()
        try {
            val bytes = Base64.decode(data, Base64.NO_WRAP)
            if (bytes.size < 29) return@synchronized JSONObject()
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0,12)))
            JSONObject(String(c.doFinal(bytes.copyOfRange(12,bytes.size)), Charsets.UTF_8))
        } catch (_: Exception) { JSONObject().put("storage_error", true) }
    }
    private fun write(state:JSONObject) {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val bytes = c.iv + c.doFinal(state.toString().toByteArray(Charsets.UTF_8))
        check(prefs.edit().putString("cipher",Base64.encodeToString(bytes,Base64.NO_WRAP)).commit()) { "No se pudo guardar la configuración." }
    }
    fun edit(block: (JSONObject) -> Unit) = synchronized(lock) { val state=read(); block(state); write(state) }
    fun editSession(token:String, block:(JSONObject)->Unit):Boolean = synchronized(lock) {
        val state=read()
        if(!AgentStateLogic.updateSession(state,token,block)) return@synchronized false
        write(state); true
    }
    fun enrolled(): Boolean = read().optString("token").isNotEmpty() && !read().optBoolean("revoked")
    fun policy(): Policy = parsePolicy(read().optJSONObject("policy") ?: JSONObject())
    fun now(): Instant {
        val s=read(); val anchor=s.optLong("server_elapsed",-1); val elapsed=android.os.SystemClock.elapsedRealtime()
        val boot=bootCount(appContext)
        return ReliableClock.now(Instant.now(),elapsed,boot,if(s.has("server_epoch"))s.optLong("server_epoch")else null,if(anchor>=0)anchor else null,s.optInt("server_boot_count",-2))
    }
    fun event(type: String, fields: JSONObject = JSONObject()) {
        fields.put("event_id",UUID.randomUUID().toString()).put("type",type).put("occurred_at",now().toString())
        edit { state ->
            AgentStateLogic.appendEvent(state,fields)
        }
    }
    fun eventForSession(token:String,type:String,fields:JSONObject):Boolean {
        fields.put("event_id",UUID.randomUUID().toString()).put("type",type).put("occurred_at",now().toString())
        return editSession(token) { state -> AgentStateLogic.appendEvent(state,fields) }
    }
    companion object {
        private val lock = Any()
        fun bootCount(context:Context):Int = try { android.provider.Settings.Global.getInt(context.contentResolver,android.provider.Settings.Global.BOOT_COUNT,-1) } catch(_:Exception) { -1 }
        fun parsePolicy(j: JSONObject): Policy {
            fun set(name: String): Set<String> {
                val a = j.optJSONArray(name) ?: return emptySet()
                return (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }.toSet()
            }
            val limits = j.optJSONObject("app_limits") ?: JSONObject()
            return Policy(j.optInt("version"),j.optString("timezone","America/Lima"),j.optInt("daily_limit_minutes",120),
                j.optString("bedtime_start","21:00"),j.optString("bedtime_end","07:00"),set("blocked_apps"),
                limits.keys().asSequence().associateWith { limits.optInt(it) },set("blocked_domains"),set("allowed_domains"),set("effective_blocked_domains"),
                j.optBoolean("paused"),j.optBoolean("safe_search",true),j.optBoolean("location_enabled"))
        }
    }
}
