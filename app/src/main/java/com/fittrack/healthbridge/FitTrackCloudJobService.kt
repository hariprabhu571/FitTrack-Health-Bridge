package com.fittrack.healthbridge

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Periodic, best-effort cloud sync. User must explicitly enable first.
 * No startup uploads; Android schedules when connected and may defer battery work. */
internal object FitTrackCloudSchedule{
    private const val JOB_ID=0x4654434c
    fun start(context:Context){
        val app=context.applicationContext
        if(BuildConfig.FITTRACK_CLOUD_URL.isBlank()||BuildConfig.FITTRACK_CLOUD_PUBLISHABLE_KEY.isBlank())return
        val scheduler=app.getSystemService(JobScheduler::class.java)
        val job=JobInfo.Builder(JOB_ID,ComponentName(app,FitTrackCloudJobService::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(60*60*1000L)
            .setPersisted(true).build()
        check(scheduler.schedule(job)==JobScheduler.RESULT_SUCCESS){"Periodic sync unavailable"}
    }
    fun stop(context:Context){context.getSystemService(JobScheduler::class.java).cancel(JOB_ID)}
}
class FitTrackCloudJobService:JobService(){
    private val executor=Executors.newSingleThreadExecutor()
    @Volatile private var generation=0
    private var future:Future<*>?=null
    override fun onStartJob(params:JobParameters):Boolean{
        val token=++generation
        future=executor.submit{
            try{
                if(!Demo.current(applicationContext)&&BuildConfig.FITTRACK_CLOUD_URL.isNotBlank()&&BuildConfig.FITTRACK_CLOUD_PUBLISHABLE_KEY.isNotBlank()){
                    val controller=FitTrackCloudController(applicationContext,BuildConfig.FITTRACK_CLOUD_URL,BuildConfig.FITTRACK_CLOUD_PUBLISHABLE_KEY)
                    val status=controller.status()
                    if(status.enabled&&status.connected)controller.syncOnce()
                    else FitTrackCloudSchedule.stop(applicationContext)
                }
            }catch(_:Exception){ /* Persisted outbox and next periodic run handle transient failures. */ }
            finally{if(token==generation)jobFinished(params,false)}
        }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{
        generation++;future?.cancel(true);future=null
        return true
    }
    override fun onDestroy(){generation++;future?.cancel(true);executor.shutdownNow();super.onDestroy()}
}
