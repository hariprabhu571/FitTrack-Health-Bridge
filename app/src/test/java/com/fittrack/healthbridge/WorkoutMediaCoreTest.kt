package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import java.net.URI

class WorkoutMediaCoreTest {
    @get:Rule val temp=TemporaryFolder()
    private val pack=ByteArray(128){it.toByte()}
    private val bytes=pack.copyOfRange(12,32)
    private fun entry(id:String="bench-press",data:ByteArray=bytes)=WorkoutMediaProtocol.Entry(
        id,"fittrack-workout-media-v1-0123456789abcdef","workout-pack-001.zip",
        pack.size,WorkoutMediaProtocol.sha(pack),12,data.size,WorkoutMediaProtocol.sha(data),"themed",false)
    private class Resp(override val code:Int,private val data:ByteArray,private val headers:Map<String,String>):WorkoutMediaResponse{
        override val stream=ByteArrayInputStream(data)
        override fun header(name:String)=headers[name]
        override fun close(){stream.close()}
    }
    private fun range(data:ByteArray=bytes,header:String="bytes 12-31/128",length:String=data.size.toString())=
        Resp(206,data,mapOf("Content-Range" to header,"Content-Length" to length))
    private fun whole(data:ByteArray=pack)=Resp(200,data,mapOf("Content-Length" to data.size.toString()))

    @Test fun exactRangeChecksHashAndNeverRequestsHealthData(){
        val e=entry()
        val d=WorkoutMediaDownloader(WorkoutMediaTransport{url,r->
            assertTrue(url.startsWith(WorkoutMediaProtocol.REPOSITORY_ROOT))
            assertFalse(url.contains(e.id));assertEquals("bytes=12-31",r)
            range()
        })
        assertArrayEquals(bytes,d.fetch(e))
    }
    @Test fun ignoredRangeUsesBoundedVerifiedWholePack(){
        val d=WorkoutMediaDownloader(WorkoutMediaTransport{_,_->whole()})
        assertArrayEquals(bytes,d.fetch(entry()))
    }
    @Test fun rangeRejectedRetriesFullPublicPackOnce(){
        val calls=mutableListOf<String?>()
        val d=WorkoutMediaDownloader(WorkoutMediaTransport{_,r->
            calls.add(r)
            if(r!=null)Resp(416,ByteArray(0),emptyMap())else whole()
        })
        assertArrayEquals(bytes,d.fetch(entry()))
        assertEquals(listOf("bytes=12-31",null),calls)
    }
    @Test fun corruptedRangeAndPackRejected(){
        val e=entry()
        assertThrows(IllegalArgumentException::class.java){WorkoutMediaDownloader(WorkoutMediaTransport{_,_->range(ByteArray(20))}).fetch(e)}
        assertThrows(IllegalArgumentException::class.java){WorkoutMediaDownloader(WorkoutMediaTransport{_,_->whole(ByteArray(128))}).fetch(e)}
    }
    @Test fun incorrectRangeInterruptedAndOversizedResponsesRejected(){
        val e=entry()
        assertThrows(IllegalArgumentException::class.java){WorkoutMediaDownloader(WorkoutMediaTransport{_,_->range(header="bytes 0-19/128")}).fetch(e)}
        assertThrows(IllegalArgumentException::class.java){WorkoutMediaDownloader(WorkoutMediaTransport{_,_->range(bytes.copyOf(19),length="20")}).fetch(e)}
        assertThrows(IllegalArgumentException::class.java){WorkoutMediaDownloader(WorkoutMediaTransport{_,_->range(bytes+1.toByte(),length="20")}).fetch(e)}
    }
    @Test fun redirectAllowlistRejectsSecretsCleartextAndOtherServers(){
        assertTrue(WorkoutGithubTransport.allowed(URI("https://github.com/owner/repo/releases/download/tag/asset.zip")))
        assertTrue(WorkoutGithubTransport.allowed(URI("https://release-assets.githubusercontent.com/name?signature=x")))
        for(value in listOf("http://github.com/file","https://evil.com/file","https://github.com.evil.com/file","https://user@github.com/file","https://github.com:8000/file","https://github.com/file#fragment")){
            assertFalse(WorkoutGithubTransport.allowed(URI(value)))
        }
    }
    @Test fun atomicInstallOfflineHitCorruptionAndClearDoNotTouchLogs(){
        val dir=temp.newFolder("media")
        val logs=File(dir.parentFile,"workout-logs.json").apply{writeText("private records")}
        val cache=WorkoutMediaCache(dir)
        val e=entry()
        assertNull(cache.cached(e))
        val lease=cache.install(e,bytes)
        assertArrayEquals(bytes,lease.file.readBytes())
        assertFalse(dir.listFiles().orEmpty().any{it.name.endsWith(".part")})
        val pinned=cache.cached(e)!!
        cache.clear()
        assertTrue(lease.file.exists())
        lease.close();assertTrue(pinned.file.exists());pinned.close();assertFalse(pinned.file.exists())
        val again=cache.install(e,bytes);again.close()
        again.file.writeBytes(ByteArray(bytes.size))
        assertNull(cache.cached(e));assertFalse(again.file.exists())
        assertEquals("private records",logs.readText())
    }
    @Test fun invalidBytesNeverInstallAnyFile(){
        val dir=temp.newFolder("bad")
        val cache=WorkoutMediaCache(dir)
        assertThrows(IllegalArgumentException::class.java){cache.install(entry(),ByteArray(20))}
        assertEquals(0L,cache.bytes())
        assertEquals(0,dir.listFiles().orEmpty().size)
    }
    @Test fun cacheDefaultsBoundedAndLruEvictionKeepsLeasedAnimation(){
        val dir=temp.newFolder("bounded")
        val cache=WorkoutMediaCache(dir,Long.MAX_VALUE)
        assertEquals(200_000_000L,cache.limitBytes())
        val pinned=cache.install(entry(),bytes)
        fun sparse(name:Char,bytes:Long,last:Long):File{
            val f=File(dir,name.toString().repeat(64)+".webp")
            RandomAccessFile(f,"rw").use{it.setLength(bytes)}
            assertTrue(f.setLastModified(last))
            return f
        }
        val old=sparse('a',80_000_000,1000)
        val next=sparse('b',70_000_000,2000)
        val recent=sparse('c',30_000_000,3000)
        cache.setLimit(100_000_000L)
        assertFalse(old.exists());assertTrue(recent.exists());assertTrue(pinned.file.exists())
        assertTrue(cache.bytes()<=100_000_000L)
        cache.setLimit(1)
        assertEquals(100_000_000L,cache.limitBytes())
        pinned.close()
        cache.clear()
        assertEquals(0L,cache.bytes());assertFalse(next.exists())
        assertEquals(100_000_000L,WorkoutMediaCache(temp.newFolder("default")).limitBytes())
    }
    @Test fun invalidIdentifierOrPackOffsetNeverFormsRequest(){
        assertThrows(IllegalArgumentException::class.java){entry("../profile")}
        assertThrows(IllegalArgumentException::class.java){entry(data=ByteArray(200))}
    }
}
