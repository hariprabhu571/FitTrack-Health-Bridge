package com.fittrack.healthbridge

import android.os.Bundle
import android.content.Intent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.*
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.reflect.KClass

class MainActivity : ComponentActivity() {
 private lateinit var output: TextView
 private val types = listOf(WeightRecord::class, StepsRecord::class, SleepSessionRecord::class, NutritionRecord::class, BodyFatRecord::class, HydrationRecord::class)
 private val permissions = types.map { HealthPermission.getReadPermission(it) }.toSet()
 private val launcher = registerForActivityResult(PermissionController.createRequestPermissionResultContract()) { granted ->
  output.text = "Granted ${granted.size} of ${permissions.size} permissions. Tap Check records."
 }
 override fun onCreate(savedInstanceState: Bundle?) {
  super.onCreate(savedInstanceState)
  val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24,32,24,24) }
  layout.addView(TextView(this).apply { text = "FitTrack Health Bridge\nRead-only · Last 7 days"; textSize = 22f })
  layout.addView(Button(this).apply { text = "Grant Health Connect access"; setOnClickListener {
   if (HealthConnectClient.getSdkStatus(this@MainActivity) == HealthConnectClient.SDK_AVAILABLE) launcher.launch(permissions)
   else output.text = "Health Connect is unavailable."
  } })
  layout.addView(Button(this).apply { text = "Check records"; setOnClickListener { checkRecords() } })
  layout.addView(Button(this).apply { text = "Scan HB-411 Bluetooth"; setOnClickListener { startActivity(Intent(this@MainActivity, BluetoothScanActivity::class.java)) } })
  layout.addView(Button(this).apply { text = "Progress dashboard"; setOnClickListener { startActivity(Intent(this@MainActivity, ProgressDashboardActivity::class.java)) } })
  layout.addView(Button(this).apply { text = "Interactive body view"; setOnClickListener { startActivity(Intent(this@MainActivity, BodyModelActivity::class.java)) } })
  layout.addView(Button(this).apply { text = "Body measurements"; setOnClickListener { startActivity(Intent(this@MainActivity, BodyMeasurementsActivity::class.java)) } })
  output = TextView(this).apply { text = "Nothing uploaded. Grant access to check records."; textSize = 17f }
  layout.addView(output)
  layout.addView(FitTrackBottomNav.create(this))
  setContentView(ScrollView(this).apply { addView(layout) })
 }
 private fun checkRecords() {
  if (HealthConnectClient.getSdkStatus(this) != HealthConnectClient.SDK_AVAILABLE) { output.text = "Health Connect unavailable"; return }
  lifecycleScope.launch {
   try {
    val client = HealthConnectClient.getOrCreate(this@MainActivity)
    val granted = client.permissionController.getGrantedPermissions()
    val range = TimeRangeFilter.between(Instant.now().minus(7, ChronoUnit.DAYS), Instant.now())
    val lines = mutableListOf("Health Connect records, last 7 days:")
    suspend fun <T : Record> count(type: KClass<T>, label: String) {
     if (HealthPermission.getReadPermission(type) !in granted) { lines.add("$label: permission missing"); return }
     var token: String? = null
     var total = 0
     do {
      val page = client.readRecords(ReadRecordsRequest(recordType=type, timeRangeFilter=range, pageSize=1000, pageToken=token))
      total += page.records.size
      token = page.pageToken
     } while (token != null)
     lines.add("$label: $total records")
    }
    count(WeightRecord::class,"Weight")
    count(StepsRecord::class,"Steps")
    count(SleepSessionRecord::class,"Sleep")
    count(NutritionRecord::class,"Nutrition (last 7 days)")
    if (HealthPermission.getReadPermission(NutritionRecord::class) in granted) {
     val allTime = TimeRangeFilter.after(Instant.EPOCH)
     var pageToken: String? = null
     var nutritionTotal = 0
     var latestNutrition: Instant? = null
     do {
      val page = client.readRecords(ReadRecordsRequest(recordType=NutritionRecord::class, timeRangeFilter=allTime, pageSize=1000, pageToken=pageToken))
      nutritionTotal += page.records.size
      page.records.forEach { record -> if (latestNutrition == null || record.startTime.isAfter(latestNutrition)) latestNutrition = record.startTime }
      pageToken = page.pageToken
     } while (pageToken != null)
     lines.add("Nutrition (all available): $nutritionTotal records")
     lines.add("Latest nutrition: ${latestNutrition ?: "none"}")
    }
    count(BodyFatRecord::class,"Body fat")
    count(HydrationRecord::class,"Hydration")
    output.text = lines.joinToString("\n")
   } catch (e: Exception) { output.text = "Read failed: ${e.message}" }
  }
 }
}