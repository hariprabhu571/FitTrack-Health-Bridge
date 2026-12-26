package com.fittrack.healthbridge

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject

/** Application-wide cache for public illustration bytes only; demo and real
 * workouts share the same artwork, not their separate health/log records. */
internal class WorkoutMediaManager private constructor(context:Context){
    private val app=context.applicationContext
    private val prefs=app.getSharedPreferences("workout_public_media_preferences",Context.MODE_PRIVATE)
    private val worker=Executors.newFixedThreadPool(2)
    private val main=Handler(Looper.getMainLooper())
    private val cache by lazy{WorkoutMediaCache(File(app.cacheDir,"fittrack-public-workout-media"),
        prefs.getLong("limit",WorkoutMediaProtocol.DEFAULT_CACHE_BYTES))}
    private val index by lazy{
        app.assets.open("workout/media-release.json").bufferedReader(Charsets.UTF_8).use{WorkoutMediaProtocol.Index(JSONObject(it.readText()))}
    }
    /** Only one fetch per media digest is in flight. No history, profile, or
     * user data is ever supplied to the network transport. */
    private val flights=mutableMapOf<Pair<Long,String>,MutableList<(Result<WorkoutMediaCache.Lease>)->Unit>>()
    private val cacheEpoch=AtomicLong(0)
    private val clearanceLock=Any()
    fun request(id:String,callback:(Result<WorkoutMediaCache.Lease>)->Unit){
        val epoch=cacheEpoch.get()
        // Lazy index parse, SHA checks, disk and network all stay off the UI thread.
        worker.execute{
            if(epoch!=cacheEpoch.get()){main.post{callback(Result.failure(IllegalStateException("Animation cache was cleared")))};return@execute}
            val entry=try{index.entry(id)}catch(t:Throwable){main.post{callback(Result.failure(t))};return@execute}
            val hit=runCatching{cache.cached(entry)}.getOrNull()
            if(hit!=null){main.post{callback(Result.success(hit))};return@execute}
            val key=epoch to entry.sha
            val owner=synchronized(flights){
                val waiting=flights[key]
                if(waiting!=null){waiting.add(callback);false}else{flights[key]=mutableListOf(callback);true}
            }
            if(!owner)return@execute
            // Keep initial lease until every listener obtains its own lease.
            val loaded=runCatching{
                cache.cached(entry)?:run{
                    val bytes=WorkoutMediaDownloader().fetch(entry)
                    synchronized(clearanceLock){
                        check(epoch==cacheEpoch.get()){"Animation cache was cleared during download"}
                        cache.install(entry,bytes)
                    }
                }
            }
            val waiting=synchronized(flights){flights.remove(key).orEmpty()}
            val first=loaded.getOrNull()
            if(first==null)waiting.forEach{listener->main.post{listener(Result.failure(loaded.exceptionOrNull()?:IllegalStateException("Animation unavailable")))}}
            else{
                for(listener in waiting){
                    val lease=runCatching{cache.cached(entry)?:throw IllegalStateException("Animation not cached")}
                    main.post{listener(lease)}
                }
                first.close()
            }
        }
    }
    fun release(lease:WorkoutMediaCache.Lease){worker.execute{lease.close()}}
    data class Usage(val bytes:Long,val limit:Long)
    fun usage(callback:(Result<Usage>)->Unit)=worker.execute{
        val value=runCatching{Usage(cache.bytes(),cache.limitBytes())};main.post{callback(value)}
    }
    fun setLimit(bytes:Long,callback:(Result<Usage>)->Unit)=worker.execute{
        val value=runCatching{
            cache.setLimit(bytes)
            prefs.edit().putLong("limit",cache.limitBytes()).apply()
            Usage(cache.bytes(),cache.limitBytes())
        };main.post{callback(value)}
    }
    fun clear(callback:(Result<Usage>)->Unit){
        cacheEpoch.incrementAndGet()
        worker.execute{
            val value=runCatching{synchronized(clearanceLock){cache.clear();Usage(cache.bytes(),cache.limitBytes())}};main.post{callback(value)}
        }
    }
    companion object{
        @Volatile private var singleton:WorkoutMediaManager?=null
        fun get(context:Context):WorkoutMediaManager=singleton?:synchronized(this){singleton?:WorkoutMediaManager(context).also{singleton=it}}
    }
}
