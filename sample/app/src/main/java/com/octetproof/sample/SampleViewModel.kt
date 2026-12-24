package com.octetproof.sample

import android.app.Application
import android.content.Context
import android.location.Geocoder
import android.os.BatteryManager
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.octetproof.sample.BuildConfig
import com.octetproof.sdk.api.AdvancedConfig
import com.octetproof.sdk.api.LicenseState
import com.octetproof.sdk.api.LocationProof
import com.octetproof.sdk.api.Octet
import com.octetproof.sdk.api.OctetConfig
import com.octetproof.sdk.api.OctetSdk
import com.octetproof.sdk.api.OctetVerdict
import com.octetproof.sdk.api.ProofLevel
import com.octetproof.sdk.api.ProofRegion
import com.octetproof.sdk.api.ProofVerification
import com.octetproof.sdk.api.VerifyOptions
import com.octetproof.sdk.logging.LogLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.Locale
import java.util.UUID

// Pipeline model (mirrors iOS PipelineStep / StepState).
enum class StepState { PENDING, ACTIVE, DONE }

data class PipelineStep(
    val id: String,
    val label: String,
    val state: StepState = StepState.PENDING,
    val seconds: Double? = null,
    val activeAtMs: Long? = null,
) {
    val kind: StatusKind
        get() = when (state) {
            StepState.PENDING -> StatusKind.PENDING
            StepState.ACTIVE -> StatusKind.ACTIVE
            StepState.DONE -> StatusKind.OK
        }
}

/** One line of the curated, sanitized debug feed — public verdict fields + the
 *  sample's own timings only; never a coordinate/key/token/id. */
data class DebugLine(val id: Long, val timeMs: Long, val text: String)

/** The Generate result-card payload (the predicate answer, not a verification). */
data class GenerateResult(
    val result: OctetVerdict.Result,
    val regionLabel: String,
    val score: Double?,              // null when the licence hides the score
    val fresh: Boolean,
    val stored: StoredProof?,
    val battery: BatteryCost? = null,
    /** Why the answer is INDETERMINATE, in plain words; null otherwise. */
    val reasonText: String? = null,
    /** The raw `OctetVerdict.reason` code, shown by the internal flavor only. */
    val reasonCode: String? = null,
) {
    val bucket: ConfidenceBucket? get() = ConfidenceBucket.of(score)
}

/** Battery consumed across one proof run, measured from the hardware charge
 *  counter. `mAh`/`avgMa` are null when the device was charging or the run was
 *  shorter than the counter's update resolution (a common, honest outcome). */
data class BatteryCost(
    val mAh: Double?,
    val pct: Int?,
    val avgMa: Int?,
    val durationSec: Double,
    val charging: Boolean,
)

sealed interface SdkState {
    val label: String
    data object Idle : SdkState { override val label = "Waiting for permission…" }
    data object Starting : SdkState { override val label = "SDK initializing…" }
    data object Ready : SdkState { override val label = "SDK ready" }
    data class Failed(val message: String) : SdkState { override val label = "SDK failed: $message" }
}

/**
 * The Android sample's app model — SDK lifecycle, generate pipeline, verify, the
 * curated debug feed, region selection, and live location for the map. Mirrors
 * the iOS AppModel. Compose-observable via mutableState.
 */
class SampleViewModel(app: Application) : AndroidViewModel(app) {

    val settings = AppSettings(app)
    val store = ProofStore(app)

    var sdkState by mutableStateOf<SdkState>(SdkState.Idle)
        private set
    var licenseLine by mutableStateOf("")
        private set
    var licenseNotice by mutableStateOf<String?>(null)
        private set
    /** The region Generate proves: type + parameters, kept across restarts. */
    var region by mutableStateOf(settings.loadRegion())
        private set
    val selectedCountry: Country
        get() = region.effectiveCountryISO.let { iso ->
            demoCountries.firstOrNull { it.iso == iso } ?: Country(iso, countryName(iso))
        }
    val steps = mutableStateListOf<PipelineStep>().apply { addAll(baseSteps()) }
    var isGenerating by mutableStateOf(false)
        private set
    var lastResult by mutableStateOf<GenerateResult?>(null)
        private set
    /** When on, Generate bypasses the freshness cache and mints a brand-new proof
     *  (SDK `isWithin(forceFresh = true)`) instead of possibly reusing a still-valid
     *  cached fix — handy to prove a *fresh* run really happened. Set by the UI toggle. */
    var forceFresh by mutableStateOf(false)
    val debug = mutableStateListOf<DebugLine>()

    /** Live device location for the map (lat, lon); null until the first fix. */
    var userLocation by mutableStateOf<Pair<Double, Double>?>(null)
        private set
    /** A `.octetproof` awaiting the import-preview dialog. */
    var pendingImport by mutableStateOf<ProofEnvelope?>(null)

    var sdk: OctetSdk? = null
        private set
    private var started = false
    private var didAutoSelectCountry = false
    // A country choice is kept across restarts in region.countryISO.
    private val userOverrodeCountry: Boolean get() = region.countryISO != null
    private var logSeq = 0L

    val isReady: Boolean get() = sdkState is SdkState.Ready

    // MARK: - lifecycle

    /** Set when the user granted approximate location only. */
    var locationNotice by mutableStateOf<String?>(null)
        private set

    /** Called by the Activity once location is granted, precise or approximate only. */
    fun onPermissionGranted(precise: Boolean = true) {
        locationNotice = if (precise) null else
            "Approximate location only: country proofs work, city or finer proofs may be unavailable. " +
                "Allow precise location for those."
        if (started) return
        started = true
        startSdk()
    }

    /** "Answer area questions at PLAUSIBLE": persist it and restart the SDK with it. */
    fun setAnswerAreaAtPlausible(on: Boolean) {
        if (on == settings.answerAreaAtPlausible) return
        settings.answerAreaAtPlausible = on
        // Before location is granted the SDK isn't running; the first start reads the setting.
        if (!started || isGenerating) return
        sdk?.close()
        sdk = null
        lastResult = null
        log("sdk restart: plausible area answers ${if (on) "on" else "off"}")
        startSdk()
    }

    private fun startSdk() {
        sdkState = SdkState.Starting
        markActive("init")
        log("sdk.start requested")
        viewModelScope.launch {
            val t0 = System.currentTimeMillis()
            try {
                val config = OctetConfig(
                    proofUploadUrl = if (settings.uploadsEnabled) BuildConfig.OCTET_ACTIVATION_SERVER_URL else null,
                    creditServiceUrl = channelCreditServiceUrl(BuildConfig.OCTET_ACTIVATION_SERVER_URL),
                    advanced = AdvancedConfig(
                        activationServerUrl = BuildConfig.OCTET_ACTIVATION_SERVER_URL,
                        logLevel = channelLogLevel(getApplication()),
                        playIntegrityCloudProjectNumber =
                            BuildConfig.OCTET_PI_CLOUD_PROJECT.takeIf { it != 0L },
                        acceptPlausibleContainment = settings.answerAreaAtPlausible),
                )
                val s = Octet.start(getApplication(), config)
                sdk = s
                complete("init", sinceMs = t0)
                sdkState = SdkState.Ready
                log("sdk.start ok")
                log("activation ✓")
                s.licenseStatus?.let { st ->
                    licenseLine = "license ${st.state}"
                    if (st.state == LicenseState.RENEWAL_RECOMMENDED && st.daysUntilHardStop != null) {
                        val d = st.daysUntilHardStop
                        licenseNotice = "The Octet license ends in $d day${if (d == 1) "" else "s"}. Licenses renew automatically. If it has not renewed, contact Octet."
                    }
                }
            } catch (e: Exception) {
                sdkState = SdkState.Failed(e.toString())
                markFailed("init")
                log("sdk.start failed")
            }
        }
    }

    /** Feed the map + (once) default the region picker to the GPS country. */
    fun onLocation(lat: Double, lon: Double) {
        val first = userLocation == null
        userLocation = lat to lon
        if (first) {
            autoSelectCountry(lat, lon)
            // Circle / ellipse / box default to where the device is.
            updateRegion { it.withLocationIfEmpty(lat, lon) }
        }
    }

    // MARK: - region selection

    /** Change the region choice; persists it (minus coordinates) when it changed. */
    fun updateRegion(change: (RegionChoice) -> RegionChoice) {
        val next = change(region)
        if (next != region) {
            region = next
            settings.saveRegion(next)
        }
    }

    fun userSelectedCountry(c: Country) = updateRegion { it.copy(countryISO = c.iso) }

    /** "Use my location": centre (and box) from the latest fix. */
    fun useCurrentLocation() {
        val (lat, lon) = userLocation ?: return
        updateRegion { it.withLocation(lat, lon) }
    }

    private fun autoSelectCountry(lat: Double, lon: Double) {
        if (didAutoSelectCountry || userOverrodeCountry) return
        didAutoSelectCountry = true
        viewModelScope.launch {
            val iso = withContext(Dispatchers.IO) {
                runCatching {
                    @Suppress("DEPRECATION")
                    Geocoder(getApplication(), Locale.getDefault())
                        .getFromLocation(lat, lon, 1)?.firstOrNull()?.countryCode
                }.getOrNull()
            } ?: return@launch
            if (!userOverrodeCountry) {
                demoCountries.firstOrNull { it.iso == iso }?.let { c -> updateRegion { it.copy(gpsCountryISO = c.iso) } }
            }
        }
    }

    // MARK: - generate

    fun generate() {
        val activeSdk = sdk ?: return
        if (isGenerating) return
        // Snapshot the choice: the proof is stored under what was asked, even if
        // the fields are edited while it runs.
        val choice = region
        val query = choice.makeRegion() ?: return
        isGenerating = true
        lastResult = null
        resetForGenerate()
        log(if (forceFresh) "generate: region ${choice.logTag} (force-fresh)" else "generate: region ${choice.logTag}")
        viewModelScope.launch {
            val battStart = readBattery()
            val t0 = System.currentTimeMillis()
            val animator = launch { animateSteps() }
            val verdict = activeSdk.loc.isWithin(query, Instant.now(), forceFresh = forceFresh)
            // Let the pipeline animation finish its minimum run so a fast (cached)
            // proof is still a visibly NEW run, not a silent flash of the old marks.
            animator.join()
            finishSteps()
            val battery = computeBatteryCost(battStart, t0)

            // forceFresh always mints a new proof, so a produced proof is fresh;
            // otherwise trust the SDK's honest "freshly generated" message.
            val fresh = forceFresh || verdict.message.contains("fresh", ignoreCase = true)
            val score = reportedScore(verdict)
            ConfidenceBucket.of(score)?.let { log("fix quality: ${bucketLabel(it)}") }

            var stored: StoredProof? = null
            val proof = verdict.proof
            if (proof != null) {
                val sp = makeStoredProof(proof, choice, verdict.result, score)
                val isNew = store.add(sp)
                stored = sp
                log(if (isNew) "proof built (${proof.proofBytes.size} B) · stored" else "proof already stored")
                if (settings.uploadsEnabled) log("upload queued")
            } else {
                log("no proof produced (${verdict.reason})")
            }

            val indeterminate = verdict.result == OctetVerdict.Result.INDETERMINATE
            lastResult = GenerateResult(
                result = verdict.result,
                regionLabel = choice.label,
                score = score,
                fresh = fresh,
                stored = stored,
                battery = battery,
                reasonText = if (indeterminate) indeterminateText(verdict.reason, choice.kind) else null,
                reasonCode = if (indeterminate && channelShowsReasonCode) verdict.reason.name else null,
            )
            battery?.mAh?.let { log("battery: %.2f mAh this run".format(it)) }
            isGenerating = false
        }
    }

    /**
     * A licence that doesn't expose the score gets `overallScore = 0` (4.0 dropped the other
     * summary fields). That means "not reported", not "weak", so the sample
     * shows no score or bucket rather than a red LOW 0.00. Read from the summary, not
     * `LocationProof.spoofingVerdict`: the public flavour pins a published SDK that predates
     * that field. LOCKSTEP with iOS `reportedScore`.
     */
    private fun reportedScore(verdict: OctetVerdict): Double? {
        val c = verdict.confidence
        return if (c.overallScore == 0.0) null else c.overallScore
    }

    private fun makeStoredProof(
        proof: LocationProof,
        choice: RegionChoice,
        result: OctetVerdict.Result,
        score: Double?,
    ) = StoredProof(
        id = UUID.randomUUID().toString(),
        proofB64 = Base64.encodeToString(proof.proofBytes, Base64.NO_WRAP),
        regionISO = if (choice.kind == RegionKind.COUNTRY) choice.effectiveCountryISO else null,
        regionLabel = choice.label,
        level = levelLabel(proof.level),
        generatedAtMs = proof.timestampMs,
        createdAtMs = System.currentTimeMillis(),
        confidenceScore = score,
        predicateResult = resultLabel(result),
        imported = false,
        sizeBytes = proof.proofBytes.size,
        regionType = choice.kind.key,
        regionParams = choice.params,
    )

    // MARK: - verify

    /** Verify a stored proof. `expectedISO` (a country the user picks) drives the
     *  region-claim / region-type / region-contains checks — NOT the isWithin query. */
    fun verify(proof: StoredProof, expectedISO: String?): ProofVerification {
        val options = if (expectedISO != null && expectedISO.length == 2) {
            VerifyOptions(expectedRegion = ProofRegion.Country(expectedISO))
        } else {
            VerifyOptions()
        }
        return Octet.verify(proof.proofBytes, options)
    }

    // MARK: - import

    /** Verify+store an incoming `.octetproof` envelope. Returns (proof, isNew). */
    fun importEnvelope(env: ProofEnvelope): Pair<StoredProof, Boolean> {
        val bytes = runCatching { Base64.decode(env.proofB64, Base64.DEFAULT) }.getOrDefault(ByteArray(0))
        val label = if (env.region.length == 2) countryName(env.region) else env.region
        val sp = StoredProof(
            id = UUID.randomUUID().toString(),
            proofB64 = env.proofB64,
            regionISO = if (env.region.length == 2) env.region else null,
            regionLabel = label,
            level = "—",
            generatedAtMs = env.generatedAtMs,
            createdAtMs = System.currentTimeMillis(),
            confidenceScore = null,
            predicateResult = null,
            imported = true,
            sizeBytes = bytes.size,
        )
        return sp to store.add(sp)
    }

    // MARK: - battery cost (hardware charge counter; no permission needed)

    private data class BattReading(val chargeUah: Int, val levelPct: Int, val charging: Boolean)

    private val batteryManager by lazy {
        getApplication<Application>().getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
    }

    private fun readBattery(): BattReading? {
        val bm = batteryManager ?: return null
        return BattReading(
            chargeUah = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER),
            levelPct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
            charging = bm.isCharging,
        )
    }

    private fun computeBatteryCost(start: BattReading?, t0: Long): BatteryCost? {
        val end = readBattery() ?: return null
        val durationSec = (System.currentTimeMillis() - t0) / 1000.0
        val charging = start?.charging == true || end.charging
        if (start == null || start.chargeUah <= 0 || end.chargeUah <= 0) {
            return BatteryCost(null, null, null, durationSec, charging)
        }
        val deltaUah = start.chargeUah - end.chargeUah // positive = consumed
        val pct = (start.levelPct - end.levelPct).takeIf { it in 0..100 }
        if (charging || deltaUah <= 0) {
            return BatteryCost(null, pct, null, durationSec, charging)
        }
        val mAh = deltaUah / 1000.0
        val avgMa = if (durationSec > 0) (mAh / (durationSec / 3600.0)).toInt() else null
        return BatteryCost(mAh, pct, avgMa, durationSec, charging)
    }

    // MARK: - pipeline helpers

    private fun baseSteps() = listOf(
        PipelineStep("init", "SDK initialized"),
        PipelineStep("warmup", "Sensors warmed up"),
        PipelineStep("locate", "Location fixed"),
        PipelineStep("generate", "Proof generated"),
    )

    private fun resetForGenerate() {
        val init = steps.firstOrNull { it.id == "init" }?.copy()
            ?: PipelineStep("init", "SDK initialized", StepState.DONE)
        val fresh = mutableListOf(
            init.copy(state = StepState.DONE),
            PipelineStep("warmup", "Sensors warmed up"),
            PipelineStep("locate", "Location fixed"),
            PipelineStep("generate", "Proof generated"),
        )
        if (settings.uploadsEnabled) fresh.add(PipelineStep("upload", "Upload queued"))
        steps.clear(); steps.addAll(fresh)
    }

    private suspend fun animateSteps() {
        markActive("warmup")
        delay(500); if (!viewModelScope.isActive) return
        complete("warmup"); markActive("locate")
        delay(700); if (!viewModelScope.isActive) return
        complete("locate"); markActive("generate")
    }

    private fun finishSteps() {
        for (id in listOf("warmup", "locate", "generate", "upload")) {
            val i = steps.indexOfFirst { it.id == id }
            if (i >= 0 && steps[i].state != StepState.DONE) complete(id)
        }
    }

    private fun markActive(id: String) {
        val i = steps.indexOfFirst { it.id == id }
        if (i >= 0) steps[i] = steps[i].copy(state = StepState.ACTIVE, activeAtMs = System.currentTimeMillis())
    }

    private fun complete(id: String, sinceMs: Long? = null) {
        val i = steps.indexOfFirst { it.id == id }
        if (i < 0) return
        // Duration from when the step went active (or an explicit start, e.g. init).
        val from = sinceMs ?: steps[i].activeAtMs ?: System.currentTimeMillis()
        val secs = (System.currentTimeMillis() - from) / 1000.0
        steps[i] = steps[i].copy(state = StepState.DONE, seconds = secs)
    }

    private fun markFailed(id: String) {
        val i = steps.indexOfFirst { it.id == id }
        if (i >= 0) steps[i] = steps[i].copy(state = StepState.PENDING)
    }

    // MARK: - curated debug log (sanitized)

    fun log(text: String) {
        debug.add(DebugLine(logSeq++, System.currentTimeMillis(), text))
        if (debug.size > 200) debug.removeAt(0)
    }

    fun clearDebug() = debug.clear()

    // MARK: - labels (public, non-sensitive)

    fun bucketLabel(bucket: ConfidenceBucket) = when (bucket) {
        ConfidenceBucket.HIGH -> "strong"
        ConfidenceBucket.MEDIUM -> "ok"
        ConfidenceBucket.LOW -> "weak"
    }

    fun resultLabel(r: OctetVerdict.Result) = when (r) {
        OctetVerdict.Result.YES -> "inside"
        OctetVerdict.Result.NO -> "outside"
        OctetVerdict.Result.INDETERMINATE -> "indeterminate"
    }

    private fun levelLabel(l: ProofLevel) = l.name

    /** Why an answer is INDETERMINATE, plus the setting hint when it would help. LOCKSTEP
     *  with iOS `AppModel.indeterminateText`: same words on both platforms. */
    private fun indeterminateText(reason: OctetVerdict.ReasonCode, kind: RegionKind): String {
        val text = reasonText(reason)
        val hint = reason == OctetVerdict.ReasonCode.INSUFFICIENT_PRECISION &&
            kind.belowSubdivision && !settings.answerAreaAtPlausible
        return if (hint) "$text Turn on 'Answer area questions at PLAUSIBLE' to answer it." else text
    }

    private fun reasonText(reason: OctetVerdict.ReasonCode): String = when (reason) {
        OctetVerdict.ReasonCode.INSUFFICIENT_PRECISION -> "This location can't be proven this precisely now."
        OctetVerdict.ReasonCode.NO_PROOF_AT_RESOLUTION -> "No proof this precise is available yet."
        OctetVerdict.ReasonCode.NO_FIX -> "No location fix yet. Wait a moment and try again."
        OctetVerdict.ReasonCode.STALE_FIX -> "The last location fix is too old to answer this."
        OctetVerdict.ReasonCode.REGION_UNRESOLVED -> "The current region couldn't be worked out."
        OctetVerdict.ReasonCode.SPOOFING_DETECTED -> "The location looks faked, so there is no answer."
        OctetVerdict.ReasonCode.MOCK_LOCATION_DETECTED -> "A mock location is on, so there is no answer."
        OctetVerdict.ReasonCode.TAMPERING -> "This device looks modified, so there is no answer."
        OctetVerdict.ReasonCode.ATTESTATION_FAILED -> "The device check failed."
        OctetVerdict.ReasonCode.PERMISSION_REQUIRED -> "Location permission is needed."
        OctetVerdict.ReasonCode.LICENSE_INACTIVE -> "The license isn't active."
        OctetVerdict.ReasonCode.SDK_NOT_RUNNING -> "The SDK isn't running."
        OctetVerdict.ReasonCode.FUTURE_TIME -> "The question asks about a time in the future."
        OctetVerdict.ReasonCode.NOT_YET_RELEASED -> "This SDK can't answer this question yet."
        OctetVerdict.ReasonCode.CALLER_CONTENT_NOT_ENABLED -> "This request uses a feature the license doesn't include."
        OctetVerdict.ReasonCode.INVALID_SESSION_NONCE,
        OctetVerdict.ReasonCode.INVALID_DECISION_REF,
        OctetVerdict.ReasonCode.INVALID_DECISION_TIME,
        OctetVerdict.ReasonCode.INVALID_CALLER_CONTENT -> "The question wasn't valid."
        else -> "No answer this time."
    }
}
