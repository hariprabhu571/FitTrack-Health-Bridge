package com.fittrack.healthbridge
import android.app.Activity
import android.os.Bundle
import android.widget.TextView
class PermissionsRationaleActivity : Activity() {
 override fun onCreate(savedInstanceState: Bundle?) {
  super.onCreate(savedInstanceState)
  setContentView(TextView(this).apply {
   text = "FitTrack Health Bridge requests read-only Health Connect access to show local health record counts. No records are uploaded. You can revoke access in Health Connect settings."
   textSize = 18f
   setPadding(24,40,24,24)
  })
 }
}