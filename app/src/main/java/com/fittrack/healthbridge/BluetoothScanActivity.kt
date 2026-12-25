package com.fittrack.healthbridge

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import java.io.BufferedReader
import java.io.InputStreamReader
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattCharacteristic
import java.util.UUID
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothDevice
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.widget.EditText
import android.widget.Spinner
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class BluetoothScanActivity : Activity(), DemoSession {
    override val demoSession by lazy { Demo.current(baseContext) }
    override fun getSharedPreferences(name:String?,mode:Int):android.content.SharedPreferences =
        super.getSharedPreferences(Demo.file(name,demoSession),mode)

 private lateinit var status: TextView
 private lateinit var ageInput: EditText
 private lateinit var heightInput: EditText
 private lateinit var sexInput: Spinner
 private lateinit var compositionOutput: TextView
 private var lastReading: Hb411BroadcastDecoder.Reading? = null
 private var lastSavedSession = ""
 private var sawActiveReading = false
 private var historyOutput: TextView? = null
 private var liveOutput: TextView? = null
 private val scanLifetime = BleScanLifetime()
 private val scanning get() = scanLifetime.active
 private fun acceptsScanCallback() = !demoSession && scanLifetime.acceptsCallback(isFinishing,isDestroyed)
 private var diagnosticMode = false
 private val diagnosticSamples = mutableListOf<String>()
 private val stageMarkers = mutableListOf<String>()
 private var lastPayload = ""
 private var lastCaptureReport = ""
 private var latestDecoded = "No verified weight decoded yet"
 private var decodedCount = 0
 private val uniquePayloads = mutableSetOf<String>()
 private val decodedStatusCounts = sortedMapOf<Int, Int>()
 private var hardwareStableTrueCount = 0
 private var hardwareStableFalseCount = 0
 private val measurementTracker = Hb411MeasurementTracker()
 private var lastHardwareStableKg: Double? = null
 private var completedCandidateKg: Double? = null
 private var completionWithoutStableCount = 0
 private var candidateWeightKg: Double? = null
 private var candidateSinceMs = 0L
 private var candidateLastMs = 0L
 private var candidateSamples = 0
 private var candidateSettled = false
 private var distinctDecodedWeights = mutableSetOf<String>()
 private var captureStage = "ESTIMATED_IDLE"
 private var previousPayload: String? = null
 private var changeCount = 0
 private var lastChangeAt = 0L
 private fun autoClassify(raw: String) {
  val now = SystemClock.elapsedRealtime()
  if (previousPayload != null && previousPayload != raw) {
   changeCount++
   lastChangeAt = now
  }
  previousPayload = raw
  val next = when {
   changeCount >= 3 && now - lastChangeAt >= 2500L -> "ESTIMATED_QUIET_PAYLOAD"
   changeCount >= 3 -> "ESTIMATED_ACTIVE_PAYLOAD"
   else -> "ESTIMATED_ADVERTISING"
  }
  if (next != captureStage) {
   captureStage = next
   stageMarkers.add("[AUTO $next] +" + (now - captureStart) + "ms")
  }
 }
 private var captureStart = 0L
 private val clockFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

 private fun markStage(stage: String) {
  if (!diagnosticMode || captureStart == 0L) {
   status.append("\nStart advertising capture before marking stages.")
   return
  }
  captureStage = stage
  stageMarkers.add("[MARK $stage] +" + (SystemClock.elapsedRealtime() - captureStart) + "ms " + clockFormat.format(Date()))
  showCaptureReport()
 }
 private fun showCaptureReport() {
  val report = "HB-411 advertising capture (no GATT connection)\nAuto stages are packet-activity estimates, not verified scale state or weight.\nStage: " + captureStage +
   "\nDecoded: " + latestDecoded + "\nVerified decoded packets: " + decodedCount +
   "\nCandidate: " + (candidateWeightKg?.let { "%.2f kg | repeated=%d | settled=%s | hardware stable NOT confirmed".format(Locale.US, it, candidateSamples, candidateSettled) } ?: "none") +
   "\nDistinct decoded weights: " + distinctDecodedWeights.size +
   "\nUnique advertising payloads: " + uniquePayloads.size +
   "\nDecoded status counts: " + decodedStatusCounts.entries.joinToString { "${it.key}=${it.value}" } +
   "\nDecoded hardware stable flags: true=$hardwareStableTrueCount, false=$hardwareStableFalseCount" +
   "\nLast hardware-confirmed stable weight: " + (lastHardwareStableKg?.let { "%.2f kg".format(Locale.US, it) } ?: "none") +
   "\nCompleted candidate (NOT hardware confirmed): " + (completedCandidateKg?.let { "%.2f kg".format(Locale.US, it) } ?: "none") +
   "\nCompletion packets without stable flag: $completionWithoutStableCount" +
   "\nHealth Connect write: DISABLED (manual validation stage)" +
   "\nSamples: " + diagnosticSamples.size + " (including repeated payloads, capped at 250)" +
   "\n\nStage markers (recorded independently):\n" + stageMarkers.joinToString("\n") +
   "\n\nRaw BLE advertising packets:\n" + diagnosticSamples.joinToString("\n\n")
  lastCaptureReport = report
  status.text = report
 }
 private var gatt: BluetoothGatt? = null
 private var connectionStartedAt = 0L
 private var connectionAttempt = 0
 private val cccd = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
 private val subscriptions = ArrayDeque<BluetoothGattCharacteristic>()
 private val measurementLog = mutableListOf<String>()
 private fun hex(data: ByteArray) = data.joinToString("") { "%02X".format(it.toInt() and 255) }
 private fun logMeasurement(message: String) {
  runOnUiThread {
   measurementLog.add(message)
   if (measurementLog.size > 150) measurementLog.removeAt(0)
   status.append("\n" + message)
  }
 }
 @Suppress("DEPRECATION")
 private fun subscribeNext(g: BluetoothGatt) {
  if (gatt !== g) return
  val ch = if (subscriptions.isEmpty()) null else subscriptions.removeFirst()
  if (ch == null) { logMeasurement("Subscription setup complete. Step on scale to observe raw notifications."); return }
  if (!g.setCharacteristicNotification(ch, true)) {
   logMeasurement("Local notification enable failed: ${ch.uuid}")
   subscribeNext(g)
   return
  }
  val descriptor = ch.getDescriptor(cccd)
  if (descriptor == null) {
   logMeasurement("No CCCD: ${ch.uuid}")
   subscribeNext(g)
   return
  }
  val value = if (ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0)
   BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
  val started = if (Build.VERSION.SDK_INT >= 33) {
   g.writeDescriptor(descriptor, value) == BluetoothGatt.GATT_SUCCESS
  } else {
   descriptor.value = value
   g.writeDescriptor(descriptor)
  }
  if (!started) {
   logMeasurement("CCCD write could not start: ${ch.uuid}")
   subscribeNext(g)
  }
 }
 private val scaleAddress = "FF:FF:00:20:15:EC"
 private var scannedScale: BluetoothDevice? = null
 private var lastRssi: Int? = null
 private val gattCallback = object : BluetoothGattCallback() {
  override fun onConnectionStateChange(g: BluetoothGatt, code: Int, state: Int) {
   val elapsed = SystemClock.elapsedRealtime() - connectionStartedAt
   runOnUiThread { status.append("\nAttempt $connectionAttempt after ${elapsed}ms; Connection state: $state, code: $code" + if (code == 147) " (GATT connection failed; exact cause unknown)" else "") }
   if (code == BluetoothGatt.GATT_SUCCESS && state == BluetoothProfile.STATE_CONNECTED) {
    if (!g.discoverServices()) runOnUiThread { status.append("\nDiscovery could not start") }
   } else if (state == BluetoothProfile.STATE_DISCONNECTED || code != BluetoothGatt.GATT_SUCCESS) {
    subscriptions.clear()
    g.close()
    if (gatt === g) gatt = null
   }
  }
  override fun onServicesDiscovered(g: BluetoothGatt, code: Int) {
   val report = if (code != BluetoothGatt.GATT_SUCCESS) "Discovery failed: $code" else
    g.services.joinToString("\n\n") { service ->
     "Service: SERVICE_UUID\n".replace("SERVICE_UUID", service.uuid.toString()) + service.characteristics.joinToString("\n") { ch ->
      val flags = mutableListOf<String>()
      if (ch.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) flags.add("READ")
      if (ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) flags.add("NOTIFY")
      if (ch.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) flags.add("INDICATE")
      if (ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) flags.add("WRITE")
      "  Characteristic: " + ch.uuid.toString() + " [" + flags.joinToString() + "]"
     }
    }
   runOnUiThread { status.text = "HB-411 GATT discovery\\n\\n$report\\n\\nListening for raw notifications (no decoding yet)." }
   if (code == BluetoothGatt.GATT_SUCCESS) {
    subscriptions.clear()
    g.services.forEach { service -> service.characteristics.forEach { ch ->
     if (ch.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0)
      subscriptions.add(ch)
    } }
    logMeasurement("Notifiable characteristics: ${subscriptions.size}")
    subscribeNext(g)
   }
  }
 @Suppress("DEPRECATION")
 override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
  logMeasurement("NOTIFY ${characteristic.uuid}: ${hex(characteristic.value ?: byteArrayOf())}")
 }
 override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
  logMeasurement("NOTIFY ${characteristic.uuid}: ${hex(value)}")
 }
 override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, statusCode: Int) {
  logMeasurement("CCCD ${descriptor.characteristic.uuid}: status $statusCode")
  subscribeNext(g)
 }
 }
 private fun connectScale() {
  if(isFinishing || isDestroyed)return
  if(demoSession){Demo.blocked(this);return}
  if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
   requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 102)
   return
  }
  val adapter = (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter
  if (adapter == null || !adapter.isEnabled) { feedback("Enable Bluetooth first."); return }
  try {
   gatt?.close()
   gatt = null
   subscriptions.clear()
   measurementLog.clear()
   connectionAttempt++
   connectionStartedAt = SystemClock.elapsedRealtime()
   status.text = "Connecting to HB-411... Attempt $connectionAttempt; keep scale awake."
   val device: BluetoothDevice = scannedScale ?: run { status.text = "Scan first to locate HB-411, then connect using the scanned device."; return }
   status.append("\nUsing scanned device: " + device.address + ", RSSI: " + lastRssi)
   gatt = device.connectGatt(this, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
  } catch (e: Exception) { status.text = "Connection error: " + e.message }
 }

 private val handler = Handler(Looper.getMainLooper())
 private val found = linkedMapOf<String, String>()
 private val callback = object : ScanCallback() {
  override fun onScanResult(callbackType: Int, result: ScanResult) {
   if(!acceptsScanCallback())return
   val name = result.scanRecord?.deviceName ?: "Unnamed"
   val address = result.device.address
   val services = result.scanRecord?.serviceUuids?.joinToString { it.uuid.toString() } ?: "none advertised"
   found[address] = "$name | $address | RSSI ${result.rssi} dBm | Services: $services"
   if (address.equals(scaleAddress, ignoreCase = true)) {
    if (diagnosticMode) {
     val raw = result.scanRecord?.bytes?.joinToString("") { "%02X".format(it.toInt() and 255) } ?: "none"
     uniquePayloads.add(raw)
     autoClassify(raw)
     val decoded = Hb411BroadcastDecoder.decode(result.scanRecord)
     if (decoded.reading != null) {
      val reading = decoded.reading
      lastReading = reading
      if (lastSavedSession.isEmpty()) liveOutput?.text = "Live\n%.2f kg\nStand still".format(Locale.US, reading.weightKg)
      decodedCount++
      decodedStatusCounts[reading.status] = (decodedStatusCounts[reading.status] ?: 0) + 1
      val decision = measurementTracker.observe(reading.weightKg, reading.stable, reading.status)
      if (reading.stable) hardwareStableTrueCount++ else hardwareStableFalseCount++
      lastHardwareStableKg = decision.hardwareConfirmedKg
      completedCandidateKg = if (decision.completedWithoutStable) decision.candidateKg else null
      if (reading.status == 255 && !reading.stable) completionWithoutStableCount++
      val now = SystemClock.elapsedRealtime()
      val key = "%.2f".format(Locale.US, reading.weightKg)
      distinctDecodedWeights.add(key)
      if (candidateWeightKg == null || kotlin.math.abs(candidateWeightKg!! - reading.weightKg) > 0.01 || now - candidateLastMs > 3000L) {
       candidateWeightKg = reading.weightKg
       candidateSinceMs = now
       candidateSamples = 1
       candidateSettled = false
      } else {
       candidateSamples++
       candidateSettled = candidateSamples >= 5 && now - candidateSinceMs >= 2000L
      }
      candidateLastMs = now
      if (reading.status in 0..3) sawActiveReading = true
      if (candidateSettled && sawActiveReading && lastSavedSession.isEmpty() && reading.status == 255 && reading.adc in 1..1000) handler.post { if(acceptsScanCallback() && lastSavedSession.isEmpty() && lastReading===reading) calculateComposition(autoSave = true) }
      latestDecoded = "%.2f kg | stable=%s | status=%d | ADC=%d | alg=%d".format(Locale.US, reading.weightKg, reading.stable, reading.status, reading.adc, reading.algorithmId)
     } else if (decodedCount == 0) latestDecoded = decoded.reason
     if (diagnosticSamples.size < 250) {
      lastPayload = raw
      diagnosticSamples.add("[" + captureStage + "] +" + (SystemClock.elapsedRealtime() - captureStart) + "ms " + clockFormat.format(Date()) + " | RSSI " + result.rssi + " dBm | payload: " + raw)
     }
     showCaptureReport()
    }
    scannedScale = result.device
    lastRssi = result.rssi
   }
   if (!diagnosticMode) status.text = "Devices found: ${found.size}\n\n" + found.values.joinToString("\n\n")
  }
  override fun onScanFailed(errorCode: Int) {
   if(!acceptsScanCallback())return
   scanLifetime.stop()
   handler.removeCallbacksAndMessages(null)
   feedback("Scan failed (code $errorCode)");measureButton.isEnabled=true;measureButton.text="Try again"
  }
 }
 private lateinit var historyList:LinearLayout
 private lateinit var savedPanel:LinearLayout
 private var normal=false
 private lateinit var measureButton:Button
 private fun feedback(message:String){status.text=message;if(normal)liveOutput?.text=message}
 override fun onCreate(savedInstanceState: Bundle?) {
  if(FitTrackTheme.isDark(this)) setTheme(android.R.style.Theme_Material_NoActionBar)
  super.onCreate(savedInstanceState)
  val palette = FitTrackTheme.palette(this)
  val density = resources.displayMetrics.density
  val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24,32,24,24); setBackgroundColor(palette.background) }
  val section=intent.getStringExtra("section")?:"live"
  normal=section=="live"
  val profile=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
  val history=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
  val advanced=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
  val saved=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
  savedPanel=saved
  if(!normal)layout.addView(FitTrackUi.label(this,"Scale records",15f,true,true))
  liveOutput=FitTrackUi.label(this,"Ready to measure",24f,false,true).apply{
    gravity=android.view.Gravity.CENTER
    setPadding(24,68,24,68);background=FitTrackUi.round(this@BluetoothScanActivity,palette.surface,18,palette.divider)
  }
  val dial=android.widget.FrameLayout(this).apply{
   minimumHeight=FitTrackUi.dp(this@BluetoothScanActivity,216)
   background=FitTrackUi.round(this@BluetoothScanActivity,palette.surface,18,palette.divider)
  }
  val track=FitTrackUi.Ring(this,null)
  val side=FitTrackUi.dp(this,212)
  dial.addView(track,android.widget.FrameLayout.LayoutParams(side,side,android.view.Gravity.CENTER))
  val waiting=android.widget.ProgressBar(this).apply{
    isIndeterminate=true;indeterminateTintList=android.content.res.ColorStateList.valueOf(palette.accent);visibility=android.view.View.GONE
  }
  dial.addView(waiting,android.widget.FrameLayout.LayoutParams(side,side,android.view.Gravity.CENTER))
  liveOutput!!.apply{
    textSize=20f;setPadding(0,0,0,0);background=null
    addTextChangedListener(object:android.text.TextWatcher{
      override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
      override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){}
      override fun afterTextChanged(s:android.text.Editable?){
        val active=s.toString().startsWith("Live") || s.toString().startsWith("Listening")
        waiting.visibility=if(active)android.view.View.VISIBLE else android.view.View.GONE
        track.visibility=if(active)android.view.View.GONE else android.view.View.VISIBLE
        setTextColor(if(s.toString().startsWith("Saved"))palette.success else palette.text)
      }
    })
  }
  dial.addView(liveOutput,android.widget.FrameLayout.LayoutParams(FitTrackUi.dp(this,174),-2,android.view.Gravity.CENTER))
  layout.addView(dial)
  layout.addView(FitTrackUi.label(this,if(demoSession)"Sample preview only. Bluetooth is off in demo." else "Step on the scale after starting. Stay still until saved.",16f,true))
  measureButton=Button(this).apply{text=if(demoSession)"Preview measurement" else "Start measurement · 25 s"
    setOnClickListener{
      if(demoSession)liveOutput?.text="Demo reading · 90.00 kg" else {diagnosticMode=true;scan()}
    }}
  layout.addView(measureButton)
  layout.addView(saved)
  fun route(label:String,id:String){layout.addView(Button(this).apply{text=label;setOnClickListener{startActivity(Intent(this@BluetoothScanActivity,BluetoothScanActivity::class.java).putExtra("section",id))}})}
  profile.addView(FitTrackUi.label(this,"Profile for composition estimates",18f,false,true))
      ageInput = EditText(this).apply { hint = "Age (years)"; inputType = 2 }
  heightInput = EditText(this).apply { hint = "Height (cm)"; inputType = 2 }
  sexInput = Spinner(this).apply { adapter = ArrayAdapter(this@BluetoothScanActivity, android.R.layout.simple_spinner_dropdown_item, listOf("Male", "Female", "Not set")) }
  profile.addView(FitTrackUi.label(this,"Age · years",14f,true));profile.addView(ageInput)
  profile.addView(FitTrackUi.label(this,"Height · cm",14f,true));profile.addView(heightInput)
  profile.addView(FitTrackUi.label(this,"Sex used for estimates",14f,true));profile.addView(sexInput)
  restoreProfile()
  profile.addView(Button(this).apply { text = "Save profile"; setOnClickListener { saveProfile() } })
  advanced.addView(Button(this).apply {
   text = "Scale history import / export"
   setOnClickListener { startActivity(Intent(this@BluetoothScanActivity,BluetoothScanActivity::class.java).putExtra("section","history")) }
  })
  advanced.addView(Button(this).apply { text = "Calculate body composition from latest scale reading"; setOnClickListener { calculateComposition() } })
  compositionOutput = TextView(this).apply { text = "Body composition: scan first, then calculate."; textSize = 17f }
  advanced.addView(compositionOutput)
  history.addView(TextView(this).apply { text = if (demoSession) "Sample weight measurements" else "Saved on this phone"; textSize = 19f })
  historyOutput = TextView(this).apply{visibility=android.view.View.GONE}
  history.addView(historyOutput)
  if (demoSession) history.addView(FitTrackUi.label(this,"Exit demo to import or export history.",14f,true))
  history.addView(Button(this).apply { text = "Refresh history"; setOnClickListener { refreshHistory() } })
  history.addView(Button(this).apply {
   text = "Export history to file"
   setOnClickListener { exportHistory() }
   isEnabled = !demoSession
   if (demoSession) alpha = .55f
  })
  history.addView(Button(this).apply {
   text = "Import history from file"
   setOnClickListener { importHistory() }
   isEnabled = !demoSession
   if (demoSession) alpha = .55f
  })
  historyList=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL};history.addView(historyList)
  refreshHistory()
  advanced.addView(Button(this).apply { text = "Scan 12 seconds"; setOnClickListener { diagnosticMode = false; scan() } })
  advanced.addView(Button(this).apply { text = "Capture HB-411 advertising (25 seconds)"; setOnClickListener { diagnosticMode = true; scan() } })
  advanced.addView(Button(this).apply { text = "Optional mark: Scale OFF"; setOnClickListener { markStage("OFF") } })
  advanced.addView(Button(this).apply { text = "Optional mark: Scale ON"; setOnClickListener { markStage("ON") } })
  advanced.addView(Button(this).apply { text = "Optional mark: Weight stable"; setOnClickListener { markStage("STABLE") } })
  advanced.addView(Button(this).apply { text = "Connect HB-411 and discover services"; setOnClickListener { connectScale() } })
  advanced.addView(Button(this).apply { text = "Copy full diagnostic report"; setOnClickListener {
   if(demoSession){Demo.blocked(this@BluetoothScanActivity);return@setOnClickListener}
   val report = if (lastCaptureReport.isNotBlank()) lastCaptureReport else status.text.toString()
   val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
   clipboard.setPrimaryClip(ClipData.newPlainText("HB-411 diagnostics", report))
   Toast.makeText(this@BluetoothScanActivity, "Report copied", Toast.LENGTH_SHORT).show()
  } })
  advanced.addView(Button(this).apply { text = "Disconnect scale"; setOnClickListener { gatt?.disconnect(); gatt?.close(); gatt = null; status.text = "Disconnected." } })
  status = TextView(this).apply { text = "Turn on Bluetooth and wake the scale before scanning."; textSize = 15f }
  advanced.addView(status)
  val (title,body)=when(section){
   "profile"->"Scale profile" to profile
   "advanced"->"Scale diagnostics" to advanced
   "history"->"Measurement history" to history
   else->"Measure now" to layout
  }
  FitScreen.style(this,body)
  measureButton.background=FitTrackUi.ripple(this,palette.accent,16);measureButton.setTextColor(palette.background);measureButton.textSize=16f;measureButton.minimumHeight=FitTrackUi.dp(this,48)
  FitScreen.show(this,title,body)
 }
 override fun onResume(){super.onResume();if(::savedPanel.isInitialized && !scanning){restoreProfile();refreshHistory()}}

     private fun restoreProfile() {
  val prefs = getSharedPreferences("hb411_profile", Context.MODE_PRIVATE)
  if (prefs.contains("age")) ageInput.setText(prefs.getInt("age", 0).toString())
  if (prefs.contains("height")) heightInput.setText(prefs.getInt("height", 0).toString())
  sexInput.setSelection(when(prefs.getInt("sex", -1)){0->0;1->1;else->2})
 }
 private fun saveProfile(): Boolean {
  val age = ageInput.text.toString().toIntOrNull()
  val height = heightInput.text.toString().toIntOrNull()
  if (age == null || age !in 1..120 || height == null || height !in 80..250 || sexInput.selectedItemPosition !in 0..1) {
   Toast.makeText(this, "Enter valid age, height and sex first.", Toast.LENGTH_SHORT).show()
   return false
  }
  getSharedPreferences("hb411_profile", Context.MODE_PRIVATE).edit()
   .putInt("age", age).putInt("height", height)
   .putInt("sex", sexInput.selectedItemPosition).apply()
  Toast.makeText(this, "Profile saved on this phone.", Toast.LENGTH_SHORT).show()
  return true
 }
 private fun calculateComposition(autoSave: Boolean = false) {
  if(autoSave && !acceptsScanCallback())return
  val reading = lastReading ?: run { compositionOutput.text = "No decoded HB-411 reading. Capture advertising first."; return }
  val age = ageInput.text.toString().toIntOrNull()
  val height = heightInput.text.toString().toIntOrNull()
  if (age == null || height == null || age !in 1..120 || height !in 80..250 || sexInput.selectedItemPosition !in 0..1) {
   compositionOutput.text = "Enter valid age (1–120), height (80–250 cm) and sex."
   return
  }
  if (reading.adc !in 1..1000) {
   compositionOutput.text = "Weight: %.2f kg. Impedance unavailable; body composition cannot be calculated.".format(Locale.US, reading.weightKg)
   return
  }
  val sex = if (sexInput.selectedItemPosition == 0) Sex.Male else Sex.Female
  getSharedPreferences("hb411_profile", Context.MODE_PRIVATE).edit()
   .putInt("age", age).putInt("height", height)
   .putInt("sex", sexInput.selectedItemPosition).apply()
  val result = JinghuaweiAlgorithm.calculate(reading.weightKg, reading.adc, sex, age, height)
  compositionOutput.text = if (result == null) "Invalid body composition inputs." else
   "Weight: %.2f kg | ADC: %d | Algorithm ID: %d\nBMI: %.1f\nBody fat: %.1f%%\nSubcutaneous fat: %.1f%%\nVisceral fat index: %d\nMuscle: %.1f%%\nWater: %.1f%%\nProtein: %.1f%%\nBone mass: %.1f kg\nBMR: %d kcal/day\nBody age: %d\n\nThese values are estimated from weight, impedance and profile, not individually transmitted by the scale. Estimates calculated from scale impedance and profile.".format(Locale.US, reading.weightKg, reading.adc, reading.algorithmId, result.bmi, result.bodyFatPercent, result.subcutaneousFatPercent, result.visceralFat, result.musclePercent, result.waterPercent, result.proteinPercent, result.boneMassKg, result.bmrKcal, result.bodyAge)
  if (result==null && normal) feedback("Could not estimate composition. Check profile and retry.")
  if (result != null && autoSave) {
   val key = "%.2f-%d-%d-%d-%s".format(Locale.US, reading.weightKg, reading.adc, age, height, sex.name)
   if (lastSavedSession != key) {
    lastSavedSession = key
    val prefs = getSharedPreferences("hb411_history", Context.MODE_PRIVATE)
    val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
    val line = "$timestamp | %.2f kg | BMI %.1f | Fat %.1f%% | Muscle %.1f%% | Water %.1f%% | Protein %.1f%% | Bone %.1f kg | BMR %d | Visceral %d | Subcutaneous %.1f%% | Body age %d".format(Locale.US, reading.weightKg, result.bmi, result.bodyFatPercent, result.musclePercent, result.waterPercent, result.proteinPercent, result.boneMassKg, result.bmrKcal, result.visceralFat, result.subcutaneousFatPercent, result.bodyAge)
    val old = prefs.getString("records", "").orEmpty()
    prefs.edit().putString("records", (line + "\n" + old)).apply()
    refreshHistory()
    liveOutput?.text = "Saved\n%.2f kg".format(Locale.US, reading.weightKg)
   }
  }
 }
 private fun refreshHistory() {
  savedPanel.removeAllViews();savedPanel.addView(SavedMetrics.panel(this,true))
  val history = getSharedPreferences("hb411_history", Context.MODE_PRIVATE).getString("records", "").orEmpty()
  historyList.removeAllViews()
  if(intent.getStringExtra("section")=="history"){
   val p=FitTrackTheme.palette(this)
   val entries=ScaleHistory.parse(history)
   if(entries.isEmpty())historyList.addView(FitTrackUi.label(this,"No saved measurements yet.",14f,true))
   entries.take(60).forEach{entry->
    val box=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(34,32,34,32);background=FitTrackUi.round(this@BluetoothScanActivity,p.surface,15,p.divider)}
    box.addView(FitTrackUi.label(this,FitTrackDisplayFormat.scaleTimestamp(this,entry.timestamp),13f,true))
    box.addView(FitTrackUi.label(this,"%.2f kg".format(Locale.US,entry.metrics.getValue("Weight")),23f,false,true))
    box.addView(FitTrackUi.label(this,entry.metrics.filterKeys{it!="Weight"}.entries.joinToString("   ·   "){(k,v)->"$k $v"+ScaleHistory.units[k].orEmpty()},14f,true))
    historyList.addView(box,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=FitTrackUi.dp(this@BluetoothScanActivity,8)})
   }
   if(entries.size>60)historyList.addView(FitTrackUi.label(this,
    if(demoSession) "Showing the latest 60 sample records." else "Showing the latest 60. Export includes all saved records.",13f,true))
  }
 }
 private fun exportHistory() {
  if(demoSession){Demo.blocked(this);return}
  val records = getSharedPreferences("hb411_history", Context.MODE_PRIVATE).getString("records", "").orEmpty()
  if (records.isBlank()) { Toast.makeText(this, "No history to export", Toast.LENGTH_SHORT).show(); return }
  val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
   addCategory(Intent.CATEGORY_OPENABLE)
   type = "text/plain"
   putExtra(Intent.EXTRA_TITLE, "fittrack-hb411-history.txt")
  }
  startActivityForResult(intent, 301)
 }
 private fun importHistory() {
  if(demoSession){Demo.blocked(this);return}
  val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
   addCategory(Intent.CATEGORY_OPENABLE)
   type = "text/plain"
  }
  startActivityForResult(intent, 302)
 }
 @Deprecated("Android activity result compatibility")
 override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
  super.onActivityResult(requestCode, resultCode, data)
  if(demoSession)return
  if (resultCode != Activity.RESULT_OK) return
  val uri: Uri = data?.data ?: return
  try {
   val prefs = getSharedPreferences("hb411_history", Context.MODE_PRIVATE)
   if (requestCode == 301) {
    val records = prefs.getString("records", "").orEmpty()
    contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(records) }
     ?: throw IllegalStateException("Cannot open destination")
    Toast.makeText(this, "History exported", Toast.LENGTH_LONG).show()
   } else if (requestCode == 302) {
    val incoming = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
     ?: throw IllegalStateException("Cannot open file")
    if (incoming.length > 10_000_000 || incoming.lines().any { it.isNotBlank() && !it.matches(Regex("""^\d{4}-\d{2}-\d{2} .*\| .*""")) })
     throw IllegalArgumentException("Invalid history file")
    val existing = prefs.getString("records", "").orEmpty()
    val merged = (incoming.lines() + existing.lines()).filter { it.isNotBlank() }.distinct().joinToString("\n")
    prefs.edit().putString("records", merged).apply()
    refreshHistory()
    Toast.makeText(this, "History imported", Toast.LENGTH_LONG).show()
   }
  } catch (e: Exception) { Toast.makeText(this, "History operation failed: ${e.message}", Toast.LENGTH_LONG).show() }
 }
 private fun scan() {
  if(isFinishing || isDestroyed)return
  if(demoSession){Demo.blocked(this);return}
  val permissions = if (Build.VERSION.SDK_INT >= 31)
   arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
   else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
  val missing = permissions.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
  if (missing.isNotEmpty()) {
   requestPermissions(missing.toTypedArray(), 101)
   return
  }
  val adapter = (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter
  if (adapter == null || !adapter.isEnabled) { feedback("Enable Bluetooth first."); return }
  if (scanning) return
  if(normal && ((ageInput.text.toString().toIntOrNull()?:0) !in 1..120 || (heightInput.text.toString().toIntOrNull()?:0) !in 80..250)){feedback("Add age and height in My profile first.");return}
  val scanner = adapter.bluetoothLeScanner ?: run { feedback("BLE scanner unavailable."); return }
  found.clear()
  diagnosticSamples.clear()
  stageMarkers.clear()
  lastCaptureReport = ""
  latestDecoded = "No verified weight decoded yet"
  decodedCount = 0
  uniquePayloads.clear()
  decodedStatusCounts.clear()
  hardwareStableTrueCount = 0
  hardwareStableFalseCount = 0
  measurementTracker.reset()
  lastReading = null
  lastSavedSession = ""
  sawActiveReading = false
  liveOutput?.text = "Listening…\nStep on the scale"
  compositionOutput.text = "Body composition: awaiting scale reading"
  lastHardwareStableKg = null
  completedCandidateKg = null
  completionWithoutStableCount = 0
  candidateWeightKg = null
  candidateSinceMs = 0L
  candidateLastMs = 0L
  candidateSamples = 0
  candidateSettled = false
  distinctDecodedWeights.clear()
  lastPayload = ""
  captureStage = "ESTIMATED_IDLE"
  previousPayload = null
  changeCount = 0
  lastChangeAt = 0L
  captureStart = SystemClock.elapsedRealtime()
  scannedScale = null
  lastRssi = null
  status.text = if (diagnosticMode) "Capturing advertising for 25 seconds. Start with scale OFF, then wake it." else "Scanning... step on scale to wake it."
  if (diagnosticMode) stageMarkers.add("[AUTO ESTIMATED_IDLE] +0ms")
  try {
   if(!scanLifetime.start())return
   handler.removeCallbacksAndMessages(null)
   val settings = ScanSettings.Builder()
    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
    .build()
   scanner.startScan(null, settings, callback)
   measureButton.isEnabled=false;measureButton.text="Listening…"
   handler.postDelayed({
    if (scanLifetime.stop()) {
     try { scanner.stopScan(callback) } catch (_: Exception) {}
     measureButton.isEnabled=true;measureButton.text=if(lastSavedSession.isEmpty())"Try again" else "Measure again"
     if (found.isEmpty()) status.text = "No BLE devices found. Wake scale and retry."
     else status.append("\n\nScan complete.")
     if(diagnosticMode && lastSavedSession.isEmpty()) liveOutput?.text = "No new reading\nTry again"
    }
   }, if (diagnosticMode) 25000L else 12000L)
  } catch (e: Exception) { scanLifetime.stop(); handler.removeCallbacksAndMessages(null); feedback("Scan error: ${e.message}") }
 }
 override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
  super.onRequestPermissionsResult(requestCode, permissions, grantResults)
  if(isFinishing || isDestroyed)return
  if (requestCode == 101 && grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) scan()
  else if (requestCode == 102 && grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) connectScale()
  else feedback("Bluetooth permission needed to scan.")
 }
 override fun onDestroy() {
  // Invalidate queued callbacks before calling into the platform scanner.
  val wasScanning=scanLifetime.destroy()
  handler.removeCallbacksAndMessages(null)
  if (wasScanning) try {
   (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter?.bluetoothLeScanner?.stopScan(callback)
  } catch (_: Exception) {}
  gatt?.close()
  gatt = null
  super.onDestroy()
 }
}
