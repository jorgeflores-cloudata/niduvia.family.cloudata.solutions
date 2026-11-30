package com.cloudata.niduvia

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class ApiFailure(val status: Int, message: String) : Exception(message)

class ApiClient(private val baseUrl: String, private val token: String = "") {
    init {
        val url = URL(baseUrl)
        require(url.protocol == "https" && url.userInfo == null && url.query == null && url.ref == null) { "La dirección del servidor debe usar HTTPS." }
    }
    fun call(path: String, body: JSONObject? = null): JSONObject {
        require(path.startsWith("/") && !path.contains(".."))
        val c = URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 12_000; c.readTimeout = 18_000
            c.instanceFollowRedirects = false
            c.setRequestProperty("Accept","application/json")
            c.setRequestProperty("User-Agent","Niduvia-Android/${BuildConfig.VERSION_NAME}")
            if (token.isNotEmpty()) c.setRequestProperty("Authorization","Bearer $token")
            if (body != null) {
                c.requestMethod = "POST"; c.doOutput = true
                c.setRequestProperty("Content-Type","application/json; charset=utf-8")
                c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val status = c.responseCode
            val stream = if (status in 200..299) c.inputStream else c.errorStream
            val text = stream?.bufferedReader()?.use { reader ->
                val text = StringBuilder(); val buffer=CharArray(4096)
                while(true) { val n=reader.read(buffer); if(n<0) break; require(text.length+n<=2_000_000) { "Respuesta demasiado grande." }; text.append(buffer,0,n) }
                text.toString()
            }.orEmpty()
            val data = try { JSONObject(text) } catch (_: Exception) { JSONObject() }
            if (status !in 200..299) {
                val message = when(status) {
                    401 -> "El dispositivo fue desvinculado o su autorización venció."
                    404 -> "No se encontró el servicio de Niduvia en esa dirección."
                    409,410 -> "El código ya fue usado o ha vencido. Genera otro en el panel familiar."
                    429 -> "Demasiados intentos. Espera unos minutos y vuelve a intentar."
                    422 -> "Revisa el código y los datos ingresados."
                    else -> "No se pudo completar la operación (HTTP $status)."
                }
                throw ApiFailure(status,message)
            }
            return data
        } finally { c.disconnect() }
    }
    companion object { const val DEFAULT_URL = "https://family.cloudata.solutions/niduvia/api" }
}
