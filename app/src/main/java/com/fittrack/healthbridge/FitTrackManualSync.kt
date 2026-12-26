package com.fittrack.healthbridge

import android.app.Activity
import android.content.Context
import android.widget.Toast
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Shared manual refresh, independent of the page the user is viewing.
 * Uses the existing read-only Health Connect importer and only an already-consented,
 * already-signed-in cloud account. Never signs in, starts a scale scan or uploads
 * Health Connect cache data. Header indicators are weakly held across navigation. */
internal object FitTrackManualSync {
    interface Indicator { fun showRunning(value:Boolean) }
    private val active=AtomicBoolean(false)
    val running:Boolean get()=active.get()
    private val indicators=mutableListOf<WeakReference<Indicator>>()
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)

    // Registration and all visual callbacks run on Android's main thread.
    fun observe(indicator:Indicator){
        indicators.removeAll{it.get()==null}
        indicators.add(WeakReference(indicator))
        indicator.showRunning(running)
    }
    private fun updateIndicators(){
        val iterator=indicators.iterator()
        while(iterator.hasNext()){
            val indicator=iterator.next().get()
            if(indicator==null)iterator.remove() else indicator.showRunning(running)
        }
    }
    fun start(activity:Activity,onFinished:(()->Unit)?=null){
        if(activity.isFinishing||activity.isDestroyed)return
        if(Demo.enabled(activity)||Demo.current(activity.applicationContext)){Demo.blocked(activity);return}
        if(FitTrackSync.refreshInProgress||!active.compareAndSet(false,true)){
            Toast.makeText(activity,"Sync already running",Toast.LENGTH_SHORT).show()
            return
        }
        updateIndicators()
        val app=activity.applicationContext
        val owner=WeakReference(activity)
        scope.launch{
            try{
                val result=try{withContext(Dispatchers.IO){refreshReal(app)}}catch(_:Exception){"Sync could not finish; your local records remain available."}
                Toast.makeText(app,result,Toast.LENGTH_LONG).show()
            }finally{
                active.set(false);updateIndicators()
                owner.get()?.takeIf{!it.isFinishing&&!it.isDestroyed&&!Demo.current(app)}?.let{runCatching{onFinished?.invoke()}}
            }
        }
    }
    private suspend fun refreshReal(app:Context):String{
        if(Demo.current(app))return "Real sync unavailable in demo"
        // Existing importer retains the same cached Health Connect domains, writer
        // selection, priorities and permission checks; no extra source is inferred.
        val local=runCatching{FitTrackSync.refresh(app,30)}.getOrElse{"Health Connect refresh failed; retained cached records"}
        FitTrackData(app).set("sync_status",local)
        if(Demo.current(app))return "Local refresh checked. Cloud sync skipped in demo."
        val cloud=when{
            BuildConfig.FITTRACK_CLOUD_URL.isBlank()||BuildConfig.FITTRACK_CLOUD_PUBLISHABLE_KEY.isBlank()->"Cloud sync not configured"
            else->runCatching{
                val controller=FitTrackCloudController(app,BuildConfig.FITTRACK_CLOUD_URL,BuildConfig.FITTRACK_CLOUD_PUBLISHABLE_KEY)
                val status=controller.status()
                when{
                    !status.enabled->"Cloud sync off"
                    !status.connected->"Cloud sign-in needed"
                    else->{
                        val result=controller.syncOnce() // rechecks opt-in and bound account under its global lock
                        if(result.conflicts.isNotEmpty())"Cloud: ${result.conflicts.size} conflicts; review settings"
                        else "Cloud: ${result.sent} sent, ${result.received} received"
                    }
                }
            }.getOrElse{"Cloud sync could not finish; local records retained"}
        }
        return "$local • $cloud"
    }
}
