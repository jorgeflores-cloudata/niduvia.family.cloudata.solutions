package com.cloudata.niduvia

import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL

data class NumericVersion(val major:Int,val minor:Int,val patch:Int):Comparable<NumericVersion> {
    override fun compareTo(other:NumericVersion):Int = compareValuesBy(this,other,NumericVersion::major,NumericVersion::minor,NumericVersion::patch)
    override fun toString()="$major.$minor.$patch"
    companion object {
        private val pattern=Regex("(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})")
        fun parse(value:String):NumericVersion? {
            val m=pattern.matchEntire(value) ?: return null
            return NumericVersion(m.groupValues[1].toInt(),m.groupValues[2].toInt(),m.groupValues[3].toInt())
        }
    }
}

data class AppUpdate(val version:NumericVersion,val releaseTag:String,val fileName:String,val downloadUrl:String)

object UpdateChannel {
    const val API_URL="https://api.github.com/repos/jorgeflores-cloudata/niduvia.family.cloudata.solutions/releases?per_page=15"
    private const val DOWNLOAD_ROOT="https://github.com/jorgeflores-cloudata/niduvia.family.cloudata.solutions/releases/download/"
    private val assetPattern=Regex("(Faro|Niduvia)-([0-9]+\\.[0-9]+\\.[0-9]+)-android-pilot\\.apk")
    fun select(releases:JSONArray,installedVersion:String):AppUpdate? {
        val installed=NumericVersion.parse(installedVersion) ?: throw IllegalArgumentException("La versión instalada no es válida.")
        val candidates=mutableListOf<Pair<AppUpdate,NumericVersion>>()
        for(i in 0 until minOf(15,releases.length())) {
            val release=releases.optJSONObject(i) ?: continue
            if(release.opt("draft")!=false) continue
            val tag=release.optString("tag_name")
            if(!tag.startsWith("v")) continue
            val productVersion=NumericVersion.parse(tag.removePrefix("v")) ?: continue
            val assets=release.optJSONArray("assets") ?: continue
            for(j in 0 until assets.length()) {
                val asset=assets.optJSONObject(j) ?: continue
                if(asset.optString("state")!="uploaded" || asset.optLong("size")<=0) continue
                val name=asset.optString("name")
                val match=assetPattern.matchEntire(name) ?: continue
                val version=NumericVersion.parse(match.groupValues[2]) ?: continue
                if(version<=installed) continue
                val officialUrl="$DOWNLOAD_ROOT$tag/$name"
                // The public API must describe this exact repository asset. Never open an arbitrary supplied URL.
                if(asset.optString("browser_download_url")!=officialUrl) continue
                candidates.add(AppUpdate(version,tag,name,officialUrl) to productVersion)
            }
        }
        return candidates.maxWithOrNull(compareBy<Pair<AppUpdate,NumericVersion>> { it.first.version }
            .thenBy { if(it.first.fileName.startsWith("Faro-")) 1 else 0 }.thenBy { it.second })?.first
    }
    fun check(installedVersion:String):AppUpdate? {
        val connection=URL(API_URL).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout=12_000; connection.readTimeout=18_000; connection.instanceFollowRedirects=false
            connection.setRequestProperty("Accept","application/vnd.github+json")
            connection.setRequestProperty("X-GitHub-Api-Version","2022-11-28")
            connection.setRequestProperty("User-Agent","Niduvia-Android/${BuildConfig.VERSION_NAME}")
            val status=connection.responseCode
            if(status==403 || status==429) throw IllegalStateException("GitHub limitó temporalmente las consultas. Inténtalo más tarde.")
            if(status!=200) throw IllegalStateException("No se pudo consultar el canal oficial de actualizaciones (HTTP $status).")
            val response=connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val text=StringBuilder(); val buffer=CharArray(4096)
                while(true) { val count=reader.read(buffer); if(count<0)break; require(text.length+count<=3_000_000) { "La respuesta del canal de actualizaciones es demasiado grande." }; text.append(buffer,0,count) }
                text.toString()
            }
            return select(JSONArray(response),installedVersion)
        } catch(error:java.io.IOException) {
            throw IllegalStateException("No se pudo conectar con GitHub. Revisa la conexión y vuelve a intentar.",error)
        } catch(error:org.json.JSONException) {
            throw IllegalStateException("El canal oficial devolvió una respuesta inesperada. Inténtalo más tarde.",error)
        } finally { connection.disconnect() }
    }
}
