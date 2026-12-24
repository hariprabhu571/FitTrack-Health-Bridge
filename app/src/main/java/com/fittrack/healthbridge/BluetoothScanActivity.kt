package com.fittrack.healthbridge

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class BluetoothScanActivity : Activity() {
 private lateinit var status: TextView
 private var scanning = false
 private val handler = Handler(Looper.getMainLooper())
 private val found = linkedMapOf<String, String>()
 private val callback = object : ScanCallback() {
  override fun onScanResult(callbackType: Int, result: ScanResult) {
   val name = result.scanRecord?.deviceName ?: "Unnamed"
   val address = result.device.address
   val services = result.scanRecord?.serviceUuids?.joinToString { it.uuid.toString() } ?: "none advertised"
   found[address] = "$name | $address | RSSI ${result.rssi} dBm | Services: $services"
   status.text = "Devices found: ${found.size}\n\n" + found.values.joinToString("\n\n")
  }
  override fun onScanFailed(errorCode: Int) {
   scanning = false
   status.text = "Scan failed (code $errorCode)"
  }
 }
 override fun onCreate(savedInstanceState: Bundle?) {
  super.onCreate(savedInstanceState)
  val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24,32,24,24) }
  layout.addView(TextView(this).apply { text = "HB-411 Bluetooth discovery (local only)"; textSize = 21f })
  layout.addView(Button(this).apply { text = "Scan 12 seconds"; setOnClickListener { scan() } })
  status = TextView(this).apply { text = "Turn on Bluetooth and wake the scale before scanning."; textSize = 15f }
  layout.addView(status)
  setContentView(ScrollView(this).apply { addView(layout) })
 }
 private fun scan() {
  val permissions = if (Build.VERSION.SDK_INT >= 31)
   arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
   else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
  val missing = permissions.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
  if (missing.isNotEmpty()) {
   requestPermissions(missing.toTypedArray(), 101)
   return
  }
  val adapter = (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter
  if (adapter == null || !adapter.isEnabled) { status.text = "Enable Bluetooth first."; return }
  if (scanning) return
  val scanner = adapter.bluetoothLeScanner ?: run { status.text = "BLE scanner unavailable."; return }
  found.clear()
  status.text = "Scanning... step on scale to wake it."
  try {
   scanning = true
   scanner.startScan(callback)
   handler.postDelayed({
    if (scanning) {
     try { scanner.stopScan(callback) } catch (_: Exception) {}
     scanning = false
     if (found.isEmpty()) status.text = "No BLE devices found. Wake scale and retry."
     else status.append("\n\nScan complete.")
    }
   }, 12000)
  } catch (e: Exception) { scanning = false; status.text = "Scan error: ${e.message}" }
 }
 override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
  super.onRequestPermissionsResult(requestCode, permissions, grantResults)
  if (requestCode == 101 && grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) scan()
  else status.text = "Bluetooth permission needed to scan."
 }
 override fun onDestroy() {
  if (scanning) try {
   (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter?.bluetoothLeScanner?.stopScan(callback)
  } catch (_: Exception) {}
  super.onDestroy()
 }
}
