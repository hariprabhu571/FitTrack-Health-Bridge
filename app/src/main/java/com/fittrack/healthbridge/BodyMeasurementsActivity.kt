package com.fittrack.healthbridge

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Optional locally recorded circumference measurements. These are not regional fat measurements. */
class BodyMeasurementsActivity : Activity(), DemoSession {
    override val demoSession by lazy { Demo.current(baseContext) }
    override fun getSharedPreferences(name:String?,mode:Int):android.content.SharedPreferences =
        super.getSharedPreferences(Demo.file(name,demoSession),mode)

    private val prefs by lazy { getSharedPreferences("fittrack_body_measurements",MODE_PRIVATE) }
    private val palette get()=FitTrackTheme.palette(this)
    private val fields=linkedMapOf<String,EditText>()
    private val items=listOf("waist" to "Waist","hip" to "Hip","wrist" to "Wrist","neck" to "Neck",
        "chest" to "Chest","upper_arm" to "Upper arm","thigh" to "Thigh","calf" to "Calf")
    private lateinit var root:LinearLayout
    private lateinit var summary:TextView
    private lateinit var savedRows:LinearLayout
    private lateinit var recordedLabel:TextView
    private val previousLabels=linkedMapOf<String,TextView>()

    private fun dp(value:Int)=FitTrackUi.dp(this,value)
    private fun col()=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
    private fun row()=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
    private fun text(value:String,size:Float=14f,muted:Boolean=false,bold:Boolean=false)=FitTrackUi.label(this,value,size,muted,bold)
    private fun rounded(radius:Int=16)=col().apply{
        background=FitTrackUi.round(this@BodyMeasurementsActivity,palette.surface,radius,palette.divider)
        setPadding(dp(14),dp(10),dp(14),dp(12))
    }
    private fun add(parent:LinearLayout,view:View,margin:Int=0){
        parent.addView(view,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(margin)})
    }
    private fun line(parent:LinearLayout){
        parent.addView(View(this).apply{setBackgroundColor(palette.divider)},LinearLayout.LayoutParams(-1,dp(1)))
    }
    private fun stamp(ms:Long)=if(ms>0)Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("d MMM yyyy · h:mm a",Locale.getDefault())) else "Date unavailable"
    private fun n(value:Float)=String.format(Locale.US,"%.1f",value)

    override fun onCreate(savedInstanceState:Bundle?) {
        if(FitTrackTheme.isDark(this))setTheme(android.R.style.Theme_Material_NoActionBar)
        super.onCreate(savedInstanceState)
        root=col()
        val hero=rounded()
        add(hero,text("BODY MEASUREMENTS",11f,true,true).apply{letterSpacing=.08f})
        recordedLabel=text("",24f,false,true);add(hero,recordedLabel,5)
        summary=text("",13f,true);add(hero,summary,6)
        add(root,hero,4)
        add(root,text("Circumferences · centimeters",19f,false,true),14)
        add(root,text("Edit measurements taken by tape. Blank fields are unrecorded.",13f,true),5)

        val form=rounded()
        items.forEachIndexed{i,(key,title)->
            if(i>0)line(form)
            val line=row().apply{setPadding(0,dp(7),0,dp(7))}
            val details=col().apply{
                addView(text(title,16f,false,true))
                val note=text("",12f,true);previousLabels[key]=note;add(this,note,4)
            }
            line.addView(details,LinearLayout.LayoutParams(0,-2,1f))
            val field=EditText(this).apply{
                inputType=InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                setSingleLine(true);setTextColor(palette.text);setHintTextColor(palette.secondaryText)
                hint="—";contentDescription="$title in centimeters";gravity=Gravity.CENTER;textSize=18f
                minHeight=dp(48);background=FitTrackUi.round(this@BodyMeasurementsActivity,palette.elevated,12,palette.divider)
                setPadding(dp(8),dp(7),dp(8),dp(7))
                val saved=prefs.getFloat(key,0f)
                if(saved.isFinite()&&saved>0f)setText(saved.toString())
            }
            fields[key]=field
            line.addView(field,LinearLayout.LayoutParams(dp(102),-2))
            line.addView(text("  cm",14f,true))
            form.addView(line)
        }
        add(root,form,10)
        add(root,text("Save measurements",16f,false,true).apply{
            setTextColor(palette.background);gravity=Gravity.CENTER;minHeight=dp(52)
            background=FitTrackUi.ripple(this@BodyMeasurementsActivity,palette.accent,16)
            isClickable=true;isFocusable=true;setOnClickListener{save()}
        },12)
        add(root,text("Saved measurement history",19f,false,true),16)
        savedRows=rounded();add(root,savedRows,7)
        add(root,text("Body map information is illustrative. A tape measure cannot identify fat in individual body regions.",13f,true),10)
        showSummary()
        FitScreen.show(this,"Tape measurements",root)
    }

    private fun save() {
        val values=mutableMapOf<String,Float>()
        for((key,field) in fields){
            val raw=field.text.toString().trim().replace(',','.')
            val value=raw.toFloatOrNull()
            if(raw.isNotEmpty()&&(value==null||!value.isFinite()||value<=0f||value>300f)){
                field.error="Enter a valid circumference between 0 and 300 cm";field.requestFocus();return
            }
            values[key]=value?:0f
        }
        val changed=TapeHistory.save(prefs,values)
        showSummary(if(changed)"Saved locally. " else "No changes to save. ")
    }

    private fun showSummary(prefix:String=""){
        val current=TapeHistory.current(prefs)
        val values=current.values
        val history=TapeHistory.read(prefs)
        val waist=values["waist"]?.takeIf{it>0f}
        val hip=values["hip"]?.takeIf{it>0f}
        val ratio=if(waist!=null&&hip!=null)String.format(Locale.US,"%.2f",waist/hip) else "Add waist and hip"
        val count=values.values.count{it>0f}
        recordedLabel.text="$count / ${items.size} recorded"
        val previousSnapshot=history.firstOrNull{it.timestamp<current.timestamp}
        summary.text=prefix+"Waist-to-hip ratio: "+ratio+"\nLast saved · "+stamp(current.timestamp)+
            (previousSnapshot?.let{"\nPrevious · "+stamp(it.timestamp)}?:"")
        previousLabels.forEach{(key,view)->
            val value=values[key]?.takeIf{it>0f}
            val readings=TapeHistory.regionReadings(history,key)
            val latestReading=readings.firstOrNull()
            val prior=readings.getOrNull(1)
            val before=prior?.values?.get(key)
            view.text=when{
                value==null->"Not recorded"
                prior!=null&&before!=null->"Previous "+n(before)+" cm · "+String.format(Locale.US,"%+.1f cm",value-before)+"\n"+stamp(prior.timestamp)
                latestReading!=null->"Saved "+n(value)+" cm · "+stamp(latestReading.timestamp)
                else->"Saved "+n(value)+" cm"
            }
        }
        savedRows.removeAllViews()
        if(history.isEmpty())add(savedRows,text("No dated tape measurements yet.",14f,true))
        else history.forEachIndexed{i,snapshot->
            if(i>0)line(savedRows)
            add(savedRows,text(stamp(snapshot.timestamp),14f,false,true),8)
            val recorded=items.mapNotNull{(key,title)->snapshot.values[key]?.takeIf{it>0f}?.let{"$title ${n(it)} cm"}}
            add(savedRows,text(recorded.joinToString(" · ").ifBlank{"No circumferences recorded"},13f,true),4)
        }
    }
}
