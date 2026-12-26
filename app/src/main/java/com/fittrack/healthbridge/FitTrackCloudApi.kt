package com.fittrack.healthbridge

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID

/** Supabase REST/Auth transport. Only an sb_publishable_ key is accepted;
 * no service_role key, no custom hosts, redirects, logs or telemetry. */
internal class FitTrackCloudApi(url:String,private val publishableKey:String,private var session:Session?=null):FitTrackCloudSync.Transport{
    override val scope:String
    init{
        val u=URI(url.trim());require(u.scheme=="https"&&u.host?.matches(Regex("[a-z0-9]{20}\\.supabase\\.co"))==true&&u.userInfo==null&&u.port==-1&&u.rawQuery==null&&u.rawFragment==null&&u.path in listOf("","/"))
        scope="https://"+u.host
        require(publishableKey.startsWith("sb_publishable_")&&publishableKey.length in 25..300)
        require(session==null||session?.scope==scope)
    }
    data class Session(val account:String,val scope:String,val accessToken:String,val refreshToken:String,val expiresAt:Long){
        init{require(UUID.fromString(account).toString()==account&&accessToken.isNotBlank()&&refreshToken.isNotBlank()&&expiresAt>0)}
    }
    override val account:String get()=requireNotNull(session).account
    private class ApiError(val http:Int):Exception("Cloud request failed (HTTP $http)")
    @Synchronized fun signIn(email:String,password:String):Session{
        require(email.isNotBlank()&&password.isNotBlank())
        val j=JSONObject(request("/auth/v1/token?grant_type=password","POST",JSONObject().put("email",email.trim()).put("password",password),null))
        return parseSession(j).also{session=it}
    }
    enum class SignUpResult{CONFIRMATION_REQUIRED,SIGNUP_COMPLETE}
    @Synchronized fun signUp(email:String,password:String):SignUpResult{
        require(email.isNotBlank()&&password.length>=8)
        val j=JSONObject(request("/auth/v1/signup","POST",JSONObject().put("email",email.trim()).put("password",password),null))
        // Never opt in or keep the token here. Existing-account sign-in is separate.
        return if(j.optString("access_token").isNotBlank()&&j.optString("access_token")!="null")SignUpResult.SIGNUP_COMPLETE else SignUpResult.CONFIRMATION_REQUIRED
    }
    @Synchronized fun refresh():Session{
        val old=requireNotNull(session)
        val j=JSONObject(request("/auth/v1/token?grant_type=refresh_token","POST",JSONObject().put("refresh_token",old.refreshToken),null))
        return parseSession(j).also{require(it.account==old.account);session=it}
    }
    private fun parseSession(j:JSONObject):Session{
        val user=j.getJSONObject("user");require(!user.optBoolean("is_anonymous",false))
        return Session(user.getString("id"),scope,j.getString("access_token"),j.getString("refresh_token"),
            j.optLong("expires_at",System.currentTimeMillis()/1000+j.getLong("expires_in")))
    }
    private fun bearer():String{
        val s=requireNotNull(session)
        check(s.expiresAt>System.currentTimeMillis()/1000+20){"Cloud session expired; refresh and save the new token first"}
        return s.accessToken
    }
    private fun request(path:String,method:String,body:JSONObject?,token:String?):String{
        val connection=URI(scope+path).toURL().openConnection() as HttpURLConnection
        try{
            connection.instanceFollowRedirects=false;connection.connectTimeout=15_000;connection.readTimeout=30_000
            connection.requestMethod=method;connection.setRequestProperty("apikey",publishableKey)
            connection.setRequestProperty("Accept","application/json")
            token?.let{connection.setRequestProperty("Authorization","Bearer $it")}
            if(body!=null){
                connection.doOutput=true;connection.setRequestProperty("Content-Type","application/json")
                val bytes=body.toString().toByteArray(Charsets.UTF_8);require(bytes.size<=1_048_576)
                connection.setFixedLengthStreamingMode(bytes.size);connection.outputStream.use{it.write(bytes)}
            }
            val status=connection.responseCode
            if(status !in 200..299)throw ApiError(status)
            connection.inputStream.use{
                val buffer=ByteArray(8192);val out=java.io.ByteArrayOutputStream()
                while(true){val n=it.read(buffer);if(n<0)break;check(out.size()+n<=64*1024*1024){"Cloud response too large"};out.write(buffer,0,n)}
                return out.toString("UTF-8")
            }
        }finally{connection.disconnect()}
    }
    private fun row(j:JSONObject):FitTrackCloudSync.Remote{
        val key=FitTrackCloudSync.Key(j.getString("collection"),j.getString("record_id"))
        val record=FitTrackCloudSync.Record(key,if(j.getBoolean("deleted"))null else j.getJSONObject("payload").toString())
        return FitTrackCloudSync.Remote(record,j.getLong("revision"))
    }
    override fun pull(after:Long,limit:Int):List<FitTrackCloudSync.Remote>{
        require(after>=0&&limit in 1..100)
        val path="/rest/v1/fittrack_sync_documents?select=collection,record_id,revision,deleted,payload&revision=gt.$after&owner_id=eq.$account&order=revision.asc&limit=$limit"
        val a=JSONArray(request(path,"GET",null,bearer()))
        return (0 until a.length()).map{row(a.getJSONObject(it))}
    }
    override fun push(batch:List<FitTrackCloudSync.Mutation>):FitTrackCloudSync.PushResult{
        require(batch.size in 1..100)
        val j=JSONObject(request("/rest/v1/rpc/fittrack_sync_apply","POST",JSONObject().put("p_ops",JSONArray(batch.map{it.json()})),bearer()))
        return when(j.getString("status")){
            "applied"->{val a=j.getJSONArray("receipts");FitTrackCloudSync.PushResult.Applied((0 until a.length()).map{i->val r=a.getJSONObject(i);FitTrackCloudSync.Receipt(r.getString("operation_id"),r.getLong("revision"))})}
            "conflict"->{val k=FitTrackCloudSync.Key(j.getString("collection"),j.getString("record_id"));val revision=j.getLong("server_revision")
                FitTrackCloudSync.PushResult.Stale(if(revision==0L)null else FitTrackCloudSync.Remote(FitTrackCloudSync.Record(k,if(j.getBoolean("deleted"))null else j.getJSONObject("payload").toString()),revision),k)}
            else->error("Unexpected cloud response")
        }
    }
}
