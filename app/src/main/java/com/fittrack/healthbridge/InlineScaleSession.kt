package com.fittrack.healthbridge

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Existing HB-411 broadcast acceptance rule, isolated for repeatable tests.
 * Software-settled completion is not proof of the optional hardware stable bit.
 * Repeated completion advertisements without a fresh active phase, equivalent
 * load, and continuously consistent settled evidence cannot create a history row.
 */
internal class InlineScaleCompletionGate {
    enum class Decision { WAIT, FULL, WEIGHT_ONLY }
    private var candidate: Double? = null
    private var first = 0L
    private var last = -1L
    private var samples = 0
    private var sawActive = false
    private var activeWeight: Double? = null
    private var activeAt = -1L
    private var stableAt = -1L
    private var lastStatus = -1
    private var completionAdc = 0
    private var completionFirst = 0L
    private var completionSamples = 0
    private var completed = false
    var canDisplay = false
        private set
    val weightFallbackReady:Boolean get() = sawActive&&samples>=5&&last-first>=10000L
    // A shorter software-settled window is sufficient ONLY at a real load
    // boundary or after advertisements cease. A hardware stable flag still
    // needs multiple time-distinct, matching readings from this active load.
    private val hardwareSettled:Boolean get()=sawActive&&samples>=3&&last-first>=2000L&&stableAt>=first&&last-stableAt<=3000L
    private val softwareSettledAtBoundary:Boolean get()=sawActive&&samples>=5&&last-first>=5000L
    private val terminalSettled:Boolean get()=sawActive&&lastStatus==255&&samples>=3&&last-first>=2000L
    val canFinalizeAtBoundary:Boolean get()=!completed&&candidate!=null&&
        (hardwareSettled||softwareSettledAtBoundary||terminalSettled)
    private fun boundaryDecision():Decision=if(lastStatus==255&&completionAdc in 1..1000)Decision.FULL else Decision.WEIGHT_ONLY

    /** A verified unload terminates the current load, rather than discarding it.
     * Return only a recent, continuously consistent candidate. */
    fun finalizeUnloaded(now:Long):Decision =
        if(canFinalizeAtBoundary&&now-last in 1L..5500L)boundaryDecision() else Decision.WAIT

    /** A rapid weight drop can be the first visible step-off frame. Require
     * explicit hardware or completion evidence here; a software-only plateau
     * is not sufficient until an actual unload/silence boundary. */
    fun finalizeRelease(weight:Double,now:Long):Decision =
        if(canFinalizeAtBoundary&&(hardwareSettled||terminalSettled)&&
            now-last in 1L..3000L&&weight.isFinite()&&weight>=5.0&&
            candidate?.let{weight<it*0.5}==true)boundaryDecision() else Decision.WAIT

    /** Quiet power-off path: still requires this load's repeated, settled evidence. */
    fun finalizeSilent(now:Long):Decision =
        if(canFinalizeAtBoundary&&now-last in 3500L..5500L)boundaryDecision() else Decision.WAIT

    fun resetLoad() {
        candidate=null; samples=0; sawActive=false; stableAt=-1L; lastStatus=-1
        activeWeight=null;activeAt=-1L
        completionAdc=0; completionSamples=0; canDisplay=false
    }

    fun observe(weight:Double,status:Int,adc:Int,now:Long,hardwareStable:Boolean=false):Decision {
        canDisplay=false
        if(completed||now<0L||(last>=0L&&now<=last))return Decision.WAIT
        if(last>=0L&&now-last>3000L)resetLoad()
        last=now
        if(!weight.isFinite()||weight !in 5.0..250.0||status !in setOf(0,1,2,3,255)){
            resetLoad();return Decision.WAIT
        }
        if(candidate==null||abs(candidate!!-weight)>0.10+1e-8){
            // A scale may adjust the final reported weight slightly after its active
            // phase. Transfer only the directly related, recent active evidence,
            // not its old stability span, ADC repeats, or any hardware-stable flag.
            val relatedFinal=status==255&&sawActive&&activeAt>=0L&&now-activeAt<=3000L&&
                activeWeight?.let{abs(it-weight)<=0.50+1e-8}==true
            resetLoad()
            if(status==255&&!relatedFinal)return Decision.WAIT
            candidate=weight;first=now;sawActive=relatedFinal
        }
        if(status in 0..3){sawActive=true;activeWeight=weight;activeAt=now}
        if(!sawActive)return Decision.WAIT
        samples++;if(hardwareStable)stableAt=now;lastStatus=status;canDisplay=true
        val span=now-first
        if(status==255&&adc in 1..1000){
            if(adc!=completionAdc){completionAdc=adc;completionFirst=now;completionSamples=1}
            else completionSamples++
            // Full estimated composition needs actual completion+ADC, not an
            // arbitrary transient active value. Hardware stable is optional.
            if(samples>=3&&span>=2000L&&completionSamples>=2&&now-completionFirst>=500L)return Decision.FULL
        }else{completionAdc=0;completionSamples=0}
        // Independent settling path for scales that never send completion/ADC.
        // Grace gives barefoot impedance acquisition time before weight-only.
        if(weightFallbackReady)return Decision.WEIGHT_ONLY
        return Decision.WAIT
    }
    fun mayFinalizeSilent(now:Long):Boolean = finalizeSilent(now)!=Decision.WAIT
    fun markSaved(){completed=true;canDisplay=false}
}

/** Validate monotonic scan timestamps before a queued packet can reach the gate. */
internal fun isFreshInlineScalePacket(packetNanos:Long,scanStartedNanos:Long,lastDecodedNanos:Long,nowNanos:Long):Boolean =
    scanStartedNanos>0L&&packetNanos>=scanStartedNanos&&packetNanos>lastDecodedNanos&&
        packetNanos<=nowNanos&&nowNanos-packetNanos<=3_000_000_000L

/**
 * Single foreground Measure-page session. HB-411 emits encrypted BLE
 * advertisements; there is no claim of a successful GATT connection here.
 * Advanced scan/diagnostic/history Activity stays independent.
 */
internal class InlineScaleSession(
    private val activity: Activity,
    private val demo: Boolean,
    private val requestPermissions: (Array<String>) -> Unit,
    private val onChange: () -> Unit,
    private val onError: (String) -> Unit
) {
    private enum class Phase(val title: String) {
        IDLE(""), CONNECTING("Connecting"), MEASURING("Measuring"), MEASURED("Measured")
    }

    private val handler = Handler(Looper.getMainLooper())
    private var phase = Phase.IDLE
    val active: Boolean get() = phase != Phase.IDLE
    val label: String get() = if (demo && active) when (phase) { Phase.CONNECTING -> "Demo preview"; Phase.MEASURING -> "Simulating"; Phase.MEASURED -> "Simulated reading"; else -> "" } else phase.title
    var message: String = ""
        private set
    var entry: ScaleEntry? = null
        private set
    var awaitingPermission = false
        private set
    private var scanner: BluetoothLeScanner? = null
    private var callback: ScanCallback? = null
    private var scanStartedNanos = 0L
    private var lastDecodedNanos = 0L
    private var silenceFinalize: Runnable? = null
    private var gate = InlineScaleCompletionGate()
    private var lastEligibleReading: Hb411BroadcastDecoder.Reading? = null
    private var profile: Profile? = null
    private var compositionKey: Pair<Double, Int>? = null
    private var compositionValue: BodyComposition? = null
    private val timestampFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    private var lastRender = 0L
    private var lastRenderedMetrics: Map<String, Double>? = null
    private val targetAddress = "FF:FF:00:20:15:EC"
    private data class Profile(val age: Int, val heightCm: Int, val sex: Sex)
    private data class Observation(val entry: ScaleEntry, val line: String?)

    private fun permissions(): Array<String> = if (Build.VERSION.SDK_INT >= 31)
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun hasPermission(permission: String): Boolean =
        activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    fun start() {
        if (active || activity.isFinishing || activity.isDestroyed) return
        gate = InlineScaleCompletionGate()
        lastEligibleReading = null
        entry = null
        lastRender = 0L
        lastRenderedMetrics = null
        phase = Phase.CONNECTING
        message = if (demo) "Demo preview only · Bluetooth is off" else "Wake the scale and step on it"
        onChange()
        if (demo) {
            // Same illustrative demo value as the previous preview action. This
            // never touches either the isolated sample or real history store.
            handler.postDelayed({
                if (phase == Phase.CONNECTING) {
                    phase = Phase.MEASURING
                    entry = ScaleEntry(timestamp(), mapOf("Weight" to 90.0))
                    message = "Simulated value · no scale connected · not saved"
                    onChange()
                }
            }, 450L)
            handler.postDelayed({
                if (phase == Phase.MEASURING) {
                    phase = Phase.MEASURED
                    message = "Simulated value · no scale connected · not saved"
                    onChange()
                    handler.postDelayed({ cancel() }, 5000L)
                }
            }, 1100L)
            return
        }
        val missing = permissions().filterNot(::hasPermission)
        if (missing.isNotEmpty()) {
            awaitingPermission = true
            runCatching { requestPermissions(missing.toTypedArray()) }
                .onFailure { fail("Bluetooth permission needed to scan.") }
        } else beginScan()
    }

    fun permissionResult(granted: Boolean) {
        if (!awaitingPermission || phase != Phase.CONNECTING) return
        awaitingPermission = false
        if (!granted || permissions().any { !hasPermission(it) }) {
            fail("Bluetooth permission needed to scan.")
        } else beginScan()
    }

    @Suppress("MissingPermission")
    private fun beginScan() {
        if (demo || phase != Phase.CONNECTING || activity.isFinishing || activity.isDestroyed) {
            cancel()
            return
        }
        if (permissions().any { !hasPermission(it) }) {
            fail("Bluetooth permission needed to scan.")
            return
        }
        val savedProfile = activity.getSharedPreferences("hb411_profile", Context.MODE_PRIVATE)
        val age = savedProfile.getInt("age", 0)
        val height = savedProfile.getInt("height", 0)
        val sexCode = savedProfile.getInt("sex", -1)
        if (age !in 1..120 || height !in 80..250 || sexCode !in 0..1) {
            fail("Add age, height and sex in My profile first.")
            return
        }
        profile = Profile(age, height, if (sexCode == 0) Sex.Male else Sex.Female)
        try {
            val adapter = (activity.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            if (adapter == null || !adapter.isEnabled) { fail("Enable Bluetooth first."); return }
            val platformScanner = adapter.bluetoothLeScanner
            if (platformScanner == null) { fail("BLE scanner unavailable."); return }
            val freshCallback = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    val owner = this
                    // Keep session mutations and history writes serialized on the
                    // UI thread; stale callbacks cannot update a restarted session.
                    handler.post { consume(owner, result) }
                }

                override fun onScanFailed(errorCode: Int) {
                    val owner = this
                    handler.post {
                        if (owns(owner)) fail("Scan failed (code $errorCode). Try again.")
                    }
                }
            }
            scanner = platformScanner
            callback = freshCallback
            scanStartedNanos = SystemClock.elapsedRealtimeNanos()
            platformScanner.startScan(null, ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), freshCallback)
            handler.postDelayed({
                if (owns(freshCallback)) fail("No new stable reading. Wake the scale and try again.")
            }, 60000L)
        } catch (_: Exception) {
            fail("Bluetooth scan could not start. Check Bluetooth and retry.")
        }
    }

    private fun owns(owner: ScanCallback): Boolean =
        callback === owner && !demo && (phase == Phase.CONNECTING || phase == Phase.MEASURING) &&
            !activity.isFinishing && !activity.isDestroyed

    private fun cancelSilenceFinalize(){silenceFinalize?.let(handler::removeCallbacks);silenceFinalize=null}

    @Suppress("MissingPermission")
    private fun consume(owner:ScanCallback,result:ScanResult){
        if(!owns(owner))return
        val packetNanos=result.timestampNanos
        if(!isFreshInlineScalePacket(packetNanos,scanStartedNanos,lastDecodedNanos,SystemClock.elapsedRealtimeNanos()))return
        val decoded=try{
            if(!result.device.address.equals(targetAddress,ignoreCase=true))return
            Hb411BroadcastDecoder.decode(result.scanRecord)
        }catch(_:Exception){return}
        if(decoded.reading==null&&!decoded.unloaded)return
        if(!isFreshInlineScalePacket(packetNanos,scanStartedNanos,lastDecodedNanos,SystemClock.elapsedRealtimeNanos()))return
        lastDecodedNanos=packetNanos
        val now=packetNanos/1_000_000L
        if(decoded.unloaded){
            val end=gate.finalizeUnloaded(now)
            // A short final/weight-only load can end before the 10s ADC
            // grace period. Save this load before clearing its evidence.
            if(end!=InlineScaleCompletionGate.Decision.WAIT&&complete(owner,lastEligibleReading,end))return
            gate.resetLoad();cancelSilenceFinalize();lastEligibleReading=null
            entry=null;lastRenderedMetrics=null;lastRender=0L;phase=Phase.CONNECTING
            message="Step on the scale";onChange();return
        }
        val reading=decoded.reading?:return
        val release=gate.finalizeRelease(reading.weightKg,now)
        if(release!=InlineScaleCompletionGate.Decision.WAIT&&complete(owner,lastEligibleReading,release))return
        val decision=gate.observe(reading.weightKg,reading.status,reading.adc,now,reading.stable)
        // Invalidate a previously scheduled finalizer whenever this frame
        // invalidates its candidate, even if it cannot be displayed.
        cancelSilenceFinalize()
        if(!gate.canDisplay){lastEligibleReading=null;return}
        lastEligibleReading=reading
        if(decision!=InlineScaleCompletionGate.Decision.WAIT){
            complete(owner,reading,decision);return
        }
        // Show only weight while waiting: transient ADC is not yet a final
        // composition result. The same load is calculated once it is accepted.
        val observed=weightObservation(reading)
        if(gate.canFinalizeAtBoundary){
            val guarded=Runnable{
                if(owns(owner)&&lastDecodedNanos==packetNanos&&lastEligibleReading===reading){
                    val end=gate.finalizeSilent(SystemClock.elapsedRealtime())
                    if(end!=InlineScaleCompletionGate.Decision.WAIT)complete(owner,reading,end)
                }
            }
            silenceFinalize=guarded
            handler.postDelayed(guarded,4000L)
        }
        val wasConnecting=phase==Phase.CONNECTING
        val changed=lastRenderedMetrics!=observed.entry.metrics
        val oldMessage=message
        phase=Phase.MEASURING;entry=observed.entry
        message=if(gate.canFinalizeAtBoundary)"Weight settled · waiting for composition" else "Scale detected · stand still for composition"
        if(wasConnecting||message!=oldMessage||(changed&&now-lastRender>=200L)){
            lastRender=now;lastRenderedMetrics=observed.entry.metrics;onChange()
        }
    }
    /** Keep the accepted weight even when the current load has no usable
     * impedance. Never borrow an older load's composition or save twice. */
    private fun complete(owner:ScanCallback,reading:Hb411BroadcastDecoder.Reading?,decision:InlineScaleCompletionGate.Decision):Boolean{
        if(!owns(owner)||reading==null||decision==InlineScaleCompletionGate.Decision.WAIT)return false
        val observed=if(decision==InlineScaleCompletionGate.Decision.FULL)
            observation(reading,true).takeIf{it.line!=null}?:weightObservation(reading)
            else weightObservation(reading)
        persist(owner,observed)
        return true
    }

    private fun weightObservation(reading:Hb411BroadcastDecoder.Reading):Observation{
        val at=timestamp()
        return Observation(ScaleEntry(at,mapOf("Weight" to reading.weightKg)),"$at | %.2f kg".format(Locale.US,reading.weightKg))
    }
    private fun persist(owner:ScanCallback,observed:Observation){
        if(!owns(owner))return
        val line=observed.line?:return
        // If composition failed validation but weight is valid, do not lose the
        // reading. Persist exactly one weight-only row instead.
        val accepted=ScaleHistory.parse(line).singleOrNull()?.takeIf{it.metrics.keys==observed.entry.metrics.keys}
        val weight=observed.entry.metrics["Weight"]
        val effectiveLine=if(accepted!=null)line else if(weight!=null&&weight.isFinite()&&weight in 5.0..250.0)
            "${observed.entry.timestamp} | %.2f kg".format(Locale.US,weight) else {fail("Measurement could not be validated. Try again.");return}
        val parsed=accepted?:ScaleHistory.parse(effectiveLine).singleOrNull()?:run{fail("Measurement could not be validated. Try again.");return}
        val saved=runCatching{
            val prefs=activity.getSharedPreferences("hb411_history",Context.MODE_PRIVATE)
            val old=prefs.getString("records","").orEmpty()
            prefs.edit().putString("records",effectiveLine+"\n"+old).commit()
        }.getOrDefault(false)
        if(!saved){fail("Measurement could not be saved. Try again.");return}
        gate.markSaved();cancelSilenceFinalize();stopPlatformScan();handler.removeCallbacksAndMessages(null)
        phase=Phase.MEASURED;entry=parsed
        message=if(parsed.metrics.size==1)"Weight saved · body composition unavailable" else "Reading saved on this phone"
        onChange();handler.postDelayed({cancel()},2500L)
    }

    private fun observation(reading: Hb411BroadcastDecoder.Reading, prepareSave: Boolean): Observation {
        val at = timestamp()
        val weightOnly = Observation(ScaleEntry(at, mapOf("Weight" to reading.weightKg)), null)
        val p = profile ?: return weightOnly
        val key = reading.weightKg to reading.adc
        if (compositionKey != key) {
            compositionKey = key
            compositionValue = runCatching {
                JinghuaweiAlgorithm.calculate(reading.weightKg, reading.adc, p.sex, p.age, p.heightCm)
            }.getOrNull()
        }
        val value = compositionValue ?: return weightOnly
        val metrics = linkedMapOf(
            "Weight" to reading.weightKg,
            "BMI" to value.bmi,
            "Body fat" to value.bodyFatPercent,
            "Muscle" to value.musclePercent,
            "Body water" to value.waterPercent,
            "Protein" to value.proteinPercent,
            "Bone mass" to value.boneMassKg,
            "BMR" to value.bmrKcal.toDouble(),
            "Visceral fat index" to value.visceralFat.toDouble(),
            "Subcutaneous fat" to value.subcutaneousFatPercent,
            "Body age" to value.bodyAge.toDouble()
        )
        if (metrics.values.any { !it.isFinite() || it < 0.0 }) return weightOnly
        val current = ScaleEntry(at, metrics)
        if (!prepareSave) return Observation(current, null)
        val line = "$at | %.2f kg | BMI %.1f | Fat %.1f%% | Muscle %.1f%% | Water %.1f%% | Protein %.1f%% | Bone %.1f kg | BMR %d | Visceral %d | Subcutaneous %.1f%% | Body age %d".format(
            Locale.US, reading.weightKg, value.bmi, value.bodyFatPercent, value.musclePercent,
            value.waterPercent, value.proteinPercent, value.boneMassKg, value.bmrKcal,
            value.visceralFat, value.subcutaneousFatPercent, value.bodyAge
        )
        // Parse exactly what will be saved in consume(), only at the eligible
        // completion rather than on every identical advertising packet.
        return Observation(current, line)
    }

    private fun timestamp(): String = timestampFormat.format(Date())

    @Suppress("MissingPermission")
    private fun stopPlatformScan() {
        val oldScanner = scanner
        val oldCallback = callback
        // Invalidate before calling platform to guard queued scan callbacks.
        scanner = null
        callback = null
        scanStartedNanos = 0L
        lastDecodedNanos = 0L
        if (oldScanner != null && oldCallback != null) runCatching { oldScanner.stopScan(oldCallback) }
    }

    private fun fail(reason: String) {
        cancel()
        if (!activity.isFinishing && !activity.isDestroyed) onError(reason)
    }

    fun cancel(notify: Boolean = true) {
        val wasActive = active
        cancelSilenceFinalize()
        stopPlatformScan()
        handler.removeCallbacksAndMessages(null)
        phase = Phase.IDLE
        entry = null
        lastEligibleReading = null
        profile = null
        compositionKey = null
        compositionValue = null
        lastRenderedMetrics = null
        message = ""
        awaitingPermission = false
        if (wasActive && notify) onChange()
    }
}
