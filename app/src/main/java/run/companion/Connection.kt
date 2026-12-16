package run.companion

import java.net.URI

internal fun connectionError(address:String,token:String,interval:String):String? {
    if(interval.trim().toIntOrNull() !in 1..60)return "Enter a polling interval from 1 to 60 seconds."
    if(address.isBlank())return null
    val uri=runCatching{URI(address.trim())}.getOrNull()
    if(uri==null || uri.scheme!="https" || uri.host.isNullOrBlank() || uri.rawUserInfo!=null ||
        uri.rawQuery!=null || uri.rawFragment!=null || uri.port==0 || uri.port>65535)
        return "Enter the backend HTTPS address without credentials, query parameters, or a fragment."
    val clean=token.trim()
    if(clean.length<32 || clean.any{it.code !in 33..126})return "Enter the device token from your backend settings."
    return null
}
