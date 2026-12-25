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
        val columns=when{
            a.resources.configuration.fontScale>1.3f->1
            compact || a.resources.configuration.screenWidthDp<370 || a.resources.configuration.fontScale>1.08f->2
            else->3
        }
        val weight=compareSaved(records,"Weight",target)
        fun tile(key:String):LinearLayout=col().apply{
            val c=if(key=="Weight")weight else compareSaved(records,key,target)
            val hero=key=="Weight"
            background=FitTrackUi.round(a,p.surface,16,p.divider)
            setPadding(dp(if(hero)16 else 9),dp(10),dp(9),dp(10))
            fun line(t:String,size:Float,muted:Boolean=false,bold:Boolean=false,color:Int?=null){
                addView(FitTrackUi.label(a,t,size,muted,bold).apply{
                    if(!hero) gravity=android.view.Gravity.CENTER
                    setPadding(0,dp(2),0,dp(2));color?.let{setTextColor(it)}
                })
            }
            fun format(v:Double)=if(pounds && hero)String.format(Locale.US,"%.2f lb",v*2.20462262) else c?.display(v)?:"—"
            val change=c?.change()?.let{t->
                val d=c.delta
                if(pounds && hero && d!=null && d!=0.0)(if(d>0)"↑ +" else "↓ −")+format(abs(d)) else t
            }
            val tint=when(c?.progress){1->p.success;-1->p.missed;else->p.secondaryText}
            val title=when(key){"Weight"->"Latest saved · HB-411";"Visceral fat index"->"Visceral index";"Subcutaneous fat"->"Under-skin fat";else->key}
            line(title,13f,true,true)
            if(hero && columns>1){
                val main=LinearLayout(a).apply{gravity=android.view.Gravity.CENTER_VERTICAL}
                main.addView(FitTrackUi.label(a,c?.let{format(it.value)}?:"—",32f,false,true),LinearLayout.LayoutParams(0,-2,1f))
                if(change!=null)main.addView(FitTrackUi.label(a,change,14f,false,true).apply{
                    setTextColor(tint);background=FitTrackUi.round(a,p.elevated,12);setPadding(dp(9),dp(8),dp(9),dp(8))
                })
                addView(main)
            }else{
                line(c?.let{format(it.value)}?:"—",if(hero)31f else 19f,false,true)
                if(change!=null)line(change,13f,false,true,tint)
            }
            if(c!=null){
                if(hero || c.latest.timestamp!=weight?.latest?.timestamp)line(c.latest.timestamp,12f,true)
                val prior=c.previous?.let{"Previous "+format(it.metrics.getValue(key))+" · "+it.timestamp}
                if(hero && prior!=null)line(prior,12f,true)
                val note=listOfNotNull(key+" · "+format(c.value),c.latest.timestamp,prior,change).joinToString("\n")
                contentDescription=title+" · "+note
                isFocusable=true
                setOnClickListener{
                    android.app.AlertDialog.Builder(a).setTitle(key).setMessage(note+
                      (if(ScaleHistory.units[key]=="%")"\n\npp means percentage points." else "")+
                      (if(c.progress!=0)"\n\nColor shows movement toward or away from your weight target." else "")+
                      (if(hero)"" else "\n\nBody composition is estimated from your scale and profile."))
                      .setPositiveButton("Close",null).show().also{FitScreen.tint(a,it)}
                }
            }else line(if(hero)"No saved measurements" else "Not recorded",12f,true)
        }
        root.addView(tile("Weight"))
        if(weight!=null)keys.drop(1).chunked(columns).forEach{group->
            val row=LinearLayout(a)
            group.forEachIndexed{i,key->row.addView(tile(key),LinearLayout.LayoutParams(0,-1,1f).apply{if(i>0)marginStart=dp(7)})}
            root.addView(row,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(7)})
        }
        return root
    }
}
