package com.fittrack.healthbridge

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

/** Keystore-bound, encrypted sidecar. Do not store tokens in backup JSON or logs.
 * Keystore key deletion invalidates ciphertext; never silently resets sync state. */
internal class FitTrackCloudJournal(context:Context):FitTrackCloudSync.Journal{
    private val prefs=context.applicationContext.getSharedPreferences("fittrack_cloud_private_v1",Context.MODE_PRIVATE)
    private val alias="fittrack_cloud_private_v1"
    private fun key(create:Boolean):SecretKey{
        val ks=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        (ks.getKey(alias,null) as? SecretKey)?.let{return it}
        check(create){"Cloud journal key unavailable; reconnect only after recovery"}
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply{
            init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
        }.generateKey()
    }
    private fun encrypt(name:String,plain:String):String{
        val c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,key(true))
        c.updateAAD(name.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(c.iv+c.doFinal(plain.toByteArray(Charsets.UTF_8)),Base64.NO_WRAP)
    }
    private fun decrypt(name:String,raw:String):String{
        val bytes=Base64.decode(raw,Base64.NO_WRAP);require(bytes.size>28)
        val c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.DECRYPT_MODE,key(false),GCMParameterSpec(128,bytes.copyOfRange(0,12)))
        c.updateAAD(name.toByteArray(Charsets.UTF_8))
        return c.doFinal(bytes.copyOfRange(12,bytes.size)).toString(Charsets.UTF_8)
    }
    private fun get(name:String)=prefs.getString(name,null)?.let{decrypt(name,it)}
    private fun set(name:String,value:String)=check(prefs.edit().putString(name,encrypt(name,value)).commit())
    private fun key(j:JSONObject)=FitTrackCloudSync.Key(j.getString("collection"),j.getString("record_id"))
    private fun record(j:JSONObject)=FitTrackCloudSync.Record(key(j),if(j.getBoolean("deleted"))null else j.getJSONObject("payload").toString())
    private fun json(r:FitTrackCloudSync.Record)=r.key.json().put("deleted",r.deleted).put("payload",r.payload?.let(::JSONObject)?:JSONObject.NULL)
    override fun load():FitTrackCloudSync.State?=get("journal")?.let{
        val j=JSONObject(it);val known=j.getJSONArray("known");val out=j.getJSONArray("outbox")
        FitTrackCloudSync.State(j.getString("account"),j.getString("scope"),j.getBoolean("consent"),j.getLong("cursor"),
            (0 until known.length()).associate{i->val row=known.getJSONObject(i);val r=record(row);r.key to FitTrackCloudSync.Remote(r,row.getLong("revision"))},
            (0 until out.length()).map{i->val row=out.getJSONObject(i);FitTrackCloudSync.Mutation(row.getString("operation_id"),record(row),row.getLong("base_revision"))})
    }
    override fun save(state:FitTrackCloudSync.State){
        set("journal",JSONObject().put("account",state.account).put("scope",state.scope).put("consent",state.optedIn).put("cursor",state.cursor)
            .put("known",JSONArray(state.known.values.map{json(it.record).put("revision",it.revision)}))
            .put("outbox",JSONArray(state.outbox.map{it.json()})).toString())
    }
    /** Explicit initial account binding; never rebind a journal containing prior user records. */
    fun enable(account:String,scope:String){
        val previous=load()
        require(previous==null||(previous.account==account&&previous.scope==scope)){"Disconnect and review existing cloud account first"}
        save(previous?.copy(optedIn=true)?:FitTrackCloudSync.State(account,scope,optedIn=true))
    }
    /** Remote records and local health histories are never removed here. */
    fun pause(){load()?.let{save(it.copy(optedIn=false))};check(prefs.edit().remove("session").commit())}
    fun saveSession(session:FitTrackCloudApi.Session){
        val state=requireNotNull(load());require(state.optedIn&&state.account==session.account&&state.scope==session.scope)
        set("session",JSONObject().put("account",session.account).put("scope",session.scope)
            .put("access",session.accessToken).put("refresh",session.refreshToken).put("expires",session.expiresAt).toString())
    }
    fun recordStatus(conflicts:Int,error:Boolean,completed:Boolean){
        val prev=get("status")?.let(::JSONObject)?:JSONObject()
        prev.put("conflicts",conflicts).put("error",error)
        if(completed)prev.put("lastSyncMillis",System.currentTimeMillis())
        set("status",prev.toString())
    }
    fun statusRecord():JSONObject=get("status")?.let(::JSONObject)?:JSONObject()
    fun session():FitTrackCloudApi.Session?=get("session")?.let{
        val j=JSONObject(it);FitTrackCloudApi.Session(j.getString("account"),j.getString("scope"),j.getString("access"),j.getString("refresh"),j.getLong("expires"))
    }
}
