package com.fittrack.healthbridge

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.Executors

/** Local-first cloud account settings. No network work starts merely by opening this panel. */
internal object FitTrackCloudSettings {
    private val executor=Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable,"fittrack-cloud-settings").apply{isDaemon=true}
    }

    fun show(activity:Activity){
        if(Demo.enabled(activity)||Demo.current(activity)){Demo.blocked(activity);return}
        val palette=FitTrackTheme.palette(activity)
        fun dp(n:Int)=FitTrackUi.dp(activity,n)
        fun column()=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL}
        fun text(value:String,size:Float=14f,muted:Boolean=false,bold:Boolean=false)=
            FitTrackUi.label(activity,value,size,muted,bold)
        val panel=column().apply{setPadding(dp(18),dp(4),dp(18),dp(14))}
        val scroll=ScrollView(activity).apply{isFillViewport=false;addView(panel)}
        val dialog=AlertDialog.Builder(activity).setTitle("Cloud sync").setView(scroll)
            .setNegativeButton("Close",null).create()
        dialog.show();FitScreen.tint(activity,dialog)
        fun add(view:View,top:Int=0){panel.addView(view,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(top)})}
        val configured=BuildConfig.FITTRACK_CLOUD_URL.isNotBlank()&&BuildConfig.FITTRACK_CLOUD_PUBLISHABLE_KEY.isNotBlank()
        if(!configured){
            add(text("Not configured",19f,bold=true))
            add(text("Cloud sync is not available in this build. Your saved records remain on this phone.",13f,true),6)
            return
        }
        val controller=FitTrackCloudController(activity,BuildConfig.FITTRACK_CLOUD_URL,BuildConfig.FITTRACK_CLOUD_PUBLISHABLE_KEY)
        val controls=mutableListOf<View>()
        var running=false
        var message:TextView?=null
        lateinit var render:(FitTrackCloudController.CloudStatus?,String?)->Unit
        fun alive()=dialog.isShowing&&!activity.isFinishing&&!activity.isDestroyed
        fun info(value:String?){message?.apply{text=value.orEmpty();visibility=if(value.isNullOrBlank())View.GONE else View.VISIBLE}}
        fun busy(value:Boolean,caption:String?=null){
            running=value;dialog.setCancelable(!value);dialog.setCanceledOnTouchOutside(!value)
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.isEnabled=!value
            controls.forEach{it.isEnabled=!value}
            if(caption!=null)info(caption)
        }
        fun <T> task(caption:String,action:()->T,success:(T)->Unit,error:()->Unit){
            if(running||!alive())return
            if(Demo.enabled(activity)||Demo.current(activity)){dialog.dismiss();Demo.blocked(activity);return}
            busy(true,caption)
            executor.execute{
                val result=runCatching(action)
                activity.runOnUiThread {
                    if(alive()){
                        busy(false)
                        result.fold(success){error()}
                    }
                }
            }
        }
        fun load(note:String?=null){
            task("Checking cloud status…",{controller.status()},{status->render(status,note)},{render(null,"Cloud status couldn't be checked. Your records are still available on this phone.")})
        }
        fun runAndReload(caption:String,action:()->String){
            task(caption,action,{result->load(result)},{load("Cloud action couldn't be completed. Check your connection or account details, then try again.")})
        }
        fun button(title:String,filled:Boolean=false,onClick:()->Unit):TextView=text(title,14f,bold=true).apply{
            gravity=Gravity.CENTER;minimumHeight=dp(46);setPadding(dp(10),dp(8),dp(10),dp(8))
            background=FitTrackUi.ripple(activity,if(filled)palette.accent else palette.elevated,11,palette.divider)
            if(filled)setTextColor(palette.background)
            isClickable=true;isFocusable=true;controls.add(this);setOnClickListener{onClick()}
        }
        fun input(hint:String,secret:Boolean)=EditText(activity).apply{
            this.hint=hint;contentDescription=hint;setSingleLine(true);textSize=15f
            inputType=InputType.TYPE_CLASS_TEXT or if(secret)InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            setTextColor(palette.text);setHintTextColor(palette.secondaryText)
            background=FitTrackUi.round(activity,palette.elevated,11,palette.divider)
            setPadding(dp(12),dp(6),dp(12),dp(6));minHeight=dp(48);isSaveEnabled=false
            controls.add(this)
        }
        fun metric(title:String,value:String){
            val row=LinearLayout(activity).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
            row.addView(text(title,13f,true),LinearLayout.LayoutParams(0,-2,1f))
            row.addView(text(value,14f,bold=true).apply{gravity=Gravity.END},LinearLayout.LayoutParams(0,-2,1f))
            add(row,7)
        }
        fun count(value:Int)=if(value<0)"Not checked" else value.toString()
        fun confirm(title:String,body:String,action:String,onConfirm:()->Unit){
            if(!alive())return
            val box=AlertDialog.Builder(activity).setTitle(title).setMessage(body).setNegativeButton("Cancel",null)
                .setPositiveButton(action){_,_->if(alive())onConfirm()}.show()
            FitScreen.tint(activity,box)
        }
        render={status,note->
            panel.removeAllViews();controls.clear()
            add(text("Your records, on your terms",19f,bold=true))
            add(text("Optional cloud sync. The app continues to work offline, and saved records stay on this phone.",13f,true),5)
            val stateLabel=when{
                status==null->"Status unavailable"
                status.enabled&&status.connected->"Signed in · sync enabled"
                status.enabled->"Sign-in needed"
                status.bound->"Paused"
                else->"Not connected"
            }
            add(text(stateLabel,18f,bold=true).apply{setTextColor(if(status?.let{it.enabled&&it.connected}==true)palette.success else palette.text)},14)
            if(status!=null&&status.bound){
                metric("Queued changes",count(status.pending))
                metric("Conflicts needing review",count(status.conflicts))
                metric("Last successful sync",status.lastSyncMillis?.let{
                    FitTrackDisplayFormat.dateTime(activity,Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDateTime(),"d MMM uuuu","h:mm a")
                }?:"Not yet")
                if(status.conflicts>0)add(text("Conflicting records are held rather than overwritten. Local records are preserved.",12.5f,true),6)
                if(status.lastError!=null)add(text("A recent cloud sync needs attention. Try again when connected to the internet.",12.5f,true),6)
            }
            message=text("",13f,true).apply{accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE};add(requireNotNull(message),8);info(note)
            if(status==null){
                add(button("Retry",true){load()},10)
            }else if(status.enabled&&status.connected){
                add(text("Android may defer automatic sync until a network is available. You can also sync now.",12.5f,true),9)
                add(button("Sync now",true){
                    runAndReload("Syncing saved records…"){
                        val result=controller.syncOnce()
                        "Sync checked: "+result.sent+" sent · "+result.received+" received · "+result.conflicts.size+" conflicts."
                    }
                },10)
                add(button("Pause & disconnect"){
                    confirm("Pause cloud sync?","This stops cloud sync on this phone and clears the cloud sign-in. Your local records and previously synced cloud records remain. Reconnect using the same account.","Pause"){
                        runAndReload("Pausing cloud sync…"){controller.disconnect();"Cloud sync paused. Your saved records have not changed."}
                    }
                },7)
                add(button("Refresh status"){load()},7)
            }else{
                if(status.bound)add(text("Reconnect using the same FitTrack account. Switching to a different account is not supported while this phone's records are bound.",12.5f,true),8)
                else add(text("Use a separate FitTrack account. Do not enter your Supabase dashboard password or any API key.",12.5f,true),8)
                val email=input("Account email",false)
                val password=input("Account password",true)
                add(email,8);add(password,7)
                fun valid():Boolean{
                    if(!android.util.Patterns.EMAIL_ADDRESS.matcher(email.text.toString().trim()).matches()){
                        email.error="Enter a valid email address";info("Enter a valid email address");email.requestFocus();return false
                    }
                    if(password.text.isNullOrEmpty()){
                        password.error="Enter your password";info("Enter your password");password.requestFocus();return false
                    }
                    return true
                }
                add(button(if(status.bound)"Reconnect" else "Sign in",true){
                    if(!valid())return@button
                    // Count locally, before any network operation or cloud consent.
                    task("Checking local records…",{controller.previewLocalCount()},{amount->
                        info(null)
                        val summary=if(amount>=0)"$amount existing local records are eligible." else "Existing local records are eligible."
                        confirm("Enable cloud sync?",
                            "$summary FitTrack will sync supported local logs, workouts, habits, scale and tape measurements, goals, profile and portable display settings to your private Supabase cloud account. Health Connect cache, photos and device reminders are not included. Existing local data stays on this phone and conflicts will not overwrite local records. You can pause cloud sync at any time.",
                            "Enable cloud sync"){
                            val address=email.text.toString().trim()
                            val secret=password.text.toString()
                            password.text.clear()
                            runAndReload("Connecting your account…"){
                                controller.connectExistingAccount(address,secret,true)
                                "Signed in. Cloud sync is enabled."
                            }
                        }
                    },{info("Could not check local records. Nothing has been uploaded. Try again.")})
                },10)
                if(!status.bound)add(button("Create FitTrack account"){
                    if(!valid())return@button
                    if(password.text.length<8){password.error="Use at least 8 characters";info("Use at least 8 characters");password.requestFocus();return@button}
                    val address=email.text.toString().trim()
                    val secret=password.text.toString()
                    password.text.clear()
                    task("Creating your account…",{controller.signUp(address,secret)},{result->
                        info(when(result){
                            FitTrackCloudApi.SignUpResult.CONFIRMATION_REQUIRED->"Check your email for the confirmation link, then return here to sign in."
                            FitTrackCloudApi.SignUpResult.SIGNUP_COMPLETE->"Account created. Sign in to review and enable cloud sync."
                        })
                    },{info("Couldn't create the account. Check your connection or try signing in if the account already exists.")})
                },7)
                if(status.enabled)add(button("Pause & disconnect"){
                    confirm("Pause cloud sync?","This stops cloud sync and keeps local records unchanged.","Pause"){
                        runAndReload("Pausing cloud sync…"){controller.pause();"Cloud sync paused."}
                    }
                },7)
            }
            busy(false)
        }
        add(text("Checking cloud status…",14f,true));message=panel.getChildAt(0) as TextView
        load()
    }
}
