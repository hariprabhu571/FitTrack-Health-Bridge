package com.fittrack.healthbridge

import android.app.Activity
import android.widget.LinearLayout
import java.util.Locale
import kotlin.math.abs

data class SavedComparison(val latest:ScaleEntry,val previous:ScaleEntry?,val key:String,val progress:Int) {
    val value get()=latest.metrics.getValue(key)
    val delta get()=previous?.let { value-it.metrics.getValue(key) }
    fun display(n:Double):String {
        val digits=when(key){"Weight"->2;"BMR","Body age","Visceral fat index"->0;else->1}
        val unit=ScaleHistory.units[key].orEmpty()
        return String.format(Locale.US,"%."+digits+"f",n)+(if(unit.isEmpty()) "" else " $unit")
    }
    fun change():String?=delta?.let {
        if(it==0.0) "Unchanged" else (if(it>0)"↑ +" else "↓ −")+display(abs(it)).replace(" %"," pp")
    }
}

fun compareSaved(entries:List<ScaleEntry>,key:String,target:Double?):SavedComparison? {
    val records=entries.asSequence().filter { e ->
        e.date!=null && e.metrics["Weight"]?.let{it.isFinite() && it>0}==true &&
            e.metrics[key]?.let{it.isFinite() && it>0 && (ScaleHistory.units[key]!="%" || it<=100)}==true
    }.sortedByDescending { it.timestamp }.distinctBy{it.timestamp}.take(2).toList()
    val a=records.firstOrNull()?:return null
    val b=records.getOrNull(1)
    var progress=0
    if(b!=null && target!=null && target.isFinite() && target>0 && key in listOf("Weight","BMI")) {
        val now=a.metrics.getValue("Weight")
        val then=b.metrics.getValue("Weight")
        val diff=abs(then-target)-abs(now-target)
        val move=a.metrics.getValue(key)-b.metrics.getValue(key)
        if(abs(diff)>0.00001 && (key=="Weight" || (move*(now-then)>0 &&
            abs(a.metrics.getValue(key)/now-b.metrics.getValue(key)/then)<.002))) progress=if(diff>0)1 else -1
    }
    return SavedComparison(a,b,key,progress)
}

object SavedMetrics {
    fun panel(a:Activity,compact:Boolean=false):LinearLayout {
        val p=FitTrackTheme.palette(a)
        fun dp(i:Int)=FitTrackUi.dp(a,i)
        fun col()=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
        val root=col()
        val pounds=FitTrackData(a).get("weight_display")=="lb"
        val records=ScaleHistory.read(a)
        val target=a.getSharedPreferences("fittrack_goals",0).getFloat("target",0f).toDouble()
        val keys=if(compact) ScaleHistory.units.keys.take(3) else ScaleHistory.units.keys.toList()
        val columns=if(a.resources.configuration.run{fontScale>1.22f || screenWidthDp<350})1 else 2
        fun tile(key:String):LinearLayout=col().apply{
            val c=compareSaved(records,key,target)
            background=FitTrackUi.round(a,p.surface,16,p.divider)
            setPadding(dp(13),dp(12),dp(10),dp(12))
            fun line(t:String,size:Float,muted:Boolean=false,bold:Boolean=false,color:Int?=null){
                addView(FitTrackUi.label(a,t,size,muted,bold).apply{setPadding(0,dp(2),0,dp(2));color?.let{setTextColor(it)}})
            }
            line(if(key=="Weight")"Latest saved · HB-411" else key,13f,true)
            fun weight(v:Double)=String.format(Locale.US,"%.2f lb",v*2.20462262)
            line(if(c!=null && pounds && key=="Weight")weight(c.value) else c?.display(c.value)?:"—",if(key=="Weight")34f else 21f,false,true)
            if(c!=null){
                c.change()?.let{deltaText->val change=c.delta?:0.0;line(if(pounds && key=="Weight" && change!=0.0)(if(change>0)"↑ +" else "↓ −")+weight(abs(change)) else deltaText,14f,false,true,when(c.progress){1->p.success;-1->p.missed;else->p.text})}
                line(c.latest.timestamp,11f,true)
                c.previous?.let { line("Previous "+(if(pounds && key=="Weight")weight(it.metrics.getValue(key)) else c.display(it.metrics.getValue(key)))+" · "+it.timestamp,11f,true) }
            }else line(if(key=="Weight")"No saved measurements" else "Not recorded",12f,true)
        }
        root.addView(tile("Weight"))
        if(records.isNotEmpty())keys.drop(1).chunked(columns).forEach{group->
            val row=LinearLayout(a)
            group.forEachIndexed{i,key->row.addView(tile(key),LinearLayout.LayoutParams(0,-1,1f).apply{if(i>0)marginStart=dp(8)})}
            root.addView(row,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)})
        }
        return root
    }
}
