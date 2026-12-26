package com.fittrack.healthbridge

import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/** Public artwork only: these types contain no workout/health/user records. */
internal object WorkoutMediaProtocol {
    const val DEFAULT_CACHE_BYTES=100_000_000L
    const val HARD_CACHE_BYTES=200_000_000L
    const val MAX_PACK_BYTES=4*1024*1024
    const val REPOSITORY_ROOT="https://github.com/hariprabhu571/FitTrack-Health-Bridge/releases/download/"
    const val SOURCE_COMMIT="02e4fd1a676455a4a7624d8d2d96cb8e2fd59e70"
    val hashRegex=Regex("[0-9a-f]{64}")
    val packRegex=Regex("workout-pack-[0-9]{3}\\.zip")
    val tagRegex=Regex("fittrack-workout-media-v1-[0-9a-f]{16}")
    val exerciseRegex=Regex("[a-z0-9][a-z0-9-]{0,100}")
    fun sha(bytes:ByteArray):String=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}
    fun shaFile(file:File):String{
        val digest=MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use{input->val buf=ByteArray(65536);while(true){val n=input.read(buf);if(n<0)break;if(n>0)digest.update(buf,0,n)}}
        return digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
    }
    data class Entry(val id:String,val tag:String,val pack:String,val packSize:Int,val packSha:String,
                     val offset:Int,val size:Int,val sha:String,val mode:String,val blueprint:Boolean){
        init{
            require(exerciseRegex.matches(id)&&tagRegex.matches(tag)&&packRegex.matches(pack))
            require(hashRegex.matches(packSha)&&hashRegex.matches(sha))
            require(packSize in 1..MAX_PACK_BYTES&&size in 1..packSize&&offset>=0&&offset.toLong()+size<=packSize)
            require(mode=="themed"||mode=="original")
            require(!blueprint||mode=="original")
        }
        val url get()=REPOSITORY_ROOT+tag+"/"+pack
        val range get()="bytes=$offset-${offset+size-1}"
    }
    class Index(json:JSONObject){
        val tag=json.getString("releaseTag")
        private val packs=json.getJSONObject("packs")
        private val items=json.getJSONObject("entries")
        init{
            require(json.getInt("schema")==1&&json.getString("sourceCommit")==SOURCE_COMMIT&&tagRegex.matches(tag))
            require(items.length()==1157&&packs.length() in 1..999)
            var bytes=0L
            val byPack=mutableMapOf<String,MutableList<Entry>>()
            val ids=items.keys()
            while(ids.hasNext()){
                val id=ids.next();val e=entry(id)
                bytes+=e.size
                byPack.getOrPut(e.pack){mutableListOf()}.add(e)
                val m=items.getJSONObject(id)
                require(hashRegex.matches(m.getString("sourceSha256"))&&hashRegex.matches(m.getString("thumbnailSha256")))
                require(m.getInt("thumbnailSize") in 1..30000)
            }
            require(bytes==json.getLong("mediaBytes")&&byPack.size==packs.length())
            for((_,entries) in byPack){
                var end=0L
                entries.sortedBy{it.offset}.forEach{e->require(e.offset>=end);end=e.offset.toLong()+e.size}
            }
        }
        fun entry(id:String):Entry{
            require(exerciseRegex.matches(id))
            val m=items.getJSONObject(id)
            val pack=m.getString("pack");val p=packs.getJSONObject(pack)
            return Entry(id,tag,pack,p.getInt("size"),p.getString("sha256"),m.getInt("offset"),
                m.getInt("size"),m.getString("sha256"),m.getString("mode"),m.getBoolean("blueprint"))
        }
    }
}

/** Immutable verified media file is leased while an ImageDecoder may use it.
 * Eviction never touches leased files or anything outside this cache directory. */
internal class WorkoutMediaCache(private val root:File,initialLimit:Long=WorkoutMediaProtocol.DEFAULT_CACHE_BYTES){
    private var limit=checkedLimit(initialLimit)
    private val pins=mutableMapOf<String,Int>()
    private val pendingClear=mutableSetOf<String>()
    init{
        require(root.mkdirs()||root.isDirectory)
        synchronized(this){
            root.listFiles()?.filter{it.name.endsWith(".part")}?.forEach{it.delete()}
            trim(0)
        }
    }
    private fun checkedLimit(n:Long)=n.coerceIn(WorkoutMediaProtocol.DEFAULT_CACHE_BYTES,WorkoutMediaProtocol.HARD_CACHE_BYTES)
    private fun files()=root.listFiles().orEmpty().filter{it.isFile&&Regex("[0-9a-f]{64}\\.webp").matches(it.name)&&it.canonicalFile.parentFile==root.canonicalFile}
    private fun partials()=root.listFiles().orEmpty().filter{it.isFile&&it.name.endsWith(".part")&&it.canonicalFile.parentFile==root.canonicalFile}
    @Synchronized fun bytes():Long=files().sumOf{it.length()}+partials().sumOf{it.length()}
    @Synchronized fun limitBytes():Long=limit
    @Synchronized fun setLimit(n:Long){limit=checkedLimit(n);trim(0)}
    @Synchronized fun clear(){partials().forEach{it.delete()};files().forEach{f->if((pins[f.name]?:0)==0)f.delete()else pendingClear.add(f.name)}}
    private fun trim(reserved:Long){
        require(reserved>=0&&reserved<=limit)
        // Every active write is under this same lock; any partial found here
        // belongs to an interrupted prior attempt. Count it if cleanup fails.
        partials().forEach{it.delete()}
        var total=files().sumOf{it.length()}+partials().sumOf{it.length()}
        for(f in files().sortedWith(compareBy<File>{it.lastModified()}.thenBy{it.name})){
            if(total+reserved<=limit)break
            if((pins[f.name]?:0)==0){val n=f.length();if(f.delete())total-=n}
        }
        if(total+reserved>limit&&reserved>0)throw IllegalStateException("Media cache full; close other animations")
    }
    private fun filename(e:WorkoutMediaProtocol.Entry)=File(root,e.sha+".webp")
    /** File digest checked on every lease, even after upgrade or previous cache hit. */
    @Synchronized fun cached(e:WorkoutMediaProtocol.Entry):Lease?{
        val f=filename(e)
        if(!f.isFile)return null
        val valid=runCatching{f.canonicalFile.parentFile==root.canonicalFile&&f.length()==e.size.toLong()&&WorkoutMediaProtocol.shaFile(f)==e.sha}.getOrDefault(false)
        if(!valid){if((pins[f.name]?:0)==0)f.delete();return null}
        pins[f.name]=(pins[f.name]?:0)+1
        f.setLastModified(System.currentTimeMillis())
        return Lease(f){release(f.name)}
    }
    @Synchronized fun install(e:WorkoutMediaProtocol.Entry,data:ByteArray):Lease{
        require(data.size==e.size&&WorkoutMediaProtocol.sha(data)==e.sha){"Animation integrity check failed"}
        cached(e)?.let{return it}
        val f=filename(e)
        // Do not replace a file still leased by a decoder. A bad cached file is
        // never returned and a later retry succeeds after the previous lease ends.
        check((pins[f.name]?:0)==0)
        if(f.exists())check(f.delete()){"Cannot remove invalid cache item"}
        trim(data.size.toLong())
        val temp=File.createTempFile("download-",".part",root)
        try{
            FileOutputStream(temp).use{out->out.write(data);out.fd.sync()}
            check(temp.length()==e.size.toLong()&&WorkoutMediaProtocol.shaFile(temp)==e.sha)
            check(temp.renameTo(f)){"Could not atomically install media"}
            return cached(e)?:throw IllegalStateException("Installed media verification failed")
        }finally{temp.delete()}
    }
    @Synchronized private fun release(name:String){
        val next=(pins[name]?:1)-1
        if(next<=0){pins.remove(name);if(pendingClear.remove(name))File(root,name).delete()}else pins[name]=next
        trim(0)
    }
    internal class Lease(val file:File,private val release:()->Unit):Closeable{
        private val closed=AtomicBoolean(false)
        override fun close(){if(closed.compareAndSet(false,true))release()}
    }
}

/** Range and HTTP details abstracted for deterministic tests. */
internal interface WorkoutMediaResponse:Closeable{
    val code:Int
    fun header(name:String):String?
    val stream:InputStream
}
internal fun interface WorkoutMediaTransport{
    fun get(url:String,range:String?):WorkoutMediaResponse
}

/** Only public HTTPS release assets, no auth headers, health data, cookies, or
 * user identifiers. Redirects are explicitly constrained to GitHub's CDN. */
internal class WorkoutGithubTransport:WorkoutMediaTransport{
    companion object{
        fun allowed(uri:URI):Boolean=uri.scheme=="https"&&uri.userInfo==null&&uri.fragment==null&&
            (uri.port==-1||uri.port==443)&&uri.host?.lowercase() in setOf("github.com","release-assets.githubusercontent.com","objects.githubusercontent.com")
    }
    override fun get(url:String,range:String?):WorkoutMediaResponse{
        var uri=URI(url)
        require(url.startsWith(WorkoutMediaProtocol.REPOSITORY_ROOT))
        repeat(6){
            require(allowed(uri)){"Unexpected artwork redirect"}
            val c=uri.toURL().openConnection() as HttpURLConnection
            c.instanceFollowRedirects=false;c.connectTimeout=12000;c.readTimeout=20000
            c.requestMethod="GET";c.useCaches=false
            c.setRequestProperty("Accept-Encoding","identity")
            c.setRequestProperty("Accept","application/octet-stream")
            c.setRequestProperty("User-Agent","FitTrack-ExerciseMedia")
            if(range!=null)c.setRequestProperty("Range",range)
            try{
                val statusCode=c.responseCode
                if(statusCode in listOf(301,302,303,307,308)){
                    val location=c.getHeaderField("Location")?:throw IllegalStateException("Missing release location")
                    uri=uri.resolve(location);c.disconnect()
                }else{
                    return object:WorkoutMediaResponse{
                        override val code:Int=statusCode
                        override fun header(name:String)=c.getHeaderField(name)
                        override val stream:InputStream by lazy{if(statusCode in 200..299)c.inputStream else throw IllegalStateException("Artwork unavailable (HTTP $statusCode)")}
                        override fun close(){c.disconnect()}
                    }
                }
            }catch(t:Throwable){c.disconnect();throw t}
        }
        throw IllegalStateException("Too many artwork redirects")
    }
}
internal class WorkoutMediaDownloader(private val transport:WorkoutMediaTransport=WorkoutGithubTransport()){
    private fun exact(response:WorkoutMediaResponse,n:Int):ByteArray{
        require(n in 1..WorkoutMediaProtocol.MAX_PACK_BYTES)
        response.header("Content-Length")?.let{require(it.toLongOrNull()==n.toLong()){"Unexpected artwork length"}}
        val data=ByteArray(n)
        response.stream.use{s->
            var p=0
            while(p<n){
                val read=s.read(data,p,n-p)
                require(read>=0){"Interrupted artwork download"}
                if(read==0){val one=s.read();require(one>=0);data[p++]=one.toByte()}else p+=read
            }
            require(s.read()==-1){"Oversized artwork download"}
        }
        return data
    }
    private fun read(e:WorkoutMediaProtocol.Entry,response:WorkoutMediaResponse):ByteArray{
        val data=when(response.code){
            206->{
                val expected="bytes ${e.offset}-${e.offset+e.size-1}/${e.packSize}"
                require(response.header("Content-Range")==expected){"Unexpected artwork byte range"}
                exact(response,e.size)
            }
            200->{
                // CDN may ignore Range: bounded in-memory full pack only.
                val pack=exact(response,e.packSize)
                require(WorkoutMediaProtocol.sha(pack)==e.packSha){"Release pack integrity check failed"}
                pack.copyOfRange(e.offset,e.offset+e.size)
            }
            else->throw IllegalStateException("Artwork unavailable (HTTP ${response.code})")
        }
        require(data.size==e.size&&WorkoutMediaProtocol.sha(data)==e.sha){"Animation integrity check failed"}
        return data
    }
    fun fetch(e:WorkoutMediaProtocol.Entry):ByteArray{
        transport.get(e.url,e.range).use{r->
            if(r.code!=416)return read(e,r)
        }
        // Some CDNs reject Range entirely; retry once with the known bounded pack.
        transport.get(e.url,null).use{r->require(r.code==200);return read(e,r)}
    }
}
