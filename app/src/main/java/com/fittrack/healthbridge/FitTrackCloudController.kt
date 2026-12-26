package com.fittrack.healthbridge

import android.content.Context
import android.os.Looper

/** Called by the eventual Cloud Sync settings entry point, never on app startup.
 * Network methods must run on background executor; render only non-sensitive outcome counts.
 * Existing app data remains usable when disconnected, API rate-limited or free project paused. */
internal class FitTrackCloudController(context:Context,private val url:String,private val publishableKey:String){
    private val app=context.applicationContext
    private val callerDemo=(context as? DemoSession)?.demoSession==true
    private val journal=FitTrackCloudJournal(app)
    companion object{private val globalLock=Any()}
    private fun guard(){check(Looper.myLooper()!=Looper.getMainLooper());check(!Thread.currentThread().isInterrupted);check(!callerDemo&&!Demo.current(app)){"Exit demo before enabling cloud sync"}}
    data class CloudStatus(val enabled:Boolean,val connected:Boolean,val pending:Int,val conflicts:Int,val lastSyncMillis:Long?,val bound:Boolean,val lastError:String?)
    @Synchronized fun status():CloudStatus{
        guard();val s=journal.load();val metrics=journal.statusRecord();val session=journal.session()
        return CloudStatus(s?.optedIn==true,session!=null&&s?.optedIn==true,s?.outbox?.size?:-1,
            metrics.optInt("conflicts",-1),metrics.optLong("lastSyncMillis").takeIf{it>0},s!=null,
            if(metrics.optBoolean("error"))"A cloud sync attempt did not complete." else null)
    }
    fun previewLocalCount():Int{guard();return FitTrackCloudLocalStore(app).read().size}
    @Synchronized fun signUp(email:String,password:String):FitTrackCloudApi.SignUpResult{
        guard();return FitTrackCloudApi(url,publishableKey).signUp(email,password)
    }
    /** Confirm consent in UI before calling. Password is not persisted. Account creation uses
     * Supabase account policy separately; do not use owner's dashboard credentials. */
    fun connectExistingAccount(email:String,password:String,consent:Boolean)=synchronized(globalLock){
        guard();require(consent){"Cloud sync requires explicit consent"}
        val api=FitTrackCloudApi(url,publishableKey)
        val session=api.signIn(email,password)
        journal.enable(session.account,session.scope);journal.saveSession(session)
        // Scheduled after explicit consent and successful auth only; manual sync remains available if OS refuses scheduling.
        runCatching{FitTrackCloudSchedule.start(app)}
        Unit
    }
    fun syncOnce():FitTrackCloudSync.Outcome=synchronized(globalLock){
        guard()
        try {
            val state=requireNotNull(journal.load());check(state.optedIn)
            val session=requireNotNull(journal.session());require(session.account==state.account&&session.scope==state.scope)
            val api=FitTrackCloudApi(url,publishableKey,session)
            if(session.expiresAt<=System.currentTimeMillis()/1000+60)journal.saveSession(api.refresh())
            // Recheck mode at each network operation; adapter performs guarded UI-thread reads/merges.
            val guarded=object:FitTrackCloudSync.Transport{
                override val account get()=api.account
                override val scope get()=api.scope
                override fun pull(after:Long,limit:Int):List<FitTrackCloudSync.Remote>{guard();return api.pull(after,limit)}
                override fun push(batch:List<FitTrackCloudSync.Mutation>):FitTrackCloudSync.PushResult{guard();return api.push(batch)}
            }
            FitTrackCloudSync.run(journal,FitTrackCloudLocalStore(app),guarded).also{
                journal.recordStatus(it.conflicts.size,false,it.conflicts.isEmpty())
            }
        }catch(e:Exception){
            journal.recordStatus(-1,true,false);throw IllegalStateException("Cloud sync did not complete. Local data is unchanged or safely preserved; retry after checking connection.")
        }
    }
    fun disconnect()=synchronized(globalLock){guard();FitTrackCloudSchedule.stop(app);journal.pause();Unit}
    fun pause()=disconnect()
}
