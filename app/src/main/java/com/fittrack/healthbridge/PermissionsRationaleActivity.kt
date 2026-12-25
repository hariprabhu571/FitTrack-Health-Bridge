package com.fittrack.healthbridge
import android.app.Activity
import android.os.Bundle
import android.widget.LinearLayout
class PermissionsRationaleActivity:Activity(){
 override fun onCreate(savedInstanceState:Bundle?){
  super.onCreate(savedInstanceState)
  val c=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
  c.addView(FitTrackUi.label(this,"Read-only access",20f,false,true))
  c.addView(FitTrackUi.label(this,"FitTrack reads permitted activity, sleep, nutrition and body records for your dashboard and trends. The cache stays on this phone. You can revoke access in Health Connect settings.",16f))
  FitScreen.style(this,c);FitScreen.show(this,"Health Connect",c)
 }
}