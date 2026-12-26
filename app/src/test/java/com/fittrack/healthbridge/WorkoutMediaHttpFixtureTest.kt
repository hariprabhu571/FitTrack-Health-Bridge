package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

/**
 * Real loopback HTTP fixture for the pure JVM media downloader.
 * Production URL/HTTPS redirect policy is NOT overridden in the app. Only
 * this JVM test injects a transport mapping the pinned public pack URL to a
 * loopback server. No real endpoint, user account, secret or record is used.
 */
class WorkoutMediaHttpFixtureTest {
    @get:Rule val temp=TemporaryFolder()
    private val pack=ByteArray(128){it.toByte()}
    private val bytes=pack.copyOfRange(12,32)
    private fun entry()=WorkoutMediaProtocol.Entry(
        "bench-press","fittrack-workout-media-v1-0123456789abcdef",
        "workout-pack-001.zip",pack.size,WorkoutMediaProtocol.sha(pack),
        12,bytes.size,WorkoutMediaProtocol.sha(bytes),"themed",false)
    private data class Request(val method:String,val path:String,val headers:Map<String,String>)
    private data class Reply(val code:Int,val bytes:ByteArray,val length:Int=bytes.size,val range:String?=null)

    private class Fixture(private val replies:List<Reply>):Closeable{
        private val server=ServerSocket(0,8,InetAddress.getByName("127.0.0.1")).apply{soTimeout=5000}
        private val failure=AtomicReference<Throwable?>()
        private val requests=mutableListOf<Request>()
        private val thread=Thread({
            try{
                for(reply in replies)server.accept().use{socket->
                    socket.soTimeout=5000
                    val reader=socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                    val start=reader.readLine().split(" ")
                    require(start.size==3)
                    val headers=linkedMapOf<String,String>()
                    while(true){
                        val line=reader.readLine()?:throw IllegalStateException("truncated HTTP request")
                        if(line.isEmpty())break
                        val colon=line.indexOf(':');require(colon>0)
                        headers[line.substring(0,colon).trim().lowercase(Locale.US)]=line.substring(colon+1).trim()
                    }
                    synchronized(requests){requests+=Request(start[0],start[1],headers)}
                    val out=socket.getOutputStream()
                    val phrase=when(reply.code){200->"OK";206->"Partial Content";416->"Range Not Satisfiable";else->"Error"}
                    val header=buildString{
                        append("HTTP/1.1 ${reply.code} $phrase\r\n")
                        append("Content-Length: ${reply.length}\r\nConnection: close\r\n")
                        reply.range?.let{append("Content-Range: $it\r\n")}
                        append("\r\n")
                    }
                    out.write(header.toByteArray(Charsets.US_ASCII))
                    out.write(reply.bytes);out.flush()
                }
            }catch(t:Throwable){failure.set(t)}
        },"fittrack-loopback-fixture").apply{isDaemon=true;start()}

        val transport=WorkoutMediaTransport{publicUrl,range->
            // Media protocol still forms exact immutable PUBLIC pack URL.
            require(publicUrl.startsWith(WorkoutMediaProtocol.REPOSITORY_ROOT))
            require(publicUrl.endsWith("/workout-pack-001.zip"))
            val conn=URL("http://127.0.0.1:${server.localPort}/workout-pack-001.zip").openConnection() as HttpURLConnection
            conn.requestMethod="GET";conn.instanceFollowRedirects=false
            conn.connectTimeout=3000;conn.readTimeout=3000
            range?.let{conn.setRequestProperty("Range",it)}
            object:WorkoutMediaResponse{
                override val code=conn.responseCode
                override val stream=if(code>=400)conn.errorStream?:ByteArrayInputStream(ByteArray(0)) else conn.inputStream
                override fun header(name:String)=conn.getHeaderField(name)
                override fun close(){stream.close();conn.disconnect()}
            }
        }

        fun observed():List<Request>{
            thread.join(6000)
            assertFalse("HTTP fixture did not complete",thread.isAlive)
            failure.get()?.let{throw AssertionError("HTTP fixture request failed",it)}
            val seen=synchronized(requests){requests.toList()}
            assertEquals(replies.size,seen.size)
            seen.forEach{request->
                assertEquals("GET",request.method)
                assertEquals("/workout-pack-001.zip",request.path)
                assertFalse(request.headers.containsKey("authorization"))
                assertFalse(request.headers.containsKey("cookie"))
                assertFalse(request.headers.containsKey("transfer-encoding"))
                assertEquals("0",request.headers["content-length"]?:"0")
            }
            return seen
        }
        override fun close(){server.close();thread.join(2000)}
    }

    @Test fun realRangeResponseAndOfflineDiskCache() {
        val e=entry();val dir=temp.newFolder("loopback-cache")
        Fixture(listOf(Reply(206,bytes,range="bytes 12-31/128"))).use{fixture->
            val received=WorkoutMediaDownloader(fixture.transport).fetch(e)
            assertArrayEquals(bytes,received)
            WorkoutMediaCache(dir).install(e,received).close()
            assertEquals("bytes=12-31",fixture.observed().single().headers["range"])
        }
        // Server is closed and a new cache instance has only on-disk bytes.
        WorkoutMediaCache(dir).cached(e)!!.use{lease->assertArrayEquals(bytes,lease.file.readBytes())}
    }

    @Test fun actual416RetriesPublicPackWithoutRange() {
        Fixture(listOf(Reply(416,ByteArray(0)),Reply(200,pack))).use{fixture->
            assertArrayEquals(bytes,WorkoutMediaDownloader(fixture.transport).fetch(entry()))
            assertEquals(listOf("bytes=12-31",null),fixture.observed().map{it.headers["range"]})
        }
    }

    @Test fun actualCorruptOrTruncatedResponseNeverPublishesCacheFile() {
        val dir=temp.newFolder("loopback-bad")
        val e=entry();val cache=WorkoutMediaCache(dir)
        for(reply in listOf(Reply(206,ByteArray(bytes.size),range="bytes 12-31/128"),
                Reply(206,bytes.copyOf(19),length=20,range="bytes 12-31/128"))){
            Fixture(listOf(reply)).use{fixture->
                assertThrows(Exception::class.java){
                    cache.install(e,WorkoutMediaDownloader(fixture.transport).fetch(e)).close()
                }
                assertEquals("bytes=12-31",fixture.observed().single().headers["range"])
            }
            assertNull(cache.cached(e));assertEquals(0L,cache.bytes())
        }
        val logs=File(dir.parentFile,"synthetic-workout-log.json").apply{writeText("synthetic only")}
        cache.clear();assertEquals("synthetic only",logs.readText())
    }
}
