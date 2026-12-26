package com.fittrack.healthbridge

import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Private, offline, non-exportable model storage. Every replacement is bounded,
 * fully parsed and atomically installed before the previous good model is lost.
 * Destination is supplied by the caller from Android noBackupFilesDir.
 */
internal class PrivateBodyModelStore(private val destination:File){
    private var cached:PrivateArtistBody?=null
    private var stamp:Pair<Long,Long>?=null

    @Synchronized fun load():PrivateArtistBody?{
        if(!destination.isFile){cached=null;stamp=null;return null}
        val next=destination.length() to destination.lastModified()
        if(stamp==next)return cached
        cached=if(next.first in 1..PrivateArtistBody.MAX_COMPRESSED_BYTES)
            runCatching{destination.inputStream().use{PrivateArtistBody.read(it)}}.getOrNull() else null
        stamp=next
        return cached
    }

    @Synchronized fun install(source:InputStream):PrivateArtistBody {
        val directory=requireNotNull(destination.parentFile)
        require(directory.isDirectory||directory.mkdirs()){"Private model storage unavailable"}
        val temporary=File.createTempFile("body-model-",".tmp",directory)
        try{
            temporary.outputStream().use{output->
                val bytes=ByteArray(32*1024);var count=0L
                while(true){
                    val n=source.read(bytes)
                    if(n<0)break
                    if(n==0)continue
                    count+=n
                    require(count<=PrivateArtistBody.MAX_COMPRESSED_BYTES){"Model file too large"}
                    output.write(bytes,0,n)
                }
                require(count>0L){"Empty model file"}
                output.fd.sync()
            }
            val model=temporary.inputStream().use{PrivateArtistBody.read(it)}
            Files.move(temporary.toPath(),destination.toPath(),
                StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            cached=model;stamp=destination.length() to destination.lastModified()
            return model
        }finally{temporary.delete()}
    }
}
