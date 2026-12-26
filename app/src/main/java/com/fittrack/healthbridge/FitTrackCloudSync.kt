package com.fittrack.healthbridge

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Cloud sidecar protocol; existing app stores remain authoritative.
 * The transport never sends an owner_id; the authenticated server assigns it.
 */
internal object FitTrackCloudSync {
    val collections=setOf("local_logs","workout_routines","workout_sessions","habits","habit_checks",
        "habit_amounts","scale_records","tape_records","goals","profile","sync_days")
    data class Key(val collection:String,val id:String){
        init{require(collection in collections&&id.isNotBlank()&&id.length<=200)}
        fun json()=JSONObject().put("collection",collection).put("record_id",id)
    }
    data class Record(val key:Key,val payload:String?){
        init{payload?.let{require(JSONObject(it).toString().toByteArray(Charsets.UTF_8).size<=500_000)}}
        val deleted get()=payload==null
    }
    data class Remote(val record:Record,val revision:Long){init{require(revision>0)}}
    data class Mutation(val operationId:String,val record:Record,val baseRevision:Long){
        init{require(UUID.fromString(operationId).toString()==operationId&&baseRevision>=0)}
        fun json()=record.key.json().put("operation_id",operationId).put("base_revision",baseRevision)
            .put("deleted",record.deleted).put("payload",record.payload?.let(::JSONObject)?:JSONObject.NULL)
    }
    data class Receipt(val operationId:String,val revision:Long)
    data class Conflict(val key:Key,val local:Record?,val server:Remote?)
    sealed interface PushResult{
        data class Applied(val receipts:List<Receipt>):PushResult
        data class Stale(val current:Remote?,val key:Key):PushResult
    }
    data class State(
        val account:String,
        val scope:String,
        val optedIn:Boolean=false,
        val cursor:Long=0,
        /** Known cloud base per key, distinct from user's current local state. */
        val known:Map<Key,Remote> = emptyMap(),
        /** Persisted immutable mutations; retry the identical UUID and body after loss of response. */
        val outbox:List<Mutation> = emptyList()
    ){
        init{require(UUID.fromString(account).toString()==account&&scope.startsWith("https://")&&cursor>=0)}
    }
    interface Journal{
        fun load():State?
        /** Return only after atomically writing the state to durable local storage. */
        fun save(state:State)
    }
    interface Transport{
        val account:String
        val scope:String
        fun pull(after:Long,limit:Int):List<Remote>
        fun push(batch:List<Mutation>):PushResult
    }
    interface LocalStore{
        /** Real current values only, including all prior saved records, without demo or active secrets. */
        fun read():Map<Key,Record>
        /** Compare-and-apply all changes only if local expected values still match.
         * For original shared-preference stores, this must execute under the UI write lock;
         * return false without changes if unsupported, changed or if a deletion needs review. */
        fun merge(expected:Map<Key,Record?>,incoming:List<Record>):Boolean
    }
    data class Outcome(val sent:Int,val received:Int,val conflicts:List<Conflict>)
    private fun same(a:Record?,b:Record?):Boolean{
        if(a==null||b==null)return (a==null||a.deleted)&&(b==null||b.deleted)
        if(a.deleted||b.deleted)return a.deleted==b.deleted
        return canonical(JSONObject(requireNotNull(a.payload)))==canonical(JSONObject(requireNotNull(b.payload)))
    }
    private fun canonical(v:Any?):String=when(v){
        is JSONObject->v.keys().asSequence().sorted().joinToString(",","{","}"){JSONObject.quote(it)+":"+canonical(v.get(it))}
        is JSONArray->(0 until v.length()).joinToString(",","[","]"){canonical(v.get(it))}
        is Number->v.toString().toBigDecimal().stripTrailingZeros().toPlainString()
        is String->JSONObject.quote(v)
        null,JSONObject.NULL->"null"
        else->v.toString()
    }

    /** Sync only on explicit consent and exact bound account/project.
     * Remote cursor advances only after guarded application or an explicit durable local conflict report.
     * This initial version stops on conflicts rather than silently selecting last writer.
     */
    @Synchronized
    fun run(journal:Journal,local:LocalStore,api:Transport,maxPages:Int=20):Outcome{
        var state=requireNotNull(journal.load()){"Enable cloud sync first"}
        require(state.optedIn&&state.account==api.account&&state.scope==api.scope){"Cloud account consent mismatch"}
        require(maxPages in 1..100)
        var sent=0;var received=0
        // Retry already persisted batches first. The server records idempotent UUID receipts.
        fun sendBatch():Outcome?{
            if(state.outbox.isEmpty())return null
            val batch=state.outbox
            return when(val result=api.push(batch)){
                is PushResult.Stale->Outcome(sent,received,listOf(Conflict(result.key,local.read()[result.key],result.current)))
                is PushResult.Applied->{
                    require(result.receipts.size==batch.size&&result.receipts.map{it.operationId}.toSet()==batch.map{it.operationId}.toSet())
                    require(result.receipts.all{it.revision>0})
                    val bases=state.known.toMutableMap()
                    batch.forEach{m->val receipt=result.receipts.single{it.operationId==m.operationId};bases[m.record.key]=Remote(m.record,receipt.revision)}
                    state=state.copy(known=bases,outbox=emptyList());journal.save(state);sent+=batch.size;null
                }
            }
        }
        sendBatch()?.let{return it}
        // Pull before detecting local changes; do not duplicate data from the initial migration.
        var fullyPulled=false
        for(pageIndex in 0 until maxPages){
            val page=api.pull(state.cursor,100)
            require(page.size<=100&&page.map{it.revision}.zipWithNext().all{(a,b)->b>a}&&page.all{it.revision>state.cursor})
            if(page.isEmpty()){fullyPulled=true;break}
            val snapshot=local.read()
            val incoming=mutableListOf<Record>()
            val expected=linkedMapOf<Key,Record?>()
            val bases=state.known.toMutableMap()
            val conflicts=mutableListOf<Conflict>()
            page.forEach{r->
                val key=r.record.key;val actual=snapshot[key];val base=bases[key]
                if(base!=null&&base.revision>=r.revision)return@forEach
                val localChanged=!same(actual,base?.record)
                if(localChanged&&!same(actual,r.record)){
                    conflicts+=Conflict(key,actual,r)
                }else{
                    if(!same(actual,r.record)){incoming+=r.record;expected[key]=actual}
                    bases[key]=r
                }
            }
            if(conflicts.isNotEmpty())return Outcome(sent,received,conflicts)
            if(incoming.isNotEmpty()&&!local.merge(expected,incoming)){
                return Outcome(sent,received,incoming.map{Conflict(it.key,local.read()[it.key],bases[it.key])})
            }
            state=state.copy(cursor=page.last().revision,known=bases)
            journal.save(state);received+=incoming.size
        }
        if(!fullyPulled)return Outcome(sent,received,emptyList())
        // A new or edited local item becomes an outbox record; deleted known items become tombstones.
        // No remote record can be removed without it previously appearing in the local store/base.
        val latest=local.read()
        val candidates=(latest.keys+state.known.keys).sortedWith(compareBy<Key>{it.collection}.thenBy{it.id}).mapNotNull{key->
            val current=latest[key]?:Record(key,null)
            val base=state.known[key]
            if(same(current,base?.record))null else Mutation(UUID.randomUUID().toString(),current,base?.revision?:0)
        }
        // One bounded atomic batch; subsequent invocation resumes remaining local changes.
        var bytes=2
        val batch=candidates.takeWhile{m->
            val size=m.json().toString().toByteArray(Charsets.UTF_8).size+1
            if(bytes+size>900_000)false else{bytes+=size;true}
        }.take(100)
        if(batch.isNotEmpty()){
            state=state.copy(outbox=batch);journal.save(state)
            sendBatch()?.let{return it}
        }
        return Outcome(sent,received,emptyList())
    }
}
