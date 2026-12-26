package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class FitTrackCloudSyncTest{
    private val account="11111111-1111-4111-8111-111111111111"
    private val scope="https://abcdefghijklmnopqrst.supabase.co"
    private val key=FitTrackCloudSync.Key("local_logs","one")
    private fun record(value:Int)=FitTrackCloudSync.Record(key,"{\"value\":$value}")
    private class Memory(var state:FitTrackCloudSync.State):FitTrackCloudSync.Journal{
        override fun load()=state
        override fun save(state:FitTrackCloudSync.State){this.state=state}
    }
    private class Store(var items:MutableMap<FitTrackCloudSync.Key,FitTrackCloudSync.Record> = mutableMapOf()):FitTrackCloudSync.LocalStore{
        override fun read()=items.toMap()
        override fun merge(expected:Map<FitTrackCloudSync.Key,FitTrackCloudSync.Record?>,incoming:List<FitTrackCloudSync.Record>):Boolean{
            if(expected.any{(k,v)->items[k]!=v})return false
            incoming.forEach{if(it.deleted)items.remove(it.key)else items[it.key]=it};return true
        }
    }
    private class Server(override val account:String,override val scope:String):FitTrackCloudSync.Transport{
        var rev=0L;var dropResponse=false;var calls=0
        val records=linkedMapOf<FitTrackCloudSync.Key,FitTrackCloudSync.Remote>()
        val receipts=linkedMapOf<String,FitTrackCloudSync.Receipt>()
        override fun pull(after:Long,limit:Int)=records.values.filter{it.revision>after}.sortedBy{it.revision}.take(limit)
        override fun push(batch:List<FitTrackCloudSync.Mutation>):FitTrackCloudSync.PushResult{
            calls++
            for(m in batch){if(m.operationId !in receipts&&m.baseRevision!=(records[m.record.key]?.revision?:0))
                return FitTrackCloudSync.PushResult.Stale(records[m.record.key],m.record.key)}
            val result=batch.map{m->receipts[m.operationId]?:FitTrackCloudSync.Receipt(m.operationId,++rev).also{
                records[m.record.key]=FitTrackCloudSync.Remote(m.record,it.revision);receipts[m.operationId]=it}}
            if(dropResponse){dropResponse=false;error("Lost response")}
            return FitTrackCloudSync.PushResult.Applied(result)
        }
    }
    private fun memory(consent:Boolean=true)=Memory(FitTrackCloudSync.State(account,scope,optedIn=consent))
    @Test fun migrationUploadsExistingOnceAndOtherDeviceRestores(){
        val a=Store(mutableMapOf(key to record(5)));val server=Server(account,scope);val j=memory()
        assertEquals(1,FitTrackCloudSync.run(j,a,server).sent)
        assertEquals(0,FitTrackCloudSync.run(j,a,server).sent)
        assertEquals(1L,server.rev)
        val b=Store();val j2=memory()
        assertEquals(1,FitTrackCloudSync.run(j2,b,server).received)
        assertEquals(a.items,b.items)
    }
    @Test fun timeoutAfterServerCommitRetriesSameUuid(){
        val a=Store(mutableMapOf(key to record(5)));val s=Server(account,scope);val j=memory()
        s.dropResponse=true
        try{FitTrackCloudSync.run(j,a,s);fail("Expected transient error")}catch(_:IllegalStateException){}
        val operation=j.state.outbox.single().operationId
        assertEquals(1,s.receipts.size);assertTrue(s.receipts.containsKey(operation))
        assertEquals(1,FitTrackCloudSync.run(j,a,s).sent)
        assertEquals(1L,s.rev);assertTrue(j.state.outbox.isEmpty())
    }
    @Test fun conflictNeverOverwritesDivergentLocalData(){
        val a=Store(mutableMapOf(key to record(5)));val b=Store();val s=Server(account,scope)
        val ja=memory();val jb=memory()
        FitTrackCloudSync.run(ja,a,s);FitTrackCloudSync.run(jb,b,s)
        a.items[key]=record(6);FitTrackCloudSync.run(ja,a,s)
        b.items[key]=record(7)
        val result=FitTrackCloudSync.run(jb,b,s)
        assertEquals(1,result.conflicts.size);assertEquals(record(7),b.items[key]);assertEquals(record(6),s.records[key]?.record)
    }
    @Test fun localDeletionCreatesTombstoneOnlyAfterKnownBase(){
        val a=Store(mutableMapOf(key to record(1)));val s=Server(account,scope);val j=memory()
        FitTrackCloudSync.run(j,a,s);a.items.clear();FitTrackCloudSync.run(j,a,s)
        assertTrue(s.records.getValue(key).record.deleted);assertEquals(2L,s.rev)
    }
    @Test fun noConsentOrWrongAccountNeverCallsNetwork(){
        val a=Store(mutableMapOf(key to record(1)));val s=Server(account,scope)
        try{FitTrackCloudSync.run(memory(false),a,s);fail()}catch(_:IllegalArgumentException){}
        try{FitTrackCloudSync.run(memory(),a,Server(UUID.randomUUID().toString(),scope));fail()}catch(_:IllegalArgumentException){}
        assertEquals(0,s.calls)
    }
}
