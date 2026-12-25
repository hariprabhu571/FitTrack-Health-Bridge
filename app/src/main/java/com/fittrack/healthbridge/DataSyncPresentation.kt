package com.fittrack.healthbridge

/** UI-only labels. The original origin IDs and read outcomes remain in the cache. */
internal object DataSyncPresentation {
    enum class Tone { POSITIVE, NEUTRAL, NEEDS_ATTENTION }
    data class Status(val text:String,val tone:Tone)

    private val packagePattern=Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

    fun friendlyOrigin(origin:String,installedLabel:(String)->String?={null}):String {
        val raw=origin.trim()
        if(raw.isEmpty()||raw=="Health Connect")return "Health Connect"
        return when {
            raw=="com.snapcalorie.alpha002"->"SnapCalorie"
            raw=="com.sec.android.app.shealth"->"Samsung Health"
            raw=="com.google.android.apps.healthdata"||
                raw=="com.android.healthconnect.controller"||
                raw=="com.google.android.healthconnect.controller"->"Health Connect"
            raw=="com.android.healthconnect.phone"||raw.startsWith("com.android.healthconnect.phone.")->"Health Connect / phone"
            else->{
                val label=runCatching{installedLabel(raw)}.getOrNull()?.trim()
                label?.takeIf{it.isNotEmpty()&&!it.contains(raw,true)&&!packagePattern.matches(it)&&!it.contains(Regex("[a-z][a-z0-9_]*(\\.[a-z0-9_]+){2,}",RegexOption.IGNORE_CASE))}
                    ?:"Health Connect app"
            }
        }
    }

    fun friendlyOrigins(raw:String,installedLabel:(String)->String?={null}):String {
        val ids=raw.split(',').map{it.trim()}.filter{it.isNotEmpty()}.distinct()
        if(ids.isEmpty())return "Health Connect"
        val names=ids.map{friendlyOrigin(it,installedLabel)}
        val generic=names.count{it=="Health Connect app"}
        val unique=names.filter{it!="Health Connect app"}.distinct()+
            (if(generic>1)listOf("$generic Health Connect apps")else if(generic==1)listOf("Health Connect app")else emptyList())
        return unique.take(2).joinToString(" · ")+(if(unique.size>2)" +${unique.size-2} more" else "")
    }

    /** Last-read outcomes are not live connections or permission guarantees. */
    fun status(lastResult:String,hasCache:Boolean,available:Boolean,busy:Boolean,demo:Boolean):Status {
        val neutral=Tone.NEUTRAL
        val warn=Tone.NEEDS_ATTENTION
        val positive=Tone.POSITIVE
        if(demo)return Status(if(hasCache)"Sample records" else "No sample records",neutral)
        if(!available)return Status(if(hasCache)"Unavailable · cached" else "Unavailable",warn)
        if(busy)return Status(if(hasCache)"Reading · cached" else "Reading",neutral)
        return when(lastResult){
            "ok"->if(hasCache)Status("Recorded",positive)else Status("Read · no cached value",neutral)
            "no records"->Status(if(hasCache)"No matching records · cached" else "No records",neutral)
            "permission missing"->Status(if(hasCache)"Access needed · cached" else "Access needed",warn)
            ""->Status(if(hasCache)"Cached records" else "Not checked",neutral)
            else->Status(if(hasCache)"Read issue · cached" else "Read issue",warn)
        }
    }
}
