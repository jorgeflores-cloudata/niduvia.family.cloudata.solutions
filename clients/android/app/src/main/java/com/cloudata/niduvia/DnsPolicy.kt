package com.cloudata.niduvia

object DnsPolicy {
    fun safeSearchTarget(host:String):String? = when {
        host.matches(Regex("^(www\\.)?google\\.[a-z.]+$")) -> "forcesafesearch.google.com"
        host=="bing.com" || host=="www.bing.com" -> "strict.bing.com"
        host in setOf("youtube.com","www.youtube.com","m.youtube.com","youtubei.googleapis.com","youtube.googleapis.com","www.youtube-nocookie.com") -> "restrict.youtube.com"
        else -> null
    }
    fun blocked(policy:Policy,host:String,controlHost:String):Boolean = !PolicyEngine.matches(host,controlHost) && PolicyEngine.domainBlocked(policy,host)
    fun redirect(policy:Policy,host:String,controlHost:String):String? = if(policy.safeSearch && !PolicyEngine.matches(host,controlHost)) safeSearchTarget(host) else null
}
