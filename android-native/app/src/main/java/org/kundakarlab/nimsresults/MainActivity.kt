package org.kundakarlab.nimsresults

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.common.InputImage
import androidx.core.content.FileProvider
import android.net.Uri
import java.io.File
import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import java.util.UUID
import java.time.LocalDate
import java.util.concurrent.Executors

private data class RecentEntry(
    val key: String,
    val title: String,
    val date: LocalDate,
    val dateLabel: String,
    val report: ReportRef? = null,
    val rows: List<LabResult> = emptyList()
)

class MainActivity : ComponentActivity(), NimsEngine.Listener {
    private lateinit var root: FrameLayout
    private lateinit var engine: NimsEngine
    private lateinit var vault: SessionVault
    private lateinit var patientShelf: PatientShelf
    private val snapshotCache by lazy { ClinicalSnapshotCache(this) }
    private var shelfEntries by mutableStateOf<List<PatientBookmark>>(emptyList())
    private var shelfOpen by mutableStateOf(false)
    private val reportRepository by lazy { ReportRepository() }
    private val worker = Executors.newSingleThreadExecutor()
    private val inventoryWorker = Executors.newSingleThreadExecutor()
    private val diagnosticsWorker = Executors.newSingleThreadExecutor()
    private val pdfEvidenceWorker = Executors.newSingleThreadExecutor()
     @Volatile private var pdfIndexSelection = ""
    private var pdfInspectedCount by mutableStateOf(0)
    private var pdfConfirmedCount by mutableStateOf(0)
    private var pdfTotalCount by mutableStateOf(0)
    private var pdfEvidenceTargets by mutableStateOf(0)
    private var sourceReconcileRunning by mutableStateOf(false)
    private var sourceReconcileDone by mutableStateOf(0)
    private var sourceReconcileTotal by mutableStateOf(0)
    private val autoPdfRequested=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val handler = Handler(Looper.getMainLooper())

    private var sessionState by mutableStateOf(SessionState.UNKNOWN)
    private var loadStage by mutableStateOf(LoadStage.IDLE)
    private var statusText by mutableStateOf("Checking saved NIMS session…")
    private var bundle by mutableStateOf<ClinicalBundle?>(null)
    private var selectedTab by mutableStateOf(ResultsTab.OVERVIEW)
    private var reportQueryPrefill by mutableStateOf("")
    private var allResultsSourceFilter by mutableStateOf("All")
    private var reportCategoryPrefill by mutableStateOf("All")
    private var reportTitleEpoch by mutableStateOf(0)
    private var microFilter by mutableStateOf("All")
    private var crInput by mutableStateOf("")
    private var appLockEnabled by mutableStateOf(false)
    private var appUnlocked by mutableStateOf(true)
    private var leftAt = 0L
    private var unlockPromptActive = false
    @Volatile private var activeRequestId = ""
    private val catalogueWorker = Executors.newSingleThreadExecutor()
    private val catalogueCall = java.util.concurrent.atomic.AtomicReference<okhttp3.Call?>()
    private var catalogueTask: java.util.concurrent.Future<*>? = null
    private var catalogue by mutableStateOf<SelectedRestPdf.Catalogue?>(null)
    private var catalogueState by mutableStateOf("idle")
    private var acceptedBulkRequest = ""
    private var pdfOnlyOpen by mutableStateOf(false)
    private var compactChanges by mutableStateOf("")
    @Volatile private var activeCr = ""
    @Volatile private var pendingPatient = PatientInfo()
    @Volatile private var patientHeaderRequestId = ""
    @Volatile private var selectedBulkCounts: List<Int>? = null
    private var pendingCrAfterLogin = ""
    private var verifiedRestReports: List<ReportRef> = emptyList()
    @Volatile private var accumulatedBulk: ClinicalBundle? = null
    @Volatile private var bulkBatchCount = 0
    private var indexRequested = false
    private var historyStatus by mutableStateOf("")
    private var historyMode by mutableStateOf("unknown")
    private var apiStage by mutableStateOf("not_checked")
    private var lastStructuredStep by mutableStateOf("not_started")
    private var lastStructuredFailure by mutableStateOf("none")
    private var apiReportCount by mutableStateOf(0)
    private var apiAttemptMs by mutableStateOf(0L)
    private var currentTimeout: Runnable? = null

    private data class LabExport(
        val patient: PatientInfo, val retrievedAt: Long,
        val tables: List<LabPanelMatrix.Table>
    )
    private var pendingLabExport: LabExport? = null
    private var pendingClinicalCsv: String? = null
    private var pendingScanUri: Uri? = null

    private val crCameraCapture=registerForActivityResult(
        ActivityResultContracts.TakePicture()) { captured ->
        val uri=pendingScanUri
        pendingScanUri=null
        if(captured && uri!=null)decodeCrImage(uri)
        else DiagnosticEvents.record("CR_CAMERA_CAPTURE_CANCELLED")
    }
    private val crImagePicker=registerForActivityResult(
        ActivityResultContracts.GetContent()) { uri ->
        if(uri!=null)decodeCrImage(uri)
    }

    private val clinicalCsvLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        val content=pendingClinicalCsv
        pendingClinicalCsv=null
        if(uri!=null && content!=null) {
            worker.execute {
                val saved=runCatching {
                    contentResolver.openOutputStream(uri)?.use { output ->
                        output.write("\uFEFF".toByteArray(Charsets.UTF_8))
                        output.write(content.toByteArray(Charsets.UTF_8))
                    } ?: error("Destination is not writable")
                }.isSuccess
                runOnUiThread {
                    Toast.makeText(this,
                        if(saved) "Selected results CSV saved" else "Could not save results CSV",
                        Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    private val labPdfLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        val request=pendingLabExport
        pendingLabExport=null
        if (uri != null && request != null) {
            worker.execute {
                val success=runCatching {
                    contentResolver.openOutputStream(uri)?.use { target ->
                        ClinicalLabPdfExport.write(target, request.patient,
                            request.retrievedAt, request.tables)
                    } ?: error("Selected destination is not writable")
                }.isSuccess
                runOnUiThread {
                    Toast.makeText(this,
                        if (success) "Laboratory summary PDF saved"
                        else "Could not save laboratory summary PDF",
                        Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun canShareLabResults(current: ClinicalBundle, request: String): Boolean =
        request.isNotBlank() && request == activeRequestId &&
            loadStage == LoadStage.READY && sessionState == SessionState.CONNECTED &&
            request == patientHeaderRequestId && bundle === current &&
            apiStage != "encrypted_cache_not_live_verified" &&
            apiStage != "cached_after_live_failure" &&
            current.patient.crNo == activeCr && crInput.trim() == activeCr

    private fun exportClinicalLabs(current: ClinicalBundle) {
        val source=current.results.filterNot { isMicro(it) }
        val tables=LabPanelMatrix.build(source, clinical=true)
        if (tables.isEmpty()) {
            Toast.makeText(this,"No dated clinical results to export",
                Toast.LENGTH_SHORT).show()
            return
        }
        pendingLabExport=LabExport(current.patient,current.retrievedAt,tables)
        labPdfLauncher.launch("NIMS-Labs-" + current.patient.crNo + ".pdf")
    }

    /** Build a complete review PDF from the captured patient bundle, without
     * downloading all original PDFs or filling unknown report identifiers. */
    private fun previewCompleteResultsPdf(current: ClinicalBundle) {
        if(current.results.isEmpty()) return
        val cr=current.patient.crNo
        statusText="Preparing full clinical PDF for review…"
        diagnosticsWorker.execute {
            val success=runCatching {
                val studies=FullClinicalResultsDocument.build(current)
                val file=java.io.File(cacheDir,FullClinicalPdfActivity.PDF_FILE)
                val temporary=java.io.File(cacheDir,FullClinicalPdfActivity.PDF_FILE+".tmp")
                try {
                    temporary.outputStream().buffered().use { output ->
                        FullClinicalResultsPdf.write(output,current.patient,
                            current.retrievedAt,studies)
                    }
                    if(!temporary.renameTo(file)) {
                        temporary.copyTo(file,overwrite=true)
                        temporary.delete()
                    }
                } finally { if(temporary.isFile)temporary.delete() }
                file.isFile && file.length()>100L
            }.getOrDefault(false)
            runOnUiThread {
                if(isDestroyed || isFinishing || bundle?.patient?.crNo!=cr)return@runOnUiThread
                if(success) {
                    statusText="Full clinical PDF ready for review."
                    startActivity(Intent(this,FullClinicalPdfActivity::class.java))
                } else {
                    statusText="Unable to prepare the clinical PDF."
                    Toast.makeText(this,"Clinical PDF export failed",
                        Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun exportCompleteResultsCsv(current: ClinicalBundle,
        selected:Set<String>?=null) {
        if(current.results.isEmpty())return
        // A full CSV and the selected-field CSV both use identical
        // source-aware records. REST catalogue entries are not extra values.
        pendingClinicalCsv=FullClinicalResultsDocument.csv(
            FullClinicalResultsDocument.build(current),selected)
        clinicalCsvLauncher.launch(
            if(selected==null)"NIMS-Results-Complete.csv"
            else "NIMS-Results-Selected.csv")
    }

    private val deviceUnlockLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            unlockPromptActive = false
            if (result.resultCode == RESULT_OK) {
                appUnlocked = true
                leftAt = 0L
            } else {
                finish()
            }
        }

    private val enquiryLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != RESULT_OK) return@registerForActivityResult
            val current = bundle ?: return@registerForActivityResult
            val capturedCr = result.data?.getStringExtra(EnquiryReviewActivity.EXTRA_CAPTURE_CR)
            if (capturedCr != current.patient.crNo) return@registerForActivityResult
            val payload = result.data?.getStringExtra(EnquiryReviewActivity.EXTRA_CAPTURE_JSON)
                ?: return@registerForActivityResult
            val capture = runCatching {
                InvestigationEnquiryParser.fromJson(payload)
            }.getOrNull() ?: return@registerForActivityResult
            val updated = current.copy(
                enquiryOrders = capture.rows,
                enquiryCapturedAt = capture.capturedAt
            )
            bundle = updated
            worker.execute {
                if (bundle?.patient?.crNo == updated.patient.crNo)
                    snapshotCache.save(updated)
            }
            statusText = "Imported " + capture.rows.size +
                " verified Enquiry order/status rows; no result identity inferred."
        }

    private val loginLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_FIRST_USER) {
            logout()
            statusText = "NIMS sign-out confirmed. The hospital server may still limit concurrent sessions."
            return@registerForActivityResult
        }
        if (result.resultCode != RESULT_OK) {
            if (loadStage == LoadStage.CHECKING_SESSION) loadStage = LoadStage.IDLE
            statusText = "Login was not completed."
            return@registerForActivityResult
        }
        sessionState = SessionState.CHECKING
        loadStage = LoadStage.CHECKING_SESSION
        statusText = "Verifying the saved NIMS session…"
        engine.reloadSession()
        engine.checkSession { state ->
            runOnUiThread {
                if (state == SessionState.CONNECTED) {
                    val cr = pendingCrAfterLogin
                    pendingCrAfterLogin = ""
                    if (cr.matches(Regex("""\d{15}"""))) {
                        crInput = cr
                        requestFetch()
                    }
                    else {
                        loadStage = LoadStage.IDLE
                        statusText = "NIMS connected."
                    }
                } else {
                    loadStage = LoadStage.IDLE
                    statusText = "NIMS login could not be verified."
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashTrace.install(this)
        ProcessHealth.onLaunch(this)
        vault = SessionVault(this)
        patientShelf = PatientShelf(this)
        shelfEntries = patientShelf.read()
        appLockEnabled = getSharedPreferences("nims_app_settings", Context.MODE_PRIVATE)
            .getBoolean("device_lock_enabled", false)
        appUnlocked = !appLockEnabled

        root = FrameLayout(this)
        setContentView(root)

        engine = NimsEngine(this, root, vault, this)

        val composeHost = androidx.compose.ui.platform.ComposeView(this).apply {
            setContent { if (appUnlocked) NimsApp() else LockedScreen() }
        }
        root.addView(
            composeHost,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        // Restore encrypted results without network access; visibly mark as cached.
        worker.execute {
            val previous = snapshotCache.load()
            if (previous != null) runOnUiThread {
                if (bundle == null && activeRequestId.isBlank()) {
                    bundle = previous
                    crInput = previous.patient.crNo
                    apiStage = "encrypted_cache_not_live_verified"
                    // Keep authenticated source-index rows separate from
                    //  test/date-only REST metadata in restored snapshots.
                    apiReportCount = previous.reports.count {
                        !it.sourceTag.startsWith("nims_rest_reportList")
                    }
                    pdfTotalCount = previous.reports.map { it.url }
                        .filter(String::isNotBlank).distinct().size
                    val restMetadataCount = previous.reports.size - apiReportCount
                    historyStatus = "Cached " + previous.results.size + " result fields · " +
                        apiReportCount + " source-index rows · " + restMetadataCount +
                        " REST metadata rows · refresh for live data"
                    selectedTab = ResultsTab.OVERVIEW
                    loadStage = LoadStage.READY
                    statusText = "Encrypted local snapshot · refresh before clinical use."
                }
            }
        }
        if (appLockEnabled) handler.post { requestDeviceUnlock() }
    }

    private fun toggleAppLock() {
        if (appLockEnabled && shelfEntries.isNotEmpty()) {
            Toast.makeText(this,
                "Saved patient CRs require device lock. Remove saved patients first.",
                Toast.LENGTH_LONG).show()
            return
        }
        val keyguard = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (!appLockEnabled && !keyguard.isDeviceSecure) {
            Toast.makeText(this, "Set a device PIN or password before enabling app lock.", Toast.LENGTH_LONG).show()
            return
        }
        appLockEnabled = !appLockEnabled
        getSharedPreferences("nims_app_settings", Context.MODE_PRIVATE)
            .edit().putBoolean("device_lock_enabled", appLockEnabled).apply()
    }

    private fun requestDeviceUnlock() {
        if (!appLockEnabled || unlockPromptActive) return
        val keyguard = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val intent = keyguard.createConfirmDeviceCredentialIntent(
            "Unlock NIMS Results", "Confirm your phone's PIN, pattern or password."
        )
        if (intent == null) {
            Toast.makeText(this, "Device credential unavailable.", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        unlockPromptActive = true
        deviceUnlockLauncher.launch(intent)
    }

    override fun onResume() {
        super.onResume()
        // Refresh source-confirmed titles after a PDF is read locally.
        reportTitleEpoch++
    }

    override fun onStop() {
        ProcessHealth.checkpoint(this, loadStage.name, selectedTab.name,
            bundle?.results?.size ?: 0, bundle?.reports?.size ?: 0)
        if (appLockEnabled && appUnlocked && !unlockPromptActive) {
            leftAt = SystemClock.elapsedRealtime()
        }
        super.onStop()
    }

    override fun onStart() {
        super.onStart()
        if (appLockEnabled && appUnlocked && leftAt > 0 &&
            SystemClock.elapsedRealtime() - leftAt >= 120_000) {
            appUnlocked = false
            leftAt = 0L
            handler.post { requestDeviceUnlock() }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        ProcessHealth.onTrim(this, level)
        // Release optional parsed PDF text when Android reports pressure.
        // The signed originals remain accessible via the source inventory.
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW &&
            level != android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            ReportTitleCache.trimHeavy()
            ReportLinkResolver.clear()
            reportTitleEpoch++
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        ProcessHealth.onTrim(this, 100)
        ReportTitleCache.trimHeavy()
        ReportLinkResolver.clear()
        reportTitleEpoch++
    }

    private fun updateShelf(operation: () -> List<PatientBookmark>) {
        runCatching { operation() }.onSuccess { shelfEntries = it }
            .onFailure {
                Toast.makeText(this, "Could not save patient shortcut securely.",
                    Toast.LENGTH_LONG).show()
            }
    }

    private fun rememberCrLocally(cr: String) {
        if (!PatientShelfRules.validCr(cr)) return
        val guard = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (!guard.isDeviceSecure) return  // no PHI history on an unlocked phone
        if (!appLockEnabled) {
            appLockEnabled = true
            getSharedPreferences("nims_app_settings", Context.MODE_PRIVATE)
                .edit().putBoolean("device_lock_enabled", true).apply()
            Toast.makeText(this, "Device PIN protection enabled for saved patient history.",
                Toast.LENGTH_LONG).show()
        }
        updateShelf { patientShelf.rememberCr(cr) }
    }

    private fun togglePatientList(cr: String, list: String) {
        val guard = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (!guard.isDeviceSecure) {
            Toast.makeText(this, "Set a device PIN before saving patient identifiers.",
                Toast.LENGTH_LONG).show()
            return
        }
        if (!appLockEnabled) {
            appLockEnabled = true
            getSharedPreferences("nims_app_settings", Context.MODE_PRIVATE)
                .edit().putBoolean("device_lock_enabled", true).apply()
        }
        val enabled = shelfEntries.firstOrNull { it.cr == cr }?.lists?.contains(list) != true
        updateShelf { patientShelf.setList(cr, list, enabled) }
    }

    private fun openSavedCr(cr: String) {
        if (!PatientShelfRules.validCr(cr)) return
        crInput = cr
        shelfOpen = false
        requestFetch()
    }

    private fun openEnquiryReview() {
        val cr = bundle?.patient?.crNo.orEmpty().ifBlank { crInput.filter(Char::isDigit) }
        if (!cr.matches(Regex("""\d{15}"""))) {
            statusText = "Enter and load a valid patient CR before Enquiry review."
            return
        }
        enquiryLauncher.launch(Intent(this, EnquiryReviewActivity::class.java)
            .putExtra(EnquiryReviewActivity.EXTRA_EXPECTED_CR, cr))
    }

    private fun requestFetch() {
        val cr = crInput.filter(Char::isDigit)
        if (!cr.matches(Regex("""\d{15}"""))) {
            statusText = "Enter the 15-digit NIMS CR number."
            return
        }
        cancelTimeout()
        activeCr = cr
        rememberCrLocally(cr)
        shelfOpen = false
        activeRequestId = "native-" + UUID.randomUUID()
        cancelCatalogue()
        catalogue = null
        acceptedBulkRequest = ""
        pdfOnlyOpen = false
        val requestId = activeRequestId
        if (bundle?.patient?.crNo != cr) {
            ReportTitleCache.clear()
            ReportLinkResolver.clear()
            bundle = null
            selectedTab = ResultsTab.OVERVIEW
        }
        pendingPatient = PatientInfo(crNo = cr)
        patientHeaderRequestId = ""
        selectedBulkCounts = null
        verifiedRestReports = emptyList()
        accumulatedBulk = null
        bulkBatchCount = 0
        indexRequested = false
        historyStatus = ""
        historyMode = "single_bulk"
        pdfIndexSelection = ""
        pdfInspectedCount = 0
        pdfConfirmedCount = 0
        pdfTotalCount = 0
        pdfEvidenceTargets = 0
        apiStage = "structured_checking"
        lastStructuredStep = "session_check"
        lastStructuredFailure = "none"
        loadStage = LoadStage.CHECKING_SESSION
        statusText = "Loading labs and report catalogue…"
        startCatalogue(cr, requestId)
        if (sessionState == SessionState.CONNECTED) startStructuredFetch(cr, requestId)
        else engine.checkSession { state ->
            runOnUiThread {
                if (requestId != activeRequestId) return@runOnUiThread
                if (state == SessionState.CONNECTED) startStructuredFetch(cr, requestId)
                else if (state == SessionState.ERROR) {
                    lastStructuredFailure = "session_unavailable"
                    loadStage = if (bundle?.results?.isNotEmpty() == true)
                        LoadStage.READY else LoadStage.ERROR
                    statusText = "Cannot contact the NIMS hospital website. " +
                        "Check Wi-Fi/mobile data or NIMS server DNS. Saved results stay available."
                } else {
                    loadStage = LoadStage.IDLE
                    pendingCrAfterLogin = cr
                    statusText = "NIMS login required for structured results."
                    openLogin()
                }
            }
        }
    }

    /** Restore ONLY a matching encrypted patient snapshot after live HIS
     * retrieval has failed. Never call it a live result or reuse another CR.
     * A startup refresh may race the asynchronous initial cache load.
     */
    private fun restoreMatchingSnapshot(requestId: String) {
        val cr=activeCr
        if(!cr.matches(Regex("""\d{15}""")))return
        worker.execute {
            val saved=snapshotCache.load()?.takeIf {
                it.patient.crNo==cr && it.results.isNotEmpty()
            } ?:return@execute
            runOnUiThread {
                if(requestId!=activeRequestId || activeCr!=cr ||
                    bundle?.results?.isNotEmpty()==true ||
                    loadStage!=LoadStage.ERROR)return@runOnUiThread
                bundle=saved
                crInput=cr
                loadStage=LoadStage.READY
                selectedTab=ResultsTab.ALL
                apiStage="cached_after_live_failure"
                apiReportCount=saved.reports.count {
                    !it.sourceTag.startsWith("nims_rest_reportList")
                }
                statusText="NIMS live retrieval failed. Showing an older, encrypted local snapshot — refresh before clinical decisions."
                historyStatus="Cached "+saved.results.size+
                    " result fields; NOT verified as current"
                DiagnosticEvents.record("MATCHING_CACHE_RESTORED_AFTER_FETCH_ERROR")
            }
        }
    }

    private fun startStructuredFetch(cr: String, requestId: String) {
        if (requestId != activeRequestId) return
        loadStage = LoadStage.OPENING_TRENDS
        statusText = "Structured API · capturing GETMETABOLICDATA…"
        engine.run(cr, requestId)
        val timeout = Runnable {
            if (requestId != activeRequestId ||
                loadStage in setOf(LoadStage.READY, LoadStage.ERROR, LoadStage.IDLE)) return@Runnable
            loadStage = if (verifiedRestReports.isNotEmpty()) LoadStage.READY else LoadStage.ERROR
            lastStructuredFailure="structured_timeout"
            apiStage="structured_timeout"
            if(loadStage==LoadStage.ERROR) restoreMatchingSnapshot(requestId)
            statusText = if (verifiedRestReports.isNotEmpty()) {
                "Structured API timed out. Verified REST reports remain available."
            } else {
                "NIMS structured API timed out. Retry when the HIS session is responsive."
            }
        }
        currentTimeout = timeout
        handler.postDelayed(timeout, 120_000L)
    }

    private fun cancelCatalogue() {
        catalogueTask?.cancel(true)
        catalogueTask = null
        catalogueCall.getAndSet(null)?.cancel()
    }

    private fun startCatalogue(cr: String, requestId: String) {
        cancelCatalogue()
        catalogueState = "loading"
        catalogueTask = catalogueWorker.submit {
            val result = runCatching {
                SelectedRestPdf.catalogue(cr) { call ->
                    catalogueCall.set(call)
                    if (requestId != activeRequestId || Thread.currentThread().isInterrupted) {
                        call.cancel()
                    }
                }
            }
            runOnUiThread {
                if (isDestroyed || requestId != activeRequestId || cr != activeCr) return@runOnUiThread
                catalogue = result.getOrNull()
                catalogueState = when (result.exceptionOrNull()) {
                    null -> "ready"
                    is IdentityMismatchException -> "mismatch"
                    else -> "unavailable"
                }
                maybeLoadSourceInventory(requestId, cr)
            }
        }
    }

    private fun maybeLoadSourceInventory(requestId: String, cr: String) {
        if (requestId != activeRequestId || acceptedBulkRequest != requestId ||
            catalogueState == "loading" || indexRequested) return
        indexRequested = true
        // Reuse the exact catalogue response only after this request's
        // independently authenticated clinical patient has been accepted.
        loadSourceInventory(requestId, cr, catalogue?.payload,
            allowAuthenticatedRestFallback = catalogueState == "unavailable")
    }

    private fun refreshCurrent() {
        val cr = bundle?.patient?.crNo?.takeIf { it.matches(Regex("""\d{15}""")) } ?: crInput
        crInput = cr
        if (cr.matches(Regex("""\d{15}"""))) requestFetch()
    }

    private fun openLogin(manageSession: Boolean = false) {
        loginLauncher.launch(Intent(this, LoginActivity::class.java)
            .putExtra(LoginActivity.EXTRA_MANAGE_SESSION, manageSession))
    }

    private fun logout() {
        cancelTimeout()
        cancelCatalogue()
        catalogue = null
        catalogueState = "idle"
        acceptedBulkRequest = ""
        pdfOnlyOpen = false
        vault.clear()
        snapshotCache.clear()
        java.io.File(cacheDir,FullClinicalPdfActivity.PDF_FILE).delete()
        pdfIndexSelection = ""
        cacheDir.listFiles { file ->
            file.name.startsWith("nims-verified-") && file.name.endsWith(".pdf")
        }?.forEach { it.delete() }
        bundle = null
        verifiedRestReports = emptyList()
        accumulatedBulk = null
        bulkBatchCount = 0
        historyStatus = ""
        historyMode = "unknown"
        ReportTitleCache.clear()
        ReportLinkResolver.clear()
        apiReportCount = 0
        apiStage = "not_checked"
        activeRequestId = ""
        sessionState = SessionState.LOGIN_REQUIRED
        loadStage = LoadStage.IDLE
        statusText = "Logged out from NIMS on this app."
        engine.reloadSession()
    }

    private fun cancelTimeout() {
        currentTimeout?.let { handler.removeCallbacks(it) }
        currentTimeout = null
    }

    override fun onRendererGone(didCrash: Boolean) {
        handler.post {
            cancelTimeout()
            activeRequestId = ""
            patientHeaderRequestId = ""
            selectedBulkCounts = null
            DiagnosticEvents.record(if (didCrash) "WEBVIEW_RENDERER_CRASH" else "WEBVIEW_RENDERER_GONE")
            loadStage = if (bundle?.results?.isNotEmpty() == true) LoadStage.READY else LoadStage.ERROR
            statusText = if (bundle?.results?.isNotEmpty() == true)
                "NIMS browser renderer restarted. Loaded clinical results remain visible."
            else "NIMS browser renderer restarted. Retry the patient request."
            engine = NimsEngine(this, root, vault, this)
        }
    }

    override fun onSession(state: SessionState) {
        runOnUiThread {
            sessionState = state
            if (loadStage == LoadStage.IDLE || loadStage == LoadStage.CHECKING_SESSION) {
                statusText = when (state) {
                    SessionState.CONNECTED -> "NIMS connected. Session will be reused until the server expires it."
                    SessionState.LOGIN_REQUIRED -> "NIMS login required."
                    SessionState.EXPIRED -> "NIMS session expired. Log in again."
                    SessionState.CHECKING -> "Checking NIMS session…"
                    SessionState.ERROR -> "NIMS portal unreachable or session check failed. Use NIMS login to retry."
                    SessionState.UNKNOWN -> "NIMS session not checked yet."
                }
                if (loadStage == LoadStage.CHECKING_SESSION && state != SessionState.CHECKING) loadStage = LoadStage.IDLE
            }
        }
    }

    override fun onStage(requestId: String, stage: String) {
        if (stage.startsWith("bulk_selection:")) {
            val counts = stage.substringAfter(":").split("/").mapNotNull(String::toIntOrNull)
            selectedBulkCounts = counts.takeIf { it.size == 4 }
            return
        }
        if (requestId != activeRequestId) return
        runOnUiThread {
            if(requestId!=activeRequestId)return@runOnUiThread
            // Only fixed, non-PHI status tokens are retained in diagnostics.
            if(stage.matches(Regex("""[a-z_]{3,50}""")))
                lastStructuredStep=stage
            if(stage=="cr_lookup_retry") {
                statusText="NIMS CR search is delayed; retrying once using the same patient request…"
                DiagnosticEvents.record("CR_LOOKUP_RETRY")
                return@runOnUiThread
            }
            if(stage=="cr_lookup_submitted") {
                statusText="NIMS is loading the requested patient's Investigation Trends…"
                return@runOnUiThread
            }
            if(stage=="cr_panel_confirmed") {
                statusText="Patient CR verified on the NIMS results page."
                return@runOnUiThread
            }
            if(stage.startsWith("cr_panel_")) {
                lastStructuredFailure=stage
                DiagnosticEvents.record("CR_PANEL_NOT_CONFIRMED")
                return@runOnUiThread
            }
            if (stage == "bulk_mode_single") {
                historyMode = "single_bulk"
                historyStatus = "All available Custom Sheet tests and dates requested together."
                return@runOnUiThread
            }
            if (stage.startsWith("bulk_mode_staged:")) {
                historyMode = "staged"
                historyStatus = "Fetching the newest two-week results first; older dates will follow."
                return@runOnUiThread
            }
            if (stage == "bulk_partial_timeout") {
                historyStatus = "Older history fetch stopped after a server timeout; recent results remain available."
                return@runOnUiThread
            }
            if (stage.startsWith("fetching_older_results:")) {
                historyStatus = "Recent results ready · Fetching older dates (" +
                    stage.substringAfter(':') + ")…"
                return@runOnUiThread
            }
            if (stage == "bulk_complete") {
                historyStatus = "Available Custom Sheet dates loaded (" +
                    bulkBatchCount + " batch(es))."
                statusText = historyStatus
                return@runOnUiThread
            }
            when (stage) {
                "opening_trends" -> {
                    loadStage = LoadStage.OPENING_TRENDS
                    statusText = "Opening Investigation Trends…"
                }
                "loading_cr" -> {
                    loadStage = LoadStage.LOADING_CR
                    statusText = "Loading CR $activeCr…"
                }
                "preparing_custom_sheet" -> {
                    loadStage = LoadStage.CAPTURING_RESULTS
                    statusText = "Selecting all investigations and dates…"
                }
                "capturing_results" -> {
                    loadStage = LoadStage.CAPTURING_RESULTS
                    statusText = "Receiving structured NIMS results…"
                }
            }
        }
    }

    override fun onPatient(requestId: String, patient: PatientInfo) {
        if (requestId != activeRequestId) return
        if (patient.crNo != activeCr) return
        pendingPatient = patient
        patientHeaderRequestId = requestId
    }

    override fun onBulk(requestId: String, rawJson: String) {
        if (requestId != activeRequestId) return
        val cr = activeCr
        val patient = pendingPatient
        val selection = selectedBulkCounts
        // A request CR typed in the app is not proof the HIS actually displayed
        // that patient. Require the independently observed patient header.
        if (patientHeaderRequestId != requestId || patient.crNo != cr ||
            selection == null || selection.size != 4 ||
            selection[0] <= 0 || selection[0] != selection[1] ||
            selection[2] != selection[3]) {
            cancelTimeout()
            loadStage = LoadStage.ERROR
            statusText = "Patient identity or complete Custom Sheet selection not verified."
            return
        }
        worker.execute {
            try {
                if (requestId != activeRequestId) return@execute
                val parsed = BulkParser.parse(rawJson, cr, patient, emptyList())
                if (requestId != activeRequestId) return@execute
                runOnUiThread {
                    if (requestId != activeRequestId) return@runOnUiThread
                    cancelTimeout()
                    // Preserve earlier manually imported Enquiry for this CR.
                    val prior = bundle?.takeIf { it.patient.crNo == cr }
                    val withLedger = parsed.copy(
                        enquiryOrders = prior?.enquiryOrders.orEmpty(),
                        enquiryCapturedAt = prior?.enquiryCapturedAt ?: 0L
                    )
                    bundle = withLedger
                    compactChanges = prior?.let {
                        CompactLabRows.changeSummary(it.results, withLedger.results, it.retrievedAt)
                    }.orEmpty()
                    worker.execute {
                        if (requestId == activeRequestId) snapshotCache.save(withLedger)
                    }
                    bulkBatchCount = 1
                    accumulatedBulk = null
                    crInput = cr
                    loadStage = LoadStage.READY
                    lastStructuredFailure = "none"
                    apiStage = "structured_captured_not_reconciled"
                    historyStatus = "Complete Custom Sheet request accepted · " +
                        parsed.results.size + " populated result fields · Enquiry not reconciled"
                    statusText = historyStatus
                    if (parsed.patient.name.isNotBlank())
                        updateShelf { patientShelf.confirmedPatient(cr, parsed.patient.name) }
                    ProcessHealth.checkpoint(this@MainActivity, loadStage.name,
                        selectedTab.name, parsed.results.size, 0)
                    acceptedBulkRequest = requestId
                    maybeLoadSourceInventory(requestId, cr)
                }
            } catch (_: Exception) {
                DiagnosticEvents.record("STRUCTURED_FAILURE")
                runOnUiThread {
                    if (requestId != activeRequestId) return@runOnUiThread
                    cancelTimeout()
                    loadStage = LoadStage.ERROR
                    apiStage = "structured_rejected"
                    statusText = "NIMS structured response could not be safely normalized."
                }
            }
        }
    }

    private fun loadSourceInventory(requestId: String, cr: String, restPayload: Any?,
        allowAuthenticatedRestFallback: Boolean) {
        // A slow PDF index must not block new structured laboratory batches.
        inventoryWorker.execute {
            val inventory = try {
                if (requestId != activeRequestId) return@execute
                val verified = patientHeaderRequestId == requestId &&
                    pendingPatient.crNo == cr && bundle?.patient?.crNo == cr &&
                    sessionState == SessionState.CONNECTED
                val seed = if (verified && restPayload != null)
                    ReportPayloadParser.parseRest(restPayload, cr, verifiedPatientContext = true)
                else emptyList()
                reportRepository.load(cr, seed,
                    restAlreadyAttempted = !allowAuthenticatedRestFallback,
                    verifiedPatientContext = verified)
            } catch (_: IdentityMismatchException) {
                DiagnosticEvents.record("PDF_IDENTITY_MISMATCH")
                runOnUiThread {
                    if (requestId == activeRequestId)
                        statusText = "Report identity mismatch; PDF links withheld."
                }
                return@execute
            } catch (_: Exception) {
                DiagnosticEvents.record("REPORT_INDEX_FAILED")
                null
            }
            runOnUiThread {
                if (requestId != activeRequestId || bundle?.patient?.crNo != cr)
                    return@runOnUiThread
                val sources = inventory?.reports ?: return@runOnUiThread
                apiAttemptMs = RestReportDiagnostics.elapsedMs()
                val current = bundle ?: return@runOnUiThread
                val withInventory = current.copy(reports = sources)
                bundle = withInventory
                worker.execute {
                    if (requestId == activeRequestId) snapshotCache.save(withInventory)
                }
                val htmlCount = sources.count {
                    !it.sourceTag.startsWith("nims_rest_reportList")
                }
                val restCount = sources.size - htmlCount
                apiReportCount = htmlCount
                apiStage = if (sources.any {
                    it.sourceTag == "nims_rest_reportList_context"
                }) "rest_context_bound_metadata_not_specimen_linked"
                else if (sources.isNotEmpty()) "source_index_loaded_not_result_linked"
                else "source_inventory_missing"
                if (sources.isNotEmpty()) historyStatus =
                    current.results.size.toString() + " structured fields · " +
                        htmlCount + " report-index rows · " +
                        restCount + " REST metadata records (identities separate)"
                if (sources.any { it.url.isNotBlank() }) {
                    startPdfIndex(requestId,cr,sources)
                }
                if (sources.none { it.url.isNotBlank() }) {
                    ReportInventoryTrace.event("webview_attempt")
                    engine.fetchReportIndexHtml(cr, requestId)
                } else ReportInventoryTrace.event("inventory_only", sources.size)
            }
        }
    }

    override fun onReportIndexHtml(requestId: String, html: String, code: String) {
        if (requestId != activeRequestId) return
        if (code != "ok" || html.isBlank()) {
            ReportInventoryTrace.event("webview_unavailable")
            runOnUiThread {
                if (requestId == activeRequestId) statusText =
                    "Results ready · original PDF inventory unavailable (" + code + ")"
            }
            return
        }
        val cr = activeCr
        worker.execute {
            val reports = try {
                ReportPayloadParser.parseHtml(html, NimsUrls.CR_REPORTS, cr)
            } catch (_: IdentityMismatchException) {
                ReportInventoryTrace.event("webview_identity_mismatch")
                emptyList()
            } catch (_: Exception) {
                ReportInventoryTrace.event("webview_parse_error")
                emptyList()
            }
            if (reports.isEmpty()) ReportInventoryTrace.event("webview_empty")
            else ReportInventoryTrace.event("webview_verified_rows", reports.size)
            runOnUiThread {
                if (requestId != activeRequestId || bundle?.patient?.crNo != cr)
                    return@runOnUiThread
                if (reports.isNotEmpty()) {
                    val prior = bundle ?: return@runOnUiThread
                    val reconciled = (reports + prior.reports).distinctBy {
                        if (it.url.isNotBlank()) listOf("pdf", it.url,
                            it.reportNumber, it.reportStage, it.labNumber,
                            it.sampleNumber).joinToString("|")
                        else "index|" + it.id + "|" + it.title + "|" + it.date
                    }
                    val withInventory = prior.copy(reports = reconciled)
                    bundle = withInventory
                    worker.execute {
                        if (requestId == activeRequestId) snapshotCache.save(withInventory)
                    }
                    apiReportCount = reconciled.size
                    historyStatus = prior.results.size.toString() +
                        " structured fields · " + reconciled.size +
                        " source-index rows (not yet event-linked)"
                    statusText = prior.results.size.toString() +
                        " structured values · " + reconciled.count { it.url.isNotBlank() } +
                        " PDF links (" + reconciled.size + " index entries)"
                    startPdfIndex(requestId, cr, reconciled)
                } else statusText =
                    "Results ready · unable to reconcile original PDF inventory"
            }
        }
    }

    override fun onError(requestId: String, message: String) {
        if (requestId.isNotBlank() && requestId != activeRequestId) return
        cancelTimeout()
        runOnUiThread {
            if(requestId.isNotBlank() && requestId!=activeRequestId)return@runOnUiThread
            val authLike = Regex("(?i)auth|login|session").containsMatchIn(message)
            val panelTimeout=message.contains("requested CR results did not load",true)
            lastStructuredFailure=when {
                panelTimeout -> "cr_panel_timeout"
                authLike -> "authentication_required"
                message.contains("Custom Sheet",true) -> "custom_sheet_unavailable"
                message.contains("trends",true) -> "trends_unavailable"
                else -> "structured_failure"
            }
            apiStage=lastStructuredFailure
            DiagnosticEvents.record(when {
                panelTimeout -> "CR_PANEL_TIMEOUT"
                authLike -> "AUTH_REQUIRED"
                else -> "STRUCTURED_FAILURE"
            })
            if(bundle?.patient?.crNo==activeCr &&
                bundle?.results?.isNotEmpty()==true) {
                loadStage=LoadStage.READY
                statusText="NIMS live refresh failed. Previously loaded results remain available; verify their date before clinical use."
                return@runOnUiThread
            }
            if (bulkBatchCount > 0 && bundle?.results?.isNotEmpty() == true) {
                loadStage = LoadStage.READY
                historyStatus = "Older history interrupted; " + bulkBatchCount +
                    " accepted batch(es) remain available."
                if(authLike) {
                    sessionState=SessionState.LOGIN_REQUIRED
                    pendingCrAfterLogin=activeCr
                }
                statusText=historyStatus
                return@runOnUiThread
            }
            if(verifiedRestReports.isNotEmpty()) {
                loadStage=LoadStage.READY
                if(authLike)pendingCrAfterLogin=activeCr
                statusText=if(authLike)
                    "REST catalogue available; log in for structured laboratory results."
                else "REST catalogue only; NIMS clinical results could not be retrieved. Retry Get results."
                return@runOnUiThread
            }
            if(authLike) {
                sessionState=SessionState.LOGIN_REQUIRED
                pendingCrAfterLogin=activeCr
                loadStage=LoadStage.IDLE
                statusText="NIMS session needs login. Complete CAPTCHA once; this CR will resume."
                openLogin()
            } else {
                loadStage=LoadStage.ERROR
                statusText=if(panelTimeout)
                    "The NIMS Investigation Trends page did not confirm this patient's CR. Retry Get results; login may need refreshing if it persists."
                else message.replace(Regex("""\b\d{15}\b"""),"[CR redacted]").take(180)
                restoreMatchingSnapshot(activeRequestId)
            }
        }
    }

    private fun diagnosticsText(includeAudit: Boolean = true): String {
        val current = bundle
        return buildString {
            appendLine("NIMS Results diagnostics · entire app")
            appendLine("diagnostics.format=v5")
            appendLine("app.version=${BuildConfig.VERSION_NAME}")
            appendLine("app.sourceCommit=${BuildConfig.SOURCE_COMMIT}")
            appendLine("app.signingCertSha256=" + ApkSigningIdentity.sha256(this@MainActivity))
            appendLine("app.lastCrash=" + CrashTrace.last(this@MainActivity))
            appendLine(ProcessHealth.snapshot(this@MainActivity))
            appendLine("app.sessionState=$sessionState")
            appendLine("app.loadStage=$loadStage")
            appendLine("app.crInputLength=${crInput.length}")
            appendLine("app.activeCrPresent=${activeCr.isNotBlank()}")
            appendLine("app.pendingCrAfterLogin=${pendingCrAfterLogin.isNotBlank()}")
            appendLine("app.hasBundle=${current != null}")
            appendLine("app.resultCount=${current?.results?.size ?: 0}")
            appendLine("app.reportCount=${current?.reports?.size ?: 0}")
            appendLine("api.stage=$apiStage")
            appendLine("api.lastStructuredStep=$lastStructuredStep")
            appendLine("api.lastStructuredFailure=$lastStructuredFailure")
            appendLine("api.verifiedReportCount=$apiReportCount")
            appendLine("api.restElapsedMs=$apiAttemptMs")
            appendLine("bulk.acceptedBatches=$bulkBatchCount")
            appendLine("bulk.fetchMode=$historyMode")
            appendLine("bulk.historyStatus=" + historyStatus.take(100))
            append(UiDiagnosticHistory.snapshot(this@MainActivity))
            append(EnquiryCaptureDiagnostics.snapshot(this@MainActivity))
            appendLine("report_index.events=" + ReportInventoryTrace.snapshot())
            appendLine(RestReportDiagnostics.snapshot())
            appendLine("pdf.performance=" + PdfPerformanceTrace.describe())
            appendLine("pdf.targetedSourceChecks.planned=$pdfEvidenceTargets")
            appendLine("pdf.targetedSourceChecks.attempted=$pdfInspectedCount")
            appendLine("pdf.targetedSourceChecks.crVerified=$pdfConfirmedCount")
            appendLine("pdf.targetedSourceChecks.availablePdfIndex=$pdfTotalCount")
            appendLine("pdf.targetedSourceChecks.requiresExplicitCr=true")
            appendLine("engine.sessionProbeAvailable=" + (::engine.isInitialized))
            if (::engine.isInitialized) {
                // Engine details are restricted to boolean lifecycle evidence.
                val safe = engine.safeDiagnostics().lineSequence()
                    .filterNot { it.startsWith("engine.currentPath=") }
                    .joinToString("\n")
                appendLine(safe)
            }
            if (includeAudit) append(AppDiagnostics.summarize(current))
        }
    }

    private fun copyDiagnostics() {
        // WebView/Activity diagnostics must be read on the UI thread; full
        // investigation-to-PDF analysis must NOT block it.
        val header = diagnosticsText(includeAudit = false)
        val current = bundle
        Toast.makeText(this, "Compiling redacted diagnostics…", Toast.LENGTH_SHORT).show()
        diagnosticsWorker.execute {
            val audit = runCatching { AppDiagnostics.summarize(current) }
                .getOrDefault("audit.error=analysis_unavailable\n")
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(
                    ClipData.newPlainText("NIMS diagnostics", header + audit)
                )
                Toast.makeText(this, "App-wide diagnostics copied", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun browseSourceReports(test: String) {
        // NIMS often uses accession or generic department titles in its index.
        // Do not apply an exact-name search that hides the actual source PDF.
        reportQueryPrefill = ""

        reportCategoryPrefill = when {
            Regex("""(?i)blood\s*group|antibody\s*screen|transfusion|cross\s*match""")
                .containsMatchIn(test) -> "Blood bank"
            ClinicalReportRenderer.isMicrobiologyInvestigation(test) -> "Microbiology"
            else -> "All"
        }
        allResultsSourceFilter = reportCategoryPrefill
        selectedTab = ResultsTab.ALL
    }

    private fun startPdfIndex(requestId: String, cr: String, reports: List<ReportRef>) {
        pdfIndexSelection = requestId
        pdfInspectedCount = 0
        pdfConfirmedCount = 0
        pdfTotalCount = reports.map { it.url }.filter(String::isNotBlank).distinct().size
        if (sessionState != SessionState.CONNECTED) return
        val studies = ClinicalChronology.days(bundle?.results.orEmpty())
            .flatMap { it.studies }
        // Bounded, serial source check of only the clinically unresolved
        // report types. Never bulk-download a patient's hundreds of PDFs.
        val targets=studies.sortedWith(compareBy<ClinicalChronology.Study> {
            when {
                ClinicalPresentation.isCulture(it.title) -> 0
                Regex("""(?i)gram|giemsa|stain|smear|calcofluor|koh|afb""")
                    .containsMatchIn(it.title) -> 0
                it.title.contains("coombs",true) -> 2
                Regex("""(?i)pcr|viral[ -]*load|quantiferon|igra|lupus[ -]*anticoagulant|lac[ -]*(?:screen|confirm)|fibrinogen|bone[ -]*marrow|trephine|pt/aptt|pt[ /]*inr|blood[ -]*(?:group|type)|antibody[ -]*screen|bgt""")
                    .containsMatchIn(it.title) -> 2
                Regex("""(?i)malaria|microfilaria|filaria|smear\s+for\s+mp|strip\s+test\s+for\s+mp""")
                    .containsMatchIn(it.title) -> 2
                Regex("""(?i)(?:calcofluor|fungal.*(?:stain|fluorescen|koh)|koh.*(?:preparation|mount))""")
                    .containsMatchIn(it.title) -> 2
                ClinicalReportRenderer.isUrineRoutine(it.title) -> 3
                Regex("""(?i)csf|pleural|ascitic|synovial|fluid\s+cell""")
                    .containsMatchIn(it.title) -> 4
                else -> 10
            }
        }.thenByDescending { it.date }).filter { study ->
            ClinicalReportRenderer.isUrineRoutine(study.title) ||
                study.title.contains("coombs",true) ||
                Regex("""(?i)(?:calcofluor|fungal.*(?:stain|fluorescen|koh)|koh.*(?:preparation|mount))""")
                    .containsMatchIn(study.title) ||
                Regex("""(?i)csf|pleural|ascitic|synovial|fluid\s+cell""")
                    .containsMatchIn(study.title) ||
                ClinicalPresentation.isCulture(study.title) ||
                Regex("""(?i)gram|giemsa|stain|smear|calcofluor|koh|afb""")
                    .containsMatchIn(study.title) ||
                Regex("""(?i)pcr|viral[ -]*load|quantiferon|igra|lupus[ -]*anticoagulant|lac[ -]*(?:screen|confirm)|fibrinogen|bone[ -]*marrow|trephine|pt/aptt|pt[ /]*inr|blood[ -]*(?:group|type)|antibody[ -]*screen|bgt""")
                    .containsMatchIn(study.title) ||
                Regex("""(?i)malaria|microfilaria|filaria|smear\s+for\s+mp|strip\s+test\s+for\s+mp""")
                    .containsMatchIn(study.title)
        }.flatMap { study ->
            val options=SourceMetadataReview.pdfCandidates(study.rows,reports)
                .filter { it.url.isNotBlank() }.distinctBy { it.url }
            // Two same-date aerobic cultures must BOTH be inspected to
            // resolve a unique specimen. Inspection != source attribution.
            SourceMetadataReview.inspectionCandidates(study.title,options)
        }.distinctBy { it.url }.take(12)
        pdfEvidenceTargets=targets.size
        if(targets.isEmpty()) return
        pdfEvidenceWorker.execute {
            val enricher=PdfSourceEnricher(applicationContext)
            targets.forEach { report ->
                val selected={ requestId==activeRequestId &&
                    requestId==pdfIndexSelection && cr==activeCr &&
                    !Thread.currentThread().isInterrupted }
                if(!selected()) return@execute
                val ok=enricher.inspect(report,cr,selected)
                runOnUiThread {
                    if(requestId!=activeRequestId || cr!=bundle?.patient?.crNo)
                        return@runOnUiThread
                    pdfInspectedCount++
                    if(ok) {
                        pdfConfirmedCount++
                        reportTitleEpoch++
                    } else DiagnosticEvents.record("TARGET_PDF_EVIDENCE_UNAVAILABLE")
                }
            }
        }
    }

    /** Verify only on-screen PDF candidates. No navigation is blocked and
     * failed documents are not retried on every Compose recomposition.
     * Explicit "Verify matching" and "Reconcile PDFs" can still retry. */
    private fun autoVerifyVisiblePdf(rows:List<LabResult>,
        candidates:List<ReportRef>,cr:String) {
        if(sessionState!=SessionState.CONNECTED || bundle?.patient?.crNo!=cr)return
        val request=activeRequestId
        val picked=SourceMetadataReview.inspectionCandidates(
            rows.firstOrNull()?.test.orEmpty(),candidates)
            .filter { it.url.isNotBlank() }.take(3)
            .filter { report ->
                !ReportTitleCache.hasVerifiedEvidence(report.url,cr) &&
                    autoPdfRequested.add(cr+"|"+report.url)
            }
        if(picked.isEmpty())return
        pdfEvidenceWorker.execute {
            val enricher=PdfSourceEnricher(applicationContext)
            picked.forEach { report ->
                val selected={request==activeRequestId &&
                    cr==activeCr && !Thread.currentThread().isInterrupted}
                if(!selected())return@execute
                val ok=enricher.inspect(report,cr,selected)
                if(ok)runOnUiThread {
                    if(request==activeRequestId && cr==bundle?.patient?.crNo)
                        reportTitleEpoch++
                }
            }
        }
    }

    /** User-requested reconciliation of the *whole microbiology source index*
     * using one background worker. The app remains responsive. Previously
     * the first 12 source PDFs were inspected then evicted; the remaining
     * tests could never acquire collection/report provenance. */
    private fun reconcileMicrobiologyIndex(current:ClinicalBundle) {
        if(sourceReconcileRunning)return
        if(sessionState!=SessionState.CONNECTED) {
            Toast.makeText(this,"Sign in to NIMS to verify source PDFs",
                Toast.LENGTH_LONG).show()
            return
        }
        val cr=current.patient.crNo
        val request=activeRequestId
        val dates=ClinicalChronology.days(current.results)
            .flatMap { it.studies }
            .filter { ClinicalReportRenderer.isMicrobiologyInvestigation(it.title) }
            .map { it.date }.filter { it!=LocalDate.MIN }
        if(dates.isEmpty())return
        // Include generic "staining" index rows and later final cultures.
        // The signed PDF determines the actual test, not the index title.
        val candidates=current.reports.asSequence().filter { report ->
            report.url.isNotBlank() &&
                !report.sourceTag.startsWith("nims_rest_reportList") &&
                (report.department.contains("microbiology",true) ||
                    report.department.contains("bacteriology",true) ||
                    ClinicalReportRenderer.isMicrobiologyInvestigation(report.title) ||
                    Regex("""(?i)^staining$|^bacteriology$|^microscopy$""")
                        .containsMatchIn(report.title))
        }.filter { report ->
            val collected=RecentReportDates.parse(
                report.collectionDateTime.ifBlank { report.date })
            collected!=null && dates.any { day ->
                val span=java.time.temporal.ChronoUnit.DAYS.between(collected,day)
                span in 0L..14L || span in -2L..0L
            }
        }.distinctBy { it.url }.take(100).toList()
        if(candidates.isEmpty()) {
            statusText="No suitable microbiology source PDFs in the index."
            return
        }
        sourceReconcileTotal=candidates.size
        sourceReconcileDone=0
        sourceReconcileRunning=true
        pdfEvidenceWorker.execute {
            val enricher=PdfSourceEnricher(applicationContext)
            try {
                for(report in candidates) {
                    if(Thread.currentThread().isInterrupted ||
                        request!=activeRequestId || cr!=activeCr)break
                    val stillSelected={
                        !Thread.currentThread().isInterrupted &&
                        request==activeRequestId && cr==activeCr
                    }
                    val verified=if(ReportTitleCache.hasVerifiedEvidence(report.url,cr))
                        true else enricher.inspect(report,cr,stillSelected)
                    runOnUiThread {
                        if(request==activeRequestId && cr==bundle?.patient?.crNo) {
                            sourceReconcileDone++
                            if(verified)reportTitleEpoch++
                        }
                    }
                }
            } finally {
                runOnUiThread { sourceReconcileRunning=false }
            }
        }
    }

    /** Explicit, bounded source verification for an older or ambiguous
     * microbiology card; does not block scrolling or create false PDF links. */
    private fun verifyMicrobiologySources(
        rows: List<LabResult>, candidates: List<ReportRef>, cr: String
    ) {
        if(sessionState!=SessionState.CONNECTED || cr!=bundle?.patient?.crNo) {
            statusText="NIMS session required to verify PDF sources."
            return
        }
        val test=rows.firstOrNull()?.test.orEmpty()
        val choices=SourceMetadataReview.inspectionCandidates(test,candidates)
            .distinctBy { it.url }.take(3)
        if(choices.isEmpty()) {
            browseSourceReports(test)
            return
        }
        val request=activeRequestId
        Toast.makeText(this,"Checking NIMS source PDFs…",Toast.LENGTH_SHORT).show()
        pdfEvidenceWorker.execute {
            val enricher=PdfSourceEnricher(applicationContext)
            choices.forEach { report ->
                val selected={ !Thread.currentThread().isInterrupted &&
                    cr==bundle?.patient?.crNo &&
                    request==activeRequestId }
                if(!selected())return@execute
                val ok=enricher.inspect(report,cr,selected)
                runOnUiThread {
                    if(!selected())return@runOnUiThread
                    if(ok)reportTitleEpoch++
                    else DiagnosticEvents.record("USER_PDF_SOURCE_UNAVAILABLE")
                }
            }
        }
    }

    private fun openReport(url: String) {
        if (ReportPayloadParser.safeReportUrl(url).isBlank()) return
        startActivity(Intent(this, ReportActivity::class.java)
            .putExtra(ReportActivity.EXTRA_URL, url)
            .putExtra(ReportActivity.EXTRA_EXPECTED_CR, bundle?.patient?.crNo.orEmpty()))
    }

    @Composable
    private fun LockedScreen() {
        MaterialTheme {
            Column(
                modifier = Modifier.fillMaxSize().background(Color(0xFF0C2D4C)).padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("NIMS Results", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(12.dp))
                Text("Clinical results are locked on this device.", color = Color.White)
                Spacer(Modifier.height(20.dp))
                Button(onClick = { requestDeviceUnlock() }) { Text("Unlock with device PIN") }
            }
        }
    }

    @Composable
    private fun NimsApp() {
        val colors = lightColorScheme(
            primary = Color(0xFF0B5CAB),
            onPrimary = Color.White,
            primaryContainer = Color(0xFFD8E9FF),
            surface = Color(0xFFF7F9FC),
            surfaceVariant = Color(0xFFEAF0F7),
            error = Color(0xFFB3261E)
        )
        val current = bundle
        var toolsOpen by remember(current?.patient?.crNo) { mutableStateOf(false) }
        val scrollByTab = remember(current?.patient?.crNo) {
            ResultsTab.entries.associateWith { LazyListState() }
        }
        MaterialTheme(colorScheme = colors) {
            Scaffold(
                topBar = { AppHeader() },
                containerColor = MaterialTheme.colorScheme.surface
            ) { padding ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .navigationBarsPadding()
                ) {
                    // Keep CR entry and connection tools accessible without permanently
                    // occupying the clinical results viewport.
                    if (current == null || toolsOpen) {
                        ConnectionPanel()
                        CrPanel()
                    }
                    if (loadStage !in setOf(LoadStage.IDLE, LoadStage.READY, LoadStage.ERROR)) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(statusText, modifier = Modifier.padding(horizontal = 12.dp, vertical = 3.dp),
                            color = Color(0xFF486581), fontSize = 11.sp, maxLines = 2)
                    } else if (loadStage == LoadStage.ERROR) {
                        Text(statusText, modifier = Modifier.padding(horizontal = 12.dp, vertical = 3.dp),
                            color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                    }
                    if (shelfOpen) {
                        PatientShelfScreen()
                    } else if (current == null) {
                        if (SelectedRestPdf.validCr(activeCr) && crInput == activeCr &&
                            catalogueState != "idle") {
                            TextButton(onClick = { pdfOnlyOpen = !pdfOnlyOpen }) {
                                Text(if (pdfOnlyOpen) "Hide reports" else "PDFs · " + catalogueLabel())
                            }
                        }
                        if (pdfOnlyOpen && crInput == activeCr) {
                            PdfFirstScreen(null, scrollByTab.getValue(ResultsTab.PDFS))
                        } else EmptyHome()
                    } else {
                        PatientStrip(current, onToggleTools = { toolsOpen = !toolsOpen })
                        NativeTabs()
                        if (catalogueState != "idle" && activeCr == current.patient.crNo) {
                            Text(catalogueLabel(), Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                fontSize = 11.sp)
                        }
                        if (selectedTab == ResultsTab.OVERVIEW && compactChanges.isNotBlank()) {
                            Text(compactChanges, Modifier.padding(horizontal = 12.dp, vertical = 3.dp),
                                fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        }
                        if (selectedTab == ResultsTab.OVERVIEW && historyStatus.isNotBlank()) {
                            Text(historyStatus,
                                modifier = Modifier.fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 2.dp),
                                fontSize = 10.sp, maxLines = 1,
                                color = Color(0xFF486581))
                        }
                        if (current.source == "nims_rest_report_list" && current.results.isEmpty()) {
                            Surface(color = Color(0xFFEAF3FF)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "REST report index verified · full labs need structured NIMS session",
                                        modifier = Modifier.weight(1f),
                                        fontSize = 11.sp,
                                        color = Color(0xFF24496A)
                                    )
                                    if (loadStage == LoadStage.READY) {
                                        TextButton(onClick = { openLogin() }) {
                                            Text("Load labs", fontSize = 12.sp)
                                        }
                                    }
                                }
                            }
                        }
                        Box(modifier = Modifier.fillMaxSize()) {
                            when (selectedTab) {
                                ResultsTab.OVERVIEW -> OverviewScreen(current, scrollByTab.getValue(ResultsTab.OVERVIEW))
                                ResultsTab.RECENT -> RecentScreen(current, scrollByTab.getValue(ResultsTab.RECENT))
                                ResultsTab.ID -> IdFocusScreen(current, scrollByTab.getValue(ResultsTab.ID))
                                ResultsTab.LABS -> LabsScreen(current, scrollByTab.getValue(ResultsTab.LABS))
                                ResultsTab.MICROBIOLOGY -> MicroScreen(current, scrollByTab.getValue(ResultsTab.MICROBIOLOGY))
                                ResultsTab.TRENDS -> TrendsScreen(current, scrollByTab.getValue(ResultsTab.TRENDS))
                                ResultsTab.ALL -> AllResultsScreen(current, scrollByTab.getValue(ResultsTab.ALL))
                                ResultsTab.PDFS -> PdfFirstScreen(current, scrollByTab.getValue(ResultsTab.PDFS))
                            }
                            DraggableResultsScrollbar(
                                scrollByTab.getValue(selectedTab),
                                Modifier.align(Alignment.CenterEnd)
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun AppHeader() {
        Surface(
            color = Color(0xFF0C2D4C),
            shadowElevation = 4.dp
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(color = Color.White, shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.size(34.dp)) {
                    Image(
                        painter = painterResource(id = R.drawable.nims_logo),
                        contentDescription = "NIMS official logo",
                        modifier = Modifier.size(34.dp)
                    )
                }
                Spacer(Modifier.width(7.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("NIMS Results", color = Color.White,
                        fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text("Nizam's Institute of Medical Sciences · Punjagutta",
                        color = Color(0xFFBDCAD6), fontSize = 9.sp, maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
                TextButton(onClick={openLogin(manageSession=true)}) {
                    SessionBadge(sessionState)
                }
            }
        }
    }

    @Composable
    private fun SessionBadge(state: SessionState) {
        val (label, color) = when (state) {
            SessionState.CONNECTED -> "Connected" to Color(0xFF2E7D32)
            SessionState.CHECKING -> "Checking" to Color(0xFFEF6C00)
            SessionState.EXPIRED -> "Expired" to Color(0xFFC62828)
            SessionState.LOGIN_REQUIRED -> "Login" to Color(0xFFC62828)
            SessionState.ERROR -> "Error" to Color(0xFFC62828)
            SessionState.UNKNOWN -> "Session" to Color(0xFF607D8B)
        }
        Surface(color = color.copy(alpha = 0.18f), shape = RoundedCornerShape(20.dp)) {
            Text(label, color = if (state == SessionState.CONNECTED) Color(0xFFB9F6CA) else Color.White, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
    }

    @Composable
    private fun ConnectionPanel() {
        Column(modifier = Modifier.fillMaxWidth()
            .background(Color.White).padding(horizontal = 12.dp, vertical = 5.dp)) {
            Text(statusText, fontSize = 11.sp, color = Color(0xFF486581),
                maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Row(modifier = Modifier.fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (sessionState != SessionState.CONNECTED) {
                    TextButton(onClick = { openLogin() }) { Text("NIMS login", fontSize = 12.sp) }
                } else {
                    TextButton(onClick = { engine.checkSession() }) { Text("Check", fontSize = 12.sp) }
                }
                // Portal session management must remain accessible even when
                // the hospital has expired or rejected a concurrent login.
                TextButton(onClick = { openLogin(manageSession = true) }) {
                    Text("Manage NIMS logins", fontSize = 12.sp)
                }
                if(sessionState==SessionState.CONNECTED)
                    TextButton(onClick = { logout() }) { Text("Clear local", fontSize = 12.sp) }
                TextButton(onClick = { toggleAppLock() }) {
                    Text(if (appLockEnabled) "Lock On" else "Device lock", fontSize = 12.sp)
                }
                TextButton(onClick = { copyDiagnostics() }) {
                    Text("Copy app diagnostics", fontSize = 12.sp)
                }
            }
        }
    }

    private fun acceptScannedCr(payloads:List<String>) {
        val crs=payloads.mapNotNull(CrScanParser::parse).distinct()
        when(crs.size) {
            1 -> {
                crInput=crs.single()
                DiagnosticEvents.record("CR_SCAN_VALID")
                Toast.makeText(this,"CR entered. Check it before Get results.",
                    Toast.LENGTH_LONG).show()
            }
            0 -> {
                DiagnosticEvents.record("CR_SCAN_UNRECOGNIZED")
                Toast.makeText(this,"No unambiguous 15-digit NIMS CR found. Reframe or enter manually.",
                    Toast.LENGTH_LONG).show()
            }
            else -> {
                DiagnosticEvents.record("CR_SCAN_MULTIPLE")
                Toast.makeText(this,"Multiple CR numbers detected. Scan one code at a time.",
                    Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun decodeCrImage(uri:Uri) {
        val scanner=BarcodeScanning.getClient(
            BarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_QR_CODE,
                    Barcode.FORMAT_CODE_128,Barcode.FORMAT_CODE_39,
                    Barcode.FORMAT_CODE_93,Barcode.FORMAT_PDF417,
                    Barcode.FORMAT_AZTEC,Barcode.FORMAT_DATA_MATRIX,
                    Barcode.FORMAT_ITF,Barcode.FORMAT_CODABAR,
                    Barcode.FORMAT_EAN_13,Barcode.FORMAT_EAN_8,
                    Barcode.FORMAT_UPC_A,Barcode.FORMAT_UPC_E)
                .build())
        val input=runCatching {InputImage.fromFilePath(this,uri)}.getOrElse {
            scanner.close()
            DiagnosticEvents.record("CR_SCAN_IMAGE_UNREADABLE")
            Toast.makeText(this,"Image not readable; try another photo.",
                Toast.LENGTH_LONG).show()
            return
        }
        scanner.process(input)
            .addOnSuccessListener { scanned ->
                acceptScannedCr(scanned.mapNotNull { it.rawValue })
            }.addOnFailureListener {
                DiagnosticEvents.record("CR_SCAN_IMAGE_FAILED")
                Toast.makeText(this,"Image scan failed. Try a sharper, well-lit photo.",
                    Toast.LENGTH_LONG).show()
            }.addOnCompleteListener { scanner.close() }
    }

    private fun captureCrPhoto() {
        val directory=File(cacheDir,"scan").apply { mkdirs() }
        val file=File(directory,"nims-cr-capture.jpg")
        runCatching {
            if(file.exists())file.delete()
            pendingScanUri=FileProvider.getUriForFile(this,
                packageName+".scanprovider",file)
            crCameraCapture.launch(pendingScanUri!!)
        }.onFailure {
            DiagnosticEvents.record("CR_CAMERA_UNAVAILABLE")
            crImagePicker.launch("image/*")
        }
    }

    private fun scanCrBarcode() {
        // Live scanner: broad 1D/2D support with auto zoom. A bundled ML Kit
        // image/camera route remains available if the GMS module fails.
        val options=GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE,Barcode.FORMAT_CODE_128,
                Barcode.FORMAT_CODE_39,Barcode.FORMAT_CODE_93,
                Barcode.FORMAT_PDF417,Barcode.FORMAT_AZTEC,
                Barcode.FORMAT_DATA_MATRIX,Barcode.FORMAT_ITF)
            .enableAutoZoom()
            .build()
        GmsBarcodeScanning.getClient(this,options).startScan()
            .addOnSuccessListener { barcode ->
                acceptScannedCr(listOfNotNull(barcode.rawValue))
            }
            .addOnFailureListener {
                DiagnosticEvents.record("CR_SCAN_GMS_UNAVAILABLE")
                // Use the device camera with the bundled decoder; never ask
                // the clinician to sign in again just to use the scanner.
                captureCrPhoto()
            }
    }

    @Composable
    private fun CrPanel() {
        var localCr by remember(crInput) { mutableStateOf(crInput) }
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            colors = CardDefaults.cardColors(containerColor = Color.White)
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text("CR NUMBER", fontSize = 11.sp, color = Color(0xFF66788A), fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(5.dp))
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val compact = maxWidth < 560.dp
                    if (compact) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            OutlinedTextField(
                                value = localCr,
                                onValueChange = {
                                    val next = it.filter(Char::isDigit).take(15)
                                    localCr = next
                                    crInput = next
                                },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                placeholder = { Text("15-digit CR number") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                trailingIcon = {
                                    IconButton(onClick = { scanCrBarcode() }) {
                                        Text("▣", fontSize = 21.sp,
                                            color = Color(0xFF00769C))
                                    }
                                }
                            )
                            Row(Modifier.fillMaxWidth(),
                                horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick={scanCrBarcode()}) {
                                    Text("Scan QR / Barcode",fontSize=12.sp)
                                }
                                TextButton(onClick={captureCrPhoto()}) {
                                    Text("Camera photo",fontSize=12.sp)
                                }
                                TextButton(onClick={crImagePicker.launch("image/*")}) {
                                    Text("From image",fontSize=12.sp)
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            Button(
                                onClick = {
                                    crInput = localCr
                                    requestFetch()
                                },
                                enabled = localCr.length == 15 && loadStage in setOf(LoadStage.IDLE, LoadStage.READY, LoadStage.ERROR),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                if (loadStage !in setOf(LoadStage.IDLE, LoadStage.READY, LoadStage.ERROR)) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
                                    Spacer(Modifier.width(6.dp))
                                }
                                Text(if (bundle?.patient?.crNo == localCr) "Refresh results" else "Get results")
                            }
                        }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = localCr,
                                onValueChange = {
                                    val next = it.filter(Char::isDigit).take(15)
                                    localCr = next
                                    crInput = next
                                },
                                modifier = Modifier.weight(1f),
                                singleLine = true,
                                placeholder = { Text("15-digit CR number") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                trailingIcon = {
                                    IconButton(onClick = { scanCrBarcode() }) {
                                        Text("▣", fontSize = 21.sp,
                                            color = Color(0xFF00769C))
                                    }
                                }
                            )
                            Spacer(Modifier.width(8.dp))
                            Button(
                                onClick = {
                                    crInput = localCr
                                    requestFetch()
                                },
                                enabled = localCr.length == 15 && loadStage in setOf(LoadStage.IDLE, LoadStage.READY, LoadStage.ERROR)
                            ) {
                                Text(if (bundle?.patient?.crNo == localCr) "Refresh" else "Get results")
                            }
                        }
                    }
                }
                val suggested = shelfEntries.filter {
                    localCr.isBlank() || it.cr.startsWith(localCr)
                }.take(4)
                if (suggested.isNotEmpty()) {
                    Text("Previously used CRs", fontSize = 10.sp,
                        color = Color(0xFF66788A))
                    Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        suggested.forEach { patient ->
                            TextButton(onClick = { openSavedCr(patient.cr) }) {
                                Text(patient.name.ifBlank { patient.cr }.take(24),
                                    fontSize = 11.sp, maxLines = 1)
                            }
                        }
                    }
                }
                TextButton(onClick = { shelfOpen = !shelfOpen },
                    modifier = Modifier.fillMaxWidth()) {
                    Text(if (shelfOpen) "Close saved patients"
                         else "Recent CRs / Favorites / Follow-up / Research")
                }
            }
        }
    }

    @Composable
    private fun EmptyHome() {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(22.dp))
            Text("Enter a 15-digit CR number above.", fontWeight = FontWeight.SemiBold, fontSize = 18.sp, color = Color(0xFF23384D))
            Spacer(Modifier.height(8.dp))
            Text(
                "Login is requested only when the NIMS server session is absent or expired. The CR field remains native and usable even while NIMS pages load in the background.",
                color = Color(0xFF66788A),
                fontSize = 13.sp
            )
        }
    }

    @Composable
    private fun PatientShelfScreen() {
        var filter by remember { mutableStateOf("Recent") }
        var editingCr by remember { mutableStateOf("") }
        var draftNote by remember { mutableStateOf("") }
        val shown = shelfEntries.filter { row ->
            filter == "Recent" || filter in row.lists
        }.sortedByDescending { it.lastUsed }
        LazyColumn(modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(10.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Saved patients", fontSize = 18.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f))
                    TextButton(onClick = { shelfOpen = false }) { Text("Close") }
                }
                Text("Encrypted on this phone · no laboratory data saved · unlock required on app return",
                    fontSize = 11.sp, color = Color(0xFF66788A))
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    (listOf("Recent") + PatientShelfRules.LISTS).forEach { option ->
                        FilterChip(selected = filter == option,
                            onClick = { filter = option },
                            label = { Text(option, fontSize = 11.sp) })
                    }
                }
            }
            if (shown.isEmpty()) {
                item { Text("No patients in this list yet. Enter a CR number or save a patient from the result header.",
                    color = Color(0xFF66788A), fontSize = 12.sp) }
            }
            items(shown, key = { it.cr }) { person ->
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.fillMaxWidth().padding(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(person.name.ifBlank { "CR " + person.cr },
                                    fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                Text(person.cr, color = Color(0xFF66788A), fontSize = 11.sp)
                            }
                            Button(onClick = { openSavedCr(person.cr) },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)) {
                                Text("Open", fontSize = 12.sp)
                            }
                        }
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            PatientShelfRules.LISTS.forEach { list ->
                                FilterChip(selected = list in person.lists,
                                    onClick = { togglePatientList(person.cr, list) },
                                    label = { Text(list, fontSize = 10.sp) })
                            }
                        }
                        if (person.note.isNotBlank()) {
                            Text(person.note, fontSize = 11.sp, color = Color(0xFF486581),
                                maxLines = 3)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = {
                                editingCr = person.cr
                                draftNote = person.note
                            }) { Text("Edit note", fontSize = 11.sp) }
                            TextButton(onClick = {
                                updateShelf { patientShelf.remove(person.cr) }
                            }) { Text("Remove", fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }
            if (filter == "Recent" && shelfEntries.any { it.lists.isEmpty() }) {
                item {
                    TextButton(onClick = {
                        updateShelf { patientShelf.clearRecent() }
                    }) { Text("Clear unsaved recent CRs", color = MaterialTheme.colorScheme.error) }
                }
            }
        }
        if (editingCr.isNotBlank()) {
            AlertDialog(
                onDismissRequest = { editingCr = "" },
                title = { Text("Private patient note") },
                text = {
                    OutlinedTextField(value = draftNote,
                        onValueChange = { draftNote = it.take(180) },
                        minLines = 2, maxLines = 4,
                        label = { Text("Follow-up note (optional)") })
                },
                confirmButton = {
                    TextButton(onClick = {
                        val cr = editingCr
                        updateShelf { patientShelf.setNote(cr, draftNote) }
                        editingCr = ""
                    }) { Text("Save") }
                },
                dismissButton = {
                    TextButton(onClick = { editingCr = "" }) { Text("Cancel") }
                }
            )
        }
    }

    @Composable
    private fun PatientStrip(current: ClinicalBundle, onToggleTools: () -> Unit) {
        // Keep patient identity visible while giving results more screen space.
        // Diagnostics, logout and session management remain under CR tools.
        Surface(color = Color(0xFFEFF6FF)) {
            Row(
                modifier = Modifier.fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(current.patient.name.ifBlank { "Patient · identity pending" },
                        fontWeight = FontWeight.Bold, fontSize = 13.sp,
                        maxLines = 1, color = Color(0xFF102A43),
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    val subtitle = listOf(current.patient.age,
                        current.patient.sex.replace(Regex("(?i)age\\s*:.*"), "").trim(),
                        "CR " + current.patient.crNo).filter(String::isNotBlank)
                        .joinToString(" · ")
                    Text(subtitle, fontSize = 10.sp, maxLines = 1,
                        color = Color(0xFF486581),
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    if (apiStage in setOf("encrypted_cache_not_live_verified", "cached_after_live_failure") ||
                        lastStructuredFailure != "none") Text(
                        "Previous results · " + java.text.DateFormat
                            .getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
                            .format(java.util.Date(current.retrievedAt)),
                        fontSize = 10.sp, color = Color(0xFF875B22), maxLines = 1)
                }
                val favorite = shelfEntries.firstOrNull { it.cr == current.patient.crNo }
                    ?.lists?.contains("Favorites") == true
                TextButton(onClick = { togglePatientList(current.patient.crNo, "Favorites") },
                    contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp)) {
                    Text(if (favorite) "★" else "☆", fontSize = 19.sp)
                }
                TextButton(onClick = { shelfOpen = true },
                    contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp)) {
                    Text("Patients", fontSize = 11.sp)
                }
                TextButton(onClick = { refreshCurrent() },
                    contentPadding = PaddingValues(horizontal = 1.dp, vertical = 0.dp)) {
                    Text("↻", fontSize = 20.sp)
                }
                TextButton(onClick = onToggleTools,
                    contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp)) {
                    Text("Change CR", fontSize = 11.sp)
                }
            }
        }
    }

    private fun chooseResultsTab(tab: ResultsTab) {
        selectedTab = tab
        UiDiagnosticHistory.visit(this@MainActivity, tab.name, bundle)
    }

    @Composable
    private fun NativeTabs() {
        var more by remember { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            listOf(ResultsTab.OVERVIEW to "Summary", ResultsTab.LABS to "Labs",
                ResultsTab.MICROBIOLOGY to "Cultures", ResultsTab.PDFS to "PDFs")
                .forEach { (tab, label) ->
                    TextButton(onClick = { chooseResultsTab(tab) },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 1.dp)) {
                        Text(label, maxLines = 1, fontSize = 12.sp,
                            fontWeight = if (selectedTab == tab) FontWeight.Bold else FontWeight.Normal)
                    }
                }
            Box {
                TextButton(onClick = { more = true },
                    contentPadding = PaddingValues(horizontal = 4.dp)) { Text("More", fontSize = 11.sp) }
                DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                    listOf(ResultsTab.ALL, ResultsTab.RECENT, ResultsTab.TRENDS, ResultsTab.ID)
                        .forEach { tab ->
                            DropdownMenuItem(text = { Text(tabLabel(tab)) }, onClick = {
                                more = false
                                chooseResultsTab(tab)
                            })
                        }
                }
            }
        }
        HorizontalDivider()
    }

    private fun catalogueLabel(): String = when (catalogueState) {
        "loading" -> "Report list loading…"
        "mismatch" -> "Report-list identity disagrees · withheld"
        "unavailable" -> "REST report list unavailable"
        "ready" -> "${catalogue?.candidates.orEmpty().size} selectable reports · PDF identity checked on open"
        else -> "Refresh to load the report list"
    }

    @Composable
    private fun PdfFirstScreen(current: ClinicalBundle?, scroll: LazyListState) {
        val cr = current?.patient?.crNo ?: activeCr
        val request = activeRequestId
        var backup by remember(cr) { mutableStateOf(false) }
        var query by remember(cr) { mutableStateOf("") }
        if (backup && current != null) {
            Column(Modifier.fillMaxSize()) {
                TextButton(onClick = { backup = false }) { Text("Back to REST report list") }
                Box(Modifier.weight(1f)) {
                    AllResultsScreen(current, scroll, startInPdfs = true)
                }
            }
            return
        }
        val reports = catalogue?.candidates.takeIf { activeCr == cr }
        val filtered = remember(reports, query) {
            reports.orEmpty().filter {
                query.isBlank() || "${it.title} ${it.date}".contains(query, ignoreCase = true)
            }
        }
        LazyColumn(state = scroll, modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
            item {
                if (current != null) TextButton(onClick = { backup = true }) {
                    Text("Portal report index / PDFs")
                }
                Text(catalogueLabel(), fontSize = 12.sp)
                if (catalogueState == "unavailable" && activeCr == cr) {
                    TextButton(onClick = { startCatalogue(cr, request) }) { Text("Retry report list") }
                }
                if (!reports.isNullOrEmpty()) {
                    OutlinedTextField(value = query, onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("Find a report") })
                }
                if (!reports.isNullOrEmpty() && filtered.isEmpty()) Text("No matching reports.")
            }
            items(filtered, key = { it.requisition }) { report ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(report.title, fontWeight = FontWeight.Medium)
                        Text(listOf(report.date, report.requisition).filter(String::isNotBlank)
                            .joinToString(" · "), fontSize = 11.sp)
                    }
                    TextButton(onClick = {
                        if ((bundle?.patient?.crNo ?: crInput) == cr && activeCr == cr &&
                            request.isNotBlank() && request == activeRequestId) {
                            startActivity(Intent(this@MainActivity, ReportActivity::class.java)
                                .putExtra(ReportActivity.EXTRA_EXPECTED_CR, cr)
                                .putExtra(ReportActivity.EXTRA_REST_REQUISITION, report.requisition))
                        }
                    }) { Text("Open PDF") }
                }
                HorizontalDivider()
            }
        }
    }

    @Composable
    private fun RecentScreen(current: ClinicalBundle, scroll: LazyListState) {
        // No PDF-to-result matching. Device-local seven-day selection.
        val today = LocalDate.now()
        var filter by remember(current.patient.crNo) { mutableStateOf("All") }
        var expandedKey by remember(current.patient.crNo) { mutableStateOf("") }
        val recent = remember(current.results, current.reports, today, reportTitleEpoch) {
            val group = current.results.groupBy {
                Triple(it.test, it.date, it.labNumber + "|" + it.sampleNumber + "|" + it.reportStage)
            }
            val covered = mutableSetOf<String>()
            val structured = group.mapNotNull { (identity, rows) ->
                val (date, type) = RecentReportDates.dateFor(rows)
                if (!RecentReportDates.isLastWeek(date, today)) null
                else {
                    val exact: ReportRef? = null // no automatic result-to-PDF linking
                    if (exact != null) covered.add(exact.url)
                    RecentEntry(
                        key = "structured|" + identity.toString(),
                        title = identity.first.ifBlank { "Unlabelled investigation" },
                        date = date!!,
                        dateLabel = type,
                        report = exact,
                        rows = rows
                    )
                }
            }
            val inventory = current.reports.mapNotNull { report ->
                val (date, type) = RecentReportDates.dateFor(report)
                if (!RecentReportDates.isLastWeek(date, today) ||
                    report.url in covered) null
                else RecentEntry(
                    key = "source|" + report.id + "|" + report.url,
                    title = ReportTitleCache.get(report.url) ?: report.title,
                    date = date!!,
                    dateLabel = type,
                    report = report
                )
            }
            (structured + inventory).sortedWith(
                compareByDescending<RecentEntry> { it.date }
                    .thenBy { it.title }
            )
        }
        val shown = remember(recent, filter) {
            recent.filter {
                when(filter) {
                    "Source PDFs" -> it.rows.isEmpty()
                    "Results" -> it.rows.isNotEmpty()
                    "Microbiology" ->
                        ResultSections.of(it.title) == ResultSection.MICROBIOLOGY
                    else -> true
                }
            }
        }
        LazyColumn(state = scroll, modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Text("Reports · last 7 days", fontWeight = FontWeight.Bold,
                    fontSize = 18.sp, color = Color(0xFF102A43))
                Text(today.minusDays(6).toString() + " to " + today.toString() +
                    " (device-local dates, inclusive)",
                    fontSize = 11.sp, color = Color(0xFF66788A))
                Text("Based on lab reported date when supplied; otherwise the " +
                    "source-index/result date is explicitly labelled. " +
                    "Opening or fetching an older report does not make it recent.",
                    fontSize = 10.sp, color = Color(0xFF66788A))
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    listOf("All", "Source PDFs", "Results", "Microbiology").forEach { name ->
                        FilterChip(selected = filter == name,
                            onClick = { filter = name },
                            label = { Text(name, fontSize = 11.sp) })
                    }
                }
                Text(shown.size.toString() + " entries · " +
                    recent.count { it.rows.isNotEmpty() } + " structured groups · " +
                    recent.count { it.rows.isEmpty() } + " additional source-index entries",
                    fontSize = 11.sp, color = Color(0xFF486581))
            }
            if (shown.isEmpty()) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                        Text("No investigations dated within the last seven calendar days " +
                            "match this filter. Older reports remain available in Reports " +
                            "and All results.",
                            modifier = Modifier.padding(14.dp),
                            color = Color(0xFF66788A), fontSize = 13.sp)
                    }
                }
            }
            items(shown, key = { it.key }) { entry ->
                val expanded = expandedKey == entry.key
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.fillMaxWidth().padding(11.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().clickable {
                                expandedKey = if (expanded) "" else entry.key
                            }) {
                            Column(Modifier.weight(1f)) {
                                Text(entry.title, fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp, color = Color(0xFF102A43))
                                Text(entry.dateLabel + ": " + LabPanelMatrix.displayDate(entry.date.toString()) +
                                    " · " + if (entry.rows.isNotEmpty())
                                        "Structured result" else "Source report index",
                                    fontSize = 10.sp, color = Color(0xFF66788A))
                            }
                            Text(if (expanded) "Collapse ↑" else "Expand ↓",
                                fontSize = 11.sp, color = Color(0xFF0B5CAB))
                        }
                        if (expanded) {
                            if (entry.rows.isNotEmpty()) {
                                val display = ClinicalReportRenderer.preferredRows(entry.rows)
                                if (display.isEmpty()) Text(
                                    "Only unclassified or technical source fields; verify original PDF.",
                                    fontSize = 11.sp, color = Color(0xFF875B22))
                                display.forEach { row ->
                                    Text(row.parameter.ifBlank { "Result" },
                                        fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                    Text(row.valueText +
                                        if (row.unit.isNotBlank()) " " + row.unit else "",
                                        fontSize = 12.sp)
                                }
                            } else Text("Report-index entry; open the source PDF to " +
                                "read its complete signed content.", fontSize = 11.sp)
                            entry.report?.let { source ->
                                if (source.url.isNotBlank()) {
                                    TextButton(onClick = { openReport(source.url) }) {
                                        Text("Open source PDF", fontSize = 12.sp)
                                    }
                                }
                            }
                            if (entry.report == null) {
                                TextButton(onClick = { browseSourceReports(entry.title) }) {
                                    Text("Browse NIMS source index", fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun OverviewScreen(current: ClinicalBundle, scroll: LazyListState) {
        val eligible = remember(current.results) {
            current.results.filter { ClinicalResultRules.isTrendEligible(it) }
        }
        val wanted = listOf(
            "Hemoglobin" to listOf("hemoglobin", "haemoglobin", "hemoglobinresult", "hb"),
            "WBC / TLC" to listOf("wbc", "tlc", "totalleukocytecount"),
            "Platelets" to listOf("platelet", "plateletcount"),
            "Creatinine" to listOf("creatinine", "serumcreatinine"),
            "CRP" to listOf("crp", "creactiveprotein"),
            "Procalcitonin" to listOf("procalcitonin", "pct"),
            "Sodium" to listOf("sodium", "serumsodium"),
            "Potassium" to listOf("potassium", "serumpotassium")
        )
        val latestCards = remember(eligible) {
            wanted.mapNotNull { (label, aliases) ->
                eligible.filter { row ->
                    val key = normalizeKey(row.parameter)
                    aliases.any { alias -> key == alias }
                }.maxByOrNull { BulkParser.dateKey(it.date) }?.let { label to it }
            }
        }
        val cultures = remember(current.results) {
            current.results.filter { isMicro(it) }.groupBy { it.test to it.date }
                .toList().sortedByDescending { BulkParser.dateKey(it.first.second) }
        }
        val positives = remember(cultures) {
            cultures.filter { CultureReview.status(it.second) == CultureStatus.POSITIVE }
        }
        val latestDate = remember(current.results) {
            current.results.maxByOrNull { BulkParser.dateKey(it.date) }?.date.orEmpty()
        }
        val recentLab = remember(eligible) {
            eligible.sortedByDescending { BulkParser.dateKey(it.date) }
                .distinctBy { normalizeKey(it.parameter) + "|" + it.unit }.take(12)
        }
        val flagged = remember(eligible) {
            eligible.filter { row ->
                val flag = row.abnormal.lowercase()
                flag == "h" || flag == "l" || "high" in flag ||
                    "low" in flag || "critical" in flag
            }.sortedByDescending { BulkParser.dateKey(it.date) }
                .distinctBy { normalizeKey(it.parameter) }.take(6)
        }
        LazyColumn(state = scroll,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 10.dp, top = 10.dp, end = 30.dp, bottom = 15.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            item {
                Text("Clinical review", fontWeight = FontWeight.Bold,
                    fontSize = 17.sp, color = Color(0xFF102A43))
                Text("Latest structured result: " + latestDate +
                    " · " + current.results.size + " source fields · " +
                    current.reports.size + " report-index entries",
                    fontSize = 11.sp, color = Color(0xFF66788A))
                Text("Original signed PDFs are accessible through All results.",
                    fontSize = 10.sp, color = Color(0xFF829AB1))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(modifier = Modifier.weight(1f),
                        onClick = {
                            allResultsSourceFilter = "Microbiology"
                            selectedTab = ResultsTab.ALL
                        }) {
                        Text("Positive cultures (" + positives.size + ")", fontSize = 11.sp)
                    }
                    OutlinedButton(modifier = Modifier.weight(1f),
                        onClick = { allResultsSourceFilter = "Labs"; selectedTab = ResultsTab.ALL }) {
                        Text("Lab timeline", fontSize = 11.sp)
                    }
                }
            }
            if (flagged.isNotEmpty()) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                        Column(Modifier.padding(10.dp)) {
                            Text("Reported abnormal flags · latest per parameter",
                                fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text("Flags are shown only when supplied by NIMS; absent flags are not interpreted.",
                                fontSize = 10.sp, color = Color(0xFF66788A))
                            flagged.forEach { row ->
                                Row(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                                    Text(row.parameter, modifier = Modifier.weight(1f),
                                        fontSize = 12.sp, maxLines = 1)
                                    Text(row.valueText + " " + row.unit + " · " +
                                        LabPanelMatrix.displayDate(row.date),
                                        fontSize = 11.sp, color = abnormalColor(row.abnormal))
                                }
                            }
                        }
                    }
                }
            }
            item {
                Text("Key investigations", fontWeight = FontWeight.Bold, fontSize = 14.sp)
            }
            if (latestCards.isEmpty()) {
                item {
                    Text("No verified quantitative key results. Open Labs for the full laboratory inventory.",
                        fontSize = 12.sp, color = Color(0xFF66788A))
                }
            } else {
                items(latestCards.chunked(2)) { pair ->
                    Row(modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        pair.forEach { (label, row) ->
                            MetricCard(label, row, modifier = Modifier.weight(1f))
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
            if (positives.isNotEmpty()) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                        Column(Modifier.padding(10.dp)) {
                            Text("Recent positive culture reports",
                                fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            positives.take(4).forEach { (key, rows) ->
                                val result = rows.firstOrNull { it.parameter.equals("Result", true) }
                                    ?: rows.first()
                                TextButton(onClick = {
                                    allResultsSourceFilter = "Microbiology"
                                    selectedTab = ResultsTab.ALL
                                }) {
                                    Text(key.first + " · " + key.second + ": " +
                                        result.valueText.take(75),
                                        maxLines = 2, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
            item {
                Text("Latest clinical measurements", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                if (recentLab.isEmpty()) {
                    Text("No numeric clinical measurements identified.",
                        fontSize = 12.sp, color = Color(0xFF66788A))
                }
            }
            items(recentLab, key = { it.id }) { row -> ResultRow(row) }
            item {
                OutlinedButton(onClick = { selectedTab = ResultsTab.ALL },
                    modifier = Modifier.fillMaxWidth()) {
                    Text("Explore all results and reports")
                }
            }
        }
    }

    @Composable
    private fun MetricCard(label: String, row: LabResult, modifier: Modifier = Modifier) {
        Card(modifier = modifier, colors = CardDefaults.cardColors(containerColor = Color.White)) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(label, fontSize = 12.sp, color = Color(0xFF66788A))
                Text(
                    row.valueText + if (row.unit.isNotBlank()) " ${row.unit}" else "",
                    fontWeight = FontWeight.Bold,
                    fontSize = 20.sp,
                    color = abnormalColor(row.abnormal),
                    maxLines = 1
                )
                Text(LabPanelMatrix.displayDate(row.date),
                    fontSize = 11.sp, color = Color(0xFF829AB1))
            }
        }
    }


    @Composable
    private fun ClinicalNarrativeCard(test: String, rows: List<LabResult>,
                                      layout: ClinicalLayout, patientCr: String,
                                      inventory: List<ReportRef>) {
        val byDate = remember(rows) {
            rows.groupBy { it.date }.toList()
                .sortedByDescending { BulkParser.dateKey(it.first) }
        }
        var showAll by remember(patientCr, test) { mutableStateOf(false) }
        val datesToShow = if (showAll) byDate else byDate.take(4)
        Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
            Column(Modifier.fillMaxWidth().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(test, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                    color = Color(0xFF102A43))
                Text(
                    when (layout) {
                        ClinicalLayout.NARRATIVE -> "Narrative report"
                        ClinicalLayout.QUALITATIVE -> "Qualitative result"
                        ClinicalLayout.SOURCE_CODED -> "Coded source report · interpretation requires verification"
                        else -> "Clinical results"
                    } + " · " + byDate.size + " result dates",
                    fontSize = 10.sp, color = Color(0xFF66788A)
                )
                if (layout == ClinicalLayout.SOURCE_CODED) {
                    Text("Opaque HIS control codes are not diagnostic results. " +
                        "The signed source report is authoritative.",
                        fontSize = 11.sp, color = Color(0xFF875B22))
                    if (Regex("""(?i)blood\s*group|antibody\s*screen""").containsMatchIn(test)) {
                        // Only display a conclusion extracted from the actual
                        // CR-matched PDF. It is a source-document summary,
                        // NOT a value assigned to an unlinked bulk result date.
                        val verifiedGroups = inventory.mapNotNull { report ->
                            val header = ReportTitleCache.header(report.url)
                            if (header?.crNo != patientCr) null
                            else PdfClinicalSummaries.bloodGrouping(
                                ReportTitleCache.extracted(report.url).orEmpty()
                            )?.let { report to it }
                        }.distinctBy { it.first.url }
                        if (verifiedGroups.isNotEmpty()) {
                            Text("Blood group conclusions from opened, CR-checked source PDFs",
                                fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF102A43))
                            verifiedGroups.take(5).forEach { (report, group) ->
                                Text("ABO/Rh: " + group.group +
                                    if (group.antibodyScreen.isNotBlank())
                                        " · Antibody screen: " + group.antibodyScreen else "",
                                    fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                TextButton(onClick = { openReport(report.url) }) {
                                    Text("Verify source PDF · " +
                                        report.date.ifBlank { "date not supplied" })
                                }
                            }
                            Text("Verify against the original signed report before transfusion.",
                                fontSize = 10.sp, color = Color(0xFF875B22))
                        } else {
                            Text("Open the blood-bank source PDF to read the signed ABO/Rh " +
                                "conclusion; only CR-matched extracted text is displayed here.",
                                fontSize = 10.sp, color = Color(0xFF66788A))
                        }
                    }
                }
                datesToShow.forEach { (date, dateRows) ->
                    var showFullText by remember(patientCr, test, date) {
                        mutableStateOf(false)
                    }
                    var showSources by remember(patientCr, test, date) {
                        mutableStateOf(false)
                    }
                    val sourceLinks = ReportCandidates(null, emptyList())
                    HorizontalDivider()
                    Text("Result date: " + date, fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold, color = Color(0xFF486581))
                    val clinical = ClinicalReportRenderer.preferredRows(dateRows)
                    val shown = if (layout == ClinicalLayout.NARRATIVE &&
                        clinical.any { it.valueText.length > 180 }) {
                        // Unstructured HIS reports duplicate the beginning of a
                        // narrative in "Result" and the full text in "textarea".
                        val longest = clinical.maxByOrNull { it.valueText.length }
                        clinical.filter { item ->
                            item == longest || (item.parameter != "textarea" &&
                                !item.parameter.equals("Result", true) &&
                                item.valueText.length > 3 &&
                                !(longest?.valueText?.contains(item.valueText) ?: false))
                        }
                    } else clinical
                    if (shown.isEmpty()) {
                        Text("No interpretable clinical fields in the structured feed.",
                            fontSize = 11.sp, color = Color(0xFF66788A))
                    }
                    if (ClinicalPresentation.isCulture(test) &&
                        shown.any {
                            it.valueText.contains("TREATMENT:", ignoreCase = true) ||
                            it.valueText.contains("TREATMENT :", ignoreCase = true)
                        }) {
                        Text("Source report contains generic treatment commentary, " +
                            "not a patient-specific recommendation from this app.",
                            fontSize = 10.sp, color = Color(0xFF875B22))
                    }
                    val hasLongText = shown.any { it.valueText.length > 280 }
                    if (hasLongText) {
                        TextButton(onClick = { showFullText = !showFullText }) {
                            Text(if (showFullText) "Collapse report" else "Read full report")
                        }
                    }
                    shown.forEach { result ->
                        if (result.parameter.isNotBlank() &&
                            !result.parameter.equals("Result", true) &&
                            !result.parameter.equals("textarea", true)) {
                            Text(result.parameter, fontSize = 11.sp,
                                color = Color(0xFF486581), fontWeight = FontWeight.Medium)
                        }
                        val sections = if (layout == ClinicalLayout.NARRATIVE)
                            ClinicalReportRenderer.sourceSections(result.valueText)
                        else listOf(SourceSection("", result.valueText))
                        sections.forEach { section ->
                            if (section.heading.isNotBlank() &&
                                section.heading !in listOf("Source result", "Source details")) {
                                Text(section.heading, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                                    color = Color(0xFF102A43))
                            }
                            Text(section.content, fontSize = 12.sp,
                                color = Color(0xFF243B53),
                                maxLines = if (showFullText || !hasLongText) Int.MAX_VALUE else 5,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        }
                        result.unit.takeIf(String::isNotBlank)?.let {
                            Text("Units: " + it, fontSize = 10.sp,
                                color = Color(0xFF66788A))
                        }
                    }
                    if (hasLongText && showFullText) {
                        TextButton(onClick = { showFullText = false }) {
                            Text("Collapse report")
                        }
                    }
                    if (sourceLinks.verified != null) {
                        TextButton(onClick = {
                            openReport(sourceLinks.verified.url)
                        }) { Text("Open uniquely matched source PDF") }
                    } else if (sourceLinks.candidates.isNotEmpty()) {
                        TextButton(onClick = { showSources = true }) {
                            Text("Review " + sourceLinks.candidates.size + " related PDFs (unverified)")
                        }
                    } else if (inventory.isNotEmpty()) {
                        TextButton(onClick = {
                            browseSourceReports(test)
                        }) { Text("Browse source reports · no verified PDF match") }
                    }
                    if (showSources) {
                        AlertDialog(
                            onDismissRequest = { showSources = false },
                            title = { Text("Find matching source report") },
                            text = {
                                Column {
                                    Text("Select using the laboratory accession. Date/title alone do not verify the specimen.",
                                        color = Color(0xFF875B22), fontSize = 11.sp)
                                    LazyColumn(Modifier.heightIn(max = 380.dp)) {
                                        items(sourceLinks.candidates, key = { it.url }) { report ->
                                            TextButton(onClick = {
                                                showSources = false
                                                openReport(report.url)
                                            }) {
                                                Text(report.title + " · " + report.date +
                                                    if (report.labNumber.isNotBlank())
                                                        " · " + report.labNumber else "",
                                                    fontSize = 11.sp)
                                            }
                                            HorizontalDivider()
                                        }
                                    }
                                }
                            },
                            confirmButton = {
                                TextButton(onClick = {
                                    showSources = false
                                    reportQueryPrefill = ""

                    selectedTab = ResultsTab.ALL
                                }) { Text("All reports") }
                            },
                            dismissButton = {
                                TextButton(onClick = { showSources = false }) { Text("Close") }
                            }
                        )
                    }
                }
                if (byDate.size > 4) {
                    TextButton(onClick = { showAll = !showAll }) {
                        Text(if (showAll) "Show latest four dates"
                        else "Show all " + byDate.size + " dates")
                    }
                }
            }
        }
    }

    @Composable
    private fun IdFocusScreen(current: ClinicalBundle, scroll: LazyListState) {
        // Build the ID index once per new immutable source snapshot.
        val markerRows = remember(current.results) {
            IdFocusIndex.series(current.results)
        }
        val cultures = remember(current.results) {
            IdFocusIndex.cultureEpisodes(current.results)
        }
        val positiveCount = remember(cultures) {
            cultures.count { CultureReview.status(it.rows) == CultureStatus.POSITIVE }
        }
        val microPdfs = remember(current.reports) {
            current.reports.count { report ->
                !report.sourceTag.startsWith("nims_rest_reportList") &&
                    report.url.isNotBlank() &&
                    (ClinicalReportRenderer.isMicrobiologyInvestigation(report.title) ||
                        report.department.contains("microbiology",true))
            }
        }
        var positivesOnly by remember(current.patient.crNo) { mutableStateOf(false) }
        var allCultures by remember(current.patient.crNo) { mutableStateOf(false) }
        val selectedCultures = remember(cultures,positivesOnly) {
            if (positivesOnly) cultures.filter {
                CultureReview.status(it.rows) == CultureStatus.POSITIVE
            } else cultures
        }
        val shownCultures = if (allCultures) selectedCultures else selectedCultures.take(8)
        // Shared date columns are less expensive and easier to compare than six
        // independent full-length result cards; missing values remain visible.
        val markerDates = remember(markerRows) {
            markerRows.flatMap { it.second }
                .mapNotNull { RecentReportDates.parse(it.date) }
                .distinct().sortedDescending().map { it.toString() }
        }
        var markerPage by remember(current.patient.crNo) { mutableStateOf(0) }
        var markerSource by remember(current.patient.crNo) {
            mutableStateOf<List<LabResult>>(emptyList())
        }
        val visibleMarkerDates = markerDates.drop(markerPage * 2).take(2)
        LazyColumn(state = scroll, modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 12.dp, end = 20.dp, top = 10.dp,
                bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)) {
            item {
                Text("Infectious diseases · clinical overview", fontSize = 17.sp,
                    fontWeight = FontWeight.Bold, color = Color(0xFF102A43))
                Text("${markerRows.count { it.second.isNotEmpty() }} of 6 marker groups " +
                    "found · ${cultures.size} culture episodes · $positiveCount positive " +
                    "· $microPdfs microbiology PDF references",
                    fontSize = 11.sp, color = Color(0xFF486581))
            }
            item {
                Text("Inflammatory markers and counts", fontWeight = FontWeight.Bold,
                    fontSize = 14.sp, color = Color(0xFF102A43))
            }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.fillMaxWidth().padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            Text("Biomarker trends · source dates", fontSize = 12.sp,
                                fontWeight = FontWeight.Bold)
                            Text("${markerDates.size} dates", fontSize = 10.sp,
                                color = Color(0xFF66788A))
                        }
                        Row(Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            Text("DD-MM-YYYY · newest first", fontSize = 10.sp,
                                color = Color(0xFF66788A))
                            Row {
                                TextButton(enabled = markerPage > 0,
                                    onClick = { markerPage-- }) {
                                    Text("Newer", fontSize = 10.sp)
                                }
                                TextButton(
                                    enabled = (markerPage + 1) * 2 < markerDates.size,
                                    onClick = { markerPage++ }) {
                                    Text("Older", fontSize = 10.sp)
                                }
                            }
                        }
                        if (markerDates.isEmpty()) {
                            Text("No dated numeric biomarker values were retrieved.",
                                fontSize = 11.sp, color = Color(0xFF66788A))
                        } else {
                            Row(Modifier.fillMaxWidth()) {
                                Column(Modifier.width(105.dp)) {
                                    Text("Marker", fontSize = 10.sp, fontWeight = FontWeight.Bold,
                                        modifier = Modifier.height(32.dp))
                                    markerRows.forEach { (name, _) ->
                                        Box(Modifier.height(43.dp).fillMaxWidth(),
                                            contentAlignment = Alignment.CenterStart) {
                                            Text(name, fontSize = 11.sp, maxLines = 2)
                                        }
                                    }
                                }
                                Row(Modifier.weight(1f)
                                    .horizontalScroll(rememberScrollState())) {
                                    visibleMarkerDates.forEach { date ->
                                        Column(Modifier.width(114.dp)) {
                                            Text(LabPanelMatrix.displayDate(date),
                                                fontSize = 10.sp, fontWeight = FontWeight.Bold,
                                                modifier = Modifier.height(32.dp))
                                            markerRows.forEach { (_, rows) ->
                                                val cell = rows.filter {
                                                    LabPanelMatrix.canonicalDate(it.date) == date
                                                }
                                                Box(Modifier.fillMaxWidth().height(43.dp)
                                                    .clickable(enabled = cell.isNotEmpty()) {
                                                        markerSource = cell
                                                    }, contentAlignment = Alignment.CenterStart) {
                                                    Text(when {
                                                        cell.isEmpty() -> "—"
                                                        cell.size > 1 -> "${cell.size} values"
                                                        else -> cell.first().valueText +
                                                            (if (cell.first().unit.isBlank()) ""
                                                            else " " + cell.first().unit)
                                                    }, fontSize = 11.sp, maxLines = 2,
                                                        color = if (cell.size == 1)
                                                            abnormalColor(cell.first().abnormal)
                                                        else Color(0xFF486581))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        val undated = markerRows.sumOf { (_, rows) ->
                            rows.count { RecentReportDates.parse(it.date) == null }
                        }
                        if (undated > 0) Text(
                            "${undated} biomarker observations have unrecognized dates; review All Results.",
                            fontSize = 10.sp, color = Color(0xFF875B22))
                        if (markerSource.isNotEmpty()) {
                            HorizontalDivider()
                            markerSource.forEach { obs ->
                                Text(obs.parameter + " · " +
                                    LabPanelMatrix.displayDate(obs.date) + ": " +
                                    obs.valueText +
                                    (if (obs.unit.isBlank()) "" else " " + obs.unit),
                                    fontSize = 11.sp)
                                if (obs.refRange.isNotBlank())
                                    Text("Reference: " + obs.refRange, fontSize = 10.sp)
                                if (obs.labNumber.isNotBlank())
                                    Text("Lab/study: " + obs.labNumber, fontSize = 10.sp)
                            }
                            val pdfChoices = remember(markerSource, current.reports) {
                                SourceMetadataReview.candidates(markerSource, current.reports)
                                    .filter { it.url.isNotBlank() }.distinctBy { it.url }
                            }
                            when (pdfChoices.size) {
                                1 -> TextButton(onClick = {
                                    openReport(pdfChoices.single().url)
                                }) {
                                    Text("Open candidate PDF · verify accession",
                                        fontSize = 11.sp)
                                }
                                0 -> Text("Original PDF not linked for this marker.",
                                    fontSize = 10.sp, color = Color(0xFF66788A))
                                else -> {
                                    Text("${pdfChoices.size} possible PDFs · verify specimen",
                                        fontSize = 10.sp, color = Color(0xFF875B22))
                                    pdfChoices.take(5).forEach { pdf ->
                                        TextButton(onClick = { openReport(pdf.url) }) {
                                            Text(LabPanelMatrix.displayDate(pdf.date) + " · " +
                                                pdf.title + if (pdf.labNumber.isBlank()) ""
                                                else " · " + pdf.labNumber, fontSize = 11.sp)
                                        }
                                    }
                                }
                            }
                            TextButton(onClick = { markerSource = emptyList() }) {
                                Text("Close details", fontSize = 11.sp)
                            }
                        }
                    }
                }
            }
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Culture chronology", fontWeight = FontWeight.Bold,
                        fontSize = 14.sp, color = Color(0xFF102A43))
                    TextButton(onClick = { positivesOnly = !positivesOnly; allCultures = false }) {
                        Text(if (positivesOnly) "All cultures" else "Positive only",
                            fontSize = 11.sp)
                    }
                }
                if (selectedCultures.isEmpty()) Text(
                    if (positivesOnly) "No positive episodes identified in fetched source data."
                    else "No structured culture findings were retrieved.",
                    fontSize = 11.sp, color = Color(0xFF66788A))
            }
            items(shownCultures, key = { it.key }) { episode ->
                // Reconcile only visible culture episodes. All source PDF
                // choices remain unverified until their accession is checked.
                val candidatePdfs = remember(episode.key, current.reports) {
                    SourceMetadataReview.candidates(episode.rows, current.reports)
                        .filter { it.url.isNotBlank() }.distinctBy { it.url }
                }
                var showPdfChoices by remember(episode.key) {
                    mutableStateOf(false)
                }
                var expandCulture by remember(episode.key) {
                    mutableStateOf(false)
                }
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.fillMaxWidth().padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(episode.label, fontWeight = FontWeight.Medium,
                            fontSize = 12.sp, color = Color(0xFF102A43))
                        Text("Result date: " + LabPanelMatrix.displayDate(episode.date) +
                            " · " + CultureReview.status(episode.rows).name,
                            fontSize = 11.sp, color = Color(0xFF486581))
                        if (episode.rows.firstOrNull()?.reportStage?.isNotBlank() == true)
                            Text("Stage: " + episode.rows.first().reportStage,
                                fontSize = 10.sp, color = Color(0xFF486581))
                        // This is source-index context only. It is not copied
                        // into the structured culture event.
                        if (candidatePdfs.size == 1) {
                            val source = candidatePdfs.single()
                            val evidence = listOfNotNull(
                                source.labNumber.takeIf { it.isNotBlank() }
                                    ?.let { "Lab " + it },
                                source.sampleNumber.takeIf { it.isNotBlank() }
                                    ?.let { "Sample " + it },
                                source.collectionDateTime.takeIf { it.isNotBlank() }
                                    ?.let {
                                        "Collected " + LabPanelMatrix.displayDateTime(it)
                                    },
                                source.reportedDate.takeIf { it.isNotBlank() }
                                    ?.let {
                                        "Report " + LabPanelMatrix.displayDateTime(it)
                                    }
                            )
                            if (evidence.isNotEmpty()) Text(
                                "Possible source · " + evidence.joinToString(" · "),
                                fontSize = 10.sp, color = Color(0xFF486581),
                                maxLines = 3)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { expandCulture=!expandCulture }) {
                                Text(if(expandCulture) "Close details" else "Full culture",
                                    fontSize=11.sp)
                            }
                            if (candidatePdfs.size == 1) {
                                TextButton(onClick = { openReport(candidatePdfs[0].url) }) {
                                    Text("Open PDF · verify", fontSize = 11.sp)
                                }
                            } else if (candidatePdfs.size > 1) {
                                TextButton(onClick = { showPdfChoices = !showPdfChoices }) {
                                    Text("PDFs (${candidatePdfs.size})", fontSize = 11.sp)
                                }
                            }
                        }
                        if(expandCulture) {
                            val informative=ClinicalReportRenderer.preferredRows(episode.rows)
                            informative.forEach { result ->
                                if(result.parameter.isNotBlank() &&
                                    !result.parameter.equals("Result",true)) Text(
                                    result.parameter,fontSize=11.sp,
                                    fontWeight=FontWeight.SemiBold,
                                    color=Color(0xFF486581))
                                Text(ClinicalChronology.clinicalText(result.valueText),
                                    fontSize=12.sp,color=Color(0xFF102A43))
                            }
                        }
                        if (showPdfChoices) {
                            Text("Candidate reports · specimen identity unverified",
                                fontSize = 10.sp, color = Color(0xFF875B22))
                            candidatePdfs.take(8).forEach { report ->
                                TextButton(onClick = { openReport(report.url) }) {
                                    Text(report.title + " · " +
                                        LabPanelMatrix.displayDate(report.date) +
                                        if (report.labNumber.isBlank()) ""
                                        else " · " + report.labNumber, fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            }
            if (selectedCultures.size > 8) item {
                TextButton(onClick = { allCultures = !allCultures }) {
                    Text(if (allCultures) "Show latest 8"
                        else "Show all ${selectedCultures.size} culture episodes",
                        fontSize = 12.sp)
                }
            }

        }
    }

    /** Narrative/serology are clinical reports, not date-by-parameter matrices. */
    @Composable
    private fun LabReportList(
        current: ClinicalBundle, scroll: LazyListState,
        rows: List<LabResult>, kind: String, onClinical: () -> Unit
    ) {
        val visible = remember(rows,kind) {
            (if(kind == "Raw") rows else
                rows.filterNot { row ->
                    ClinicalReportRenderer.isPlaceholder(row) ||
                    ClinicalReportRenderer.isUninterpretedCode(row) ||
                    row.valueText.contains("not reported in structured",true) ||
                    row.valueText.trim() in setOf("-","—","--")
                }).groupBy { listOf(it.test,it.date,it.labNumber,it.sampleNumber) }
                .toList().sortedWith(compareByDescending<Pair<List<String>,List<LabResult>>> {
                    BulkParser.dateKey(it.first[1])
                }.thenBy { it.first[0] })
        }
        LazyColumn(state=scroll,modifier=Modifier.fillMaxSize(),
            contentPadding=PaddingValues(10.dp),
            verticalArrangement=Arrangement.spacedBy(6.dp)) {
            item {
                Row(Modifier.fillMaxWidth(),
                    horizontalArrangement=Arrangement.SpaceBetween,
                    verticalAlignment=Alignment.CenterVertically) {
                    Text(kind+" reports",fontWeight=FontWeight.Bold,
                        fontSize=15.sp,color=Color(0xFF102A43))
                    TextButton(onClick=onClinical) { Text("Clinical tables") }
                }
            }
            items(visible,key={it.first.joinToString("|")}) { (identity,source) ->
                val clinical = if(kind=="Raw") source else
                    ClinicalReportRenderer.preferredRows(source)
                val choices=remember(source,current.reports) {
                    SourceMetadataReview.candidates(source,current.reports)
                        .filter { it.url.isNotBlank() }.distinctBy { it.url }
                }
                var open by remember(identity) { mutableStateOf(false) }
                var choose by remember(identity) { mutableStateOf(false) }
                Card(colors=CardDefaults.cardColors(containerColor=Color.White)) {
                    Column(Modifier.fillMaxWidth().padding(11.dp),
                        verticalArrangement=Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(),
                            horizontalArrangement=Arrangement.SpaceBetween,
                            verticalAlignment=Alignment.CenterVertically) {
                            Text(identity[0],modifier=Modifier.weight(1f),
                                fontSize=12.sp,fontWeight=FontWeight.SemiBold,
                                maxLines=2)
                            Text(LabPanelMatrix.displayDate(identity[1]),
                                fontSize=10.sp,color=Color(0xFF66788A))
                            TextButton(onClick={open=!open}) {
                                Text(if(open) "Less" else "More",fontSize=10.sp)
                            }
                        }
                        clinical.take(if(open) clinical.size else 2).forEach { r ->
                            if(r.parameter.isNotBlank() &&
                                !r.parameter.equals("Result",true)) Text(
                                ClinicalChronology.parameterLabel(r),fontSize=10.sp,
                                color=Color(0xFF66788A))
                            Text(ClinicalChronology.clinicalText(r.valueText),
                                fontSize=12.sp,color=Color(0xFF102A43),
                                maxLines=if(open) Int.MAX_VALUE else 3)
                        }
                        if(choices.isNotEmpty()) TextButton(onClick={
                            if(choices.size==1) openReport(choices[0].url)
                            else choose=true
                        }) { Text(if(choices.size==1) "Open PDF · verify"
                            else "Choose source PDF",fontSize=11.sp) }
                    }
                }
                if(choose) AlertDialog(onDismissRequest={choose=false},
                    title={Text("Original source PDFs")},
                    text={LazyColumn(Modifier.heightIn(max=350.dp)) {
                        items(choices,key={it.url}) { report ->
                            TextButton(onClick={
                                choose=false;openReport(report.url)
                            }) { Text(report.title+" · "+LabPanelMatrix.displayDate(
                                report.date),fontSize=11.sp) }
                        }
                    }},
                    confirmButton={TextButton(onClick={choose=false}) {
                        Text("Close")
                    }})
            }
        }
    }

    @Composable
    private fun LabsScreen(current: ClinicalBundle, scroll: LazyListState) {
        var view by remember(current.patient.crNo) { mutableStateOf("Compare") }
        var dateRange by remember(current.patient.crNo) { mutableStateOf(CompactLabRows.DateRange.FOUR) }
        var datePage by remember(current.patient.crNo) { mutableStateOf(0) }
        var query by remember(current.patient.crNo) { mutableStateOf("") }
        var expanded by remember(current.patient.crNo, current.results) { mutableStateOf(-1) }
        var recentOnly by remember(current.patient.crNo) { mutableStateOf(false) }
        if (view == "Details") {
            Column(Modifier.fillMaxSize()) {
                TextButton(onClick = { view = "List" }) { Text("Back to compact labs") }
                Box(Modifier.weight(1f)) { LabMatrixScreen(current, scroll) }
            }
            return
        }
        val grouped = remember(current.results) {
            current.results.filterNot { isMicro(it) || ClinicalPresentation.isTechnical(it) }
                .groupBy { LabPanelMatrix.panel(it) }
                .toSortedMap()
                .mapValues { (panel, values) ->
                    CompactLabRows.build(values).sortedWith(compareBy<CompactLabRows.Row> {
                        LabPanelMatrix.clinicalPriority(panel, it.label)
                    }.thenBy { it.label.lowercase(java.util.Locale.ROOT) })
                }
        }
        val listRecentOnly = view == "List" && recentOnly
        val shown = remember(grouped, query, listRecentOnly) {
            val today = LocalDate.now()
            grouped.mapValues { (_, rows) -> rows.filter { row ->
                (!listRecentOnly || row.latest.any {
                    RecentReportDates.isLastWeek(CompactLabRows.explicitDate(it), today)
                }) && (query.isBlank() || row.label.contains(query, ignoreCase = true) ||
                    row.history.first().test.contains(query, ignoreCase = true))
            } }.filterValues { it.isNotEmpty() }
        }
        val comparisonDates = remember(shown) {
            shown.values.flatten().flatMap { it.byCollectionDay.keys }.distinct().sortedDescending()
        }
        val dateWindow = CompactLabRows.dateWindow(comparisonDates, dateRange, datePage)
        val datesOnPage = dateWindow.days
        LazyColumn(state = scroll, modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(value = query, onValueChange = { query = it; expanded = -1; datePage = 0 },
                        modifier = Modifier.weight(1f), singleLine = true,
                        label = { Text("Find a test") })
                    TextButton(onClick = { view = "Details" }) { Text("Details") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("List", "Compare").forEach { mode ->
                        FilterChip(selected = view == mode,
                            onClick = { view = mode; expanded = -1 }, label = { Text(mode) })
                    }
                }
                if (view == "List") Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    FilterChip(selected = !recentOnly,
                        onClick = { recentOnly = false; expanded = -1 }, label = { Text("All dates") })
                    FilterChip(selected = recentOnly,
                        onClick = { recentOnly = true; expanded = -1 }, label = { Text("Last week") })
                }
                if (shown.isEmpty()) Text("No matching lab results.")
                if (view == "Compare") {
                    Text("Compare by collection date", fontSize = 11.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        CompactLabRows.DateRange.entries.forEach { range ->
                            FilterChip(selected = dateRange == range,
                                onClick = { dateRange = range; datePage = 0; expanded = -1 },
                                label = { Text(range.label) })
                        }
                    }
                    if (datesOnPage.isEmpty()) {
                        Text("Collection dates unavailable. Open List to see reported results.", fontSize = 12.sp)
                    } else if (dateWindow.total > CompactLabRows.COMPARISON_PAGE_SIZE) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(enabled = dateWindow.page > 0,
                                onClick = { datePage = dateWindow.page - 1 }) { Text("Newer") }
                            Text("${dateWindow.start + 1}–${dateWindow.start + datesOnPage.size} of ${dateWindow.total}",
                                fontSize = 11.sp)
                            TextButton(enabled = dateWindow.start + datesOnPage.size < dateWindow.total,
                                onClick = { datePage = dateWindow.page + 1 }) { Text("Older") }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    Text("Test", Modifier.weight(1.25f), fontWeight = FontWeight.Bold)
                    if (view == "Compare") {
                        datesOnPage.forEach { date ->
                            val dayMonth = date.format(java.time.format.DateTimeFormatter.ofPattern(
                                "dd MMM", java.util.Locale.ENGLISH))
                            Text("$dayMonth\n${date.year}", Modifier.weight(1f),
                                fontWeight = FontWeight.Bold, fontSize = 11.sp)
                        }
                    } else {
                        Text("Latest", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                        Text("Prior", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                    }
                }
            }
            var index = 0
            shown.forEach { (panel, rows) ->
                item {
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
                        Text(panel.label, Modifier.fillMaxWidth().padding(vertical = 5.dp),
                            fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
                rows.forEach { row ->
                    val slot = index++
                    item {
                        val source = row.history.first()
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .clickable { expanded = if (expanded == slot) -1 else slot }
                            .padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1.25f).padding(end = 4.dp)) {
                                Text(LabPanelMatrix.shortLabel(row.label), fontWeight = FontWeight.Medium)
                                val subtitle = listOf(source.unit, source.specimenType)
                                    .filter(String::isNotBlank).joinToString(" · ")
                                if (subtitle.isNotBlank()) Text(subtitle, fontSize = 11.sp)
                            }
                            if (view == "Compare") {
                                datesOnPage.forEach { day ->
                                    val entries = row.byCollectionDay[day].orEmpty()
                                    Column(Modifier.weight(1f).padding(end = 3.dp)) {
                                        when {
                                            CompactLabRows.hasConflict(entries) ->
                                                Text("Values differ", fontSize = 11.sp,
                                                    color = MaterialTheme.colorScheme.error)
                                            entries.size > 1 -> Text("${entries.size} results", fontSize = 11.sp)
                                            entries.size == 1 ->
                                                Text(ClinicalPresentation.displayValue(entries.single()), fontSize = 12.sp)
                                            else -> Text("—")
                                        }
                                    }
                                }
                            } else {
                                Column(Modifier.weight(1f).padding(end = 4.dp)) {
                                    when {
                                        row.sourceConflict -> Text("Values differ", fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.error)
                                        row.latest.size > 1 -> Text("${row.latest.size} results", fontSize = 12.sp)
                                        row.latest.size == 1 -> CompactLabValue(row.latest.single())
                                        else -> Text("Date unavailable", fontSize = 12.sp)
                                    }
                                }
                                Column(Modifier.weight(1f)) {
                                    if (row.prior == null) Text("—") else CompactLabValue(row.prior)
                                }
                            }
                        }
                        if (expanded == slot) {
                            row.history.forEach { sample ->
                                Column(Modifier.fillMaxWidth().padding(start = 8.dp, bottom = 7.dp)) {
                                    CompactLabValue(sample)
                                    if (sample.reportStage.isNotBlank()) Text(sample.reportStage, fontSize = 11.sp)
                                    val accession = sample.accessionNumber.ifBlank { sample.sampleNumber }
                                    if (accession.isNotBlank()) Text("Specimen ID: " + accession, fontSize = 11.sp)
                                }
                            }
                            if (row.latest.size == 1) {
                                val match = remember(row.latest, current.reports) {
                                    SourceEventReconciliation.assess(row.latest, current.reports)
                                        .source?.takeIf { it.url.isNotBlank() }
                                }
                                if (match != null) TextButton(onClick = { openReport(match.url) }) {
                                    Text("Open matched source PDF")
                                }
                            }
                            TextButton(onClick = { chooseResultsTab(ResultsTab.PDFS) }) {
                                Text("Browse original reports")
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }

    @Composable
    private fun CompactLabValue(row: LabResult) {
        Text(ClinicalPresentation.displayValue(row), fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface)
        val (time, label) = when {
            row.collectionDateTime.isNotBlank() -> row.collectionDateTime to ""
            row.reportedDate.isNotBlank() -> row.reportedDate to "Reported "
            else -> row.date to "Result date "
        }
        if (time.isNotBlank()) Text(label + LabPanelMatrix.displayDateTime(time),
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    @Composable
    private fun LabMatrixScreen(current: ClinicalBundle, scroll: LazyListState) {
        var query by remember(current.patient.crNo) { mutableStateOf("") }
        var kind by remember(current.patient.crNo) { mutableStateOf("Clinical") }
        var period by remember(current.patient.crNo) { mutableStateOf("All") }
        var perPage by remember(current.patient.crNo) { mutableStateOf(2) }
        val allRows = remember(current.results) {
            current.results.filterNot { isMicro(it) }
        }
        val latest = remember(allRows) {
            allRows.mapNotNull { RecentReportDates.parse(it.date) }.maxOrNull()
        }
        val days = when(period) {
            "14D" -> 14L; "30D" -> 30L; "90D" -> 90L
            "1Y" -> 365L; else -> null
        }
        val filtered = remember(allRows,query,kind,days,latest) {
            allRows.filter { row ->
                val sourceMatches = when(kind) {
                    "Raw" -> true
                    "Serology" -> ClinicalResultRules.isSerology(row) &&
                        !ClinicalPresentation.isTechnical(row)
                    "Narrative" -> ClinicalResultRules.isNarrativeOrQualitative(row) &&
                        !ClinicalPresentation.isTechnical(row)
                    else -> !ClinicalPresentation.isTechnical(row)
                }
                val ageOk = days == null || (
                    latest != null &&
                    RecentReportDates.parse(row.date)?.let {
                        java.time.temporal.ChronoUnit.DAYS.between(it,latest) in 0 until days
                    } == true
                )
                sourceMatches && ageOk &&
                    (query.isBlank() || (
                        row.test + " " + row.parameter + " " +
                        row.valueText + " " + row.date).contains(query,ignoreCase=true))
            }
        }
        val tables = remember(filtered,kind) {
            LabPanelMatrix.build(filtered, clinical = kind == "Clinical")
        }
        if(kind != "Clinical") {
            LabReportList(current,scroll,filtered,kind,onClinical={kind="Clinical"})
            return
        }
        LazyColumn(state=scroll, modifier=Modifier.fillMaxSize(),
            contentPadding=PaddingValues(start=10.dp,end=18.dp,top=10.dp,bottom=24.dp),
            verticalArrangement=Arrangement.spacedBy(8.dp)) {
            item {
                Row(modifier=Modifier.fillMaxWidth(),
                    horizontalArrangement=Arrangement.SpaceBetween,
                    verticalAlignment=Alignment.CenterVertically) {
                    Text("Lab trends · result dates", fontWeight=FontWeight.Bold,
                        fontSize=14.sp)
                    OutlinedButton(onClick={exportClinicalLabs(current)}) {
                        Text("Export PDF",fontSize=11.sp)
                    }
                }
                if (kind == "Clinical") Text(
                    "Renal / LFT / Electrolytes · Hb / TLC / DLC / Platelets / ESR / Smear",
                    fontSize=10.sp,color=Color(0xFF486581),maxLines=2)
                OutlinedTextField(value=query,onValueChange={ query=it },
                    modifier=Modifier.fillMaxWidth(),singleLine=true,
                    placeholder={ Text("Search test, parameter, result or date") })
                Row(modifier=Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                    listOf("Clinical","Serology","Narrative","Raw").forEach { mode ->
                        FilterChip(selected=kind==mode,onClick={kind=mode},
                            label={Text(mode,fontSize=11.sp)})
                    }
                }
                Row(modifier=Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                    listOf("14D","30D","90D","1Y","All").forEach { span ->
                        FilterChip(selected=period==span,onClick={period=span},
                            label={Text(span,fontSize=11.sp)})
                    }
                }
                Row(verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text("Date columns:",fontSize=11.sp,color=Color(0xFF66788A))
                    listOf(2,4).forEach { count ->
                        FilterChip(selected=perPage==count,onClick={perPage=count},
                            label={Text(count.toString(),fontSize=11.sp)})
                    }
                }

            }
            if(tables.isEmpty()) item {
                Text("No matching source values. Try All dates or Raw.",
                    fontSize=12.sp,color=Color(0xFF66788A))
            }
            items(tables,key={it.panel.name}) { table ->
                var page by remember(current.patient.crNo,table.panel,perPage,period,kind,query) {
                    mutableStateOf(0)
                }
                var showAllParameters by remember(current.patient.crNo,table.panel) {
                    mutableStateOf(false)
                }
                var chosen by remember(current.patient.crNo,table.panel) {
                    mutableStateOf<List<LabResult>>(emptyList())
                }
                val first=page*perPage
                val dates=table.dates.drop(first).take(perPage)
                // Hide rows blank across both displayed dates. Keep all dates
                // reachable with Older/Newer and all raw fields in Raw/Results.
                val parametersOnPage=if (kind == "Clinical" && dates.isNotEmpty())
                    table.parameters.filter { param ->
                        dates.any { !param.byDate[it].isNullOrEmpty() }
                    } else table.parameters
                val parameterRows=if(showAllParameters) parametersOnPage
                    else parametersOnPage.take(20)
                Card(colors=CardDefaults.cardColors(containerColor=Color.White)) {
                    Column(Modifier.fillMaxWidth().padding(10.dp),
                        verticalArrangement=Arrangement.spacedBy(5.dp)) {
                        Text(table.panel.label,fontWeight=FontWeight.Bold,
                            fontSize=14.sp,color=Color(0xFF102A43))
                        Text("Latest to oldest",fontSize=10.sp,
                            color=Color(0xFF66788A))
                        if(table.undatedCount>0) Text(
                            "${table.undatedCount} source values have unrecognized or absent dates; " +
                                "inspect in All Results.",
                            fontSize=10.sp,color=Color(0xFF875B22))
                        Row(Modifier.fillMaxWidth(),
                            horizontalArrangement=Arrangement.SpaceBetween,
                            verticalAlignment=Alignment.CenterVertically) {
                            Text("Newest → older (DD-MM-YYYY)",fontSize=10.sp,
                                color=Color(0xFF486581))
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                TextButton(enabled=page>0,onClick={page--}) {
                                    Text("Newer",fontSize=10.sp)
                                }
                                TextButton(enabled=(page+1)*perPage<table.dates.size,
                                    onClick={page++}) {
                                    Text("Older",fontSize=10.sp)
                                }
                            }
                        }
                        val rowHeight=42.dp
                        Row(modifier=Modifier.fillMaxWidth()) {
                            Column(modifier=Modifier.width(113.dp)) {
                                Text("Parameter",fontSize=10.sp,fontWeight=FontWeight.Bold,
                                    modifier=Modifier.height(32.dp))
                                parameterRows.forEach { param ->
                                    Column(Modifier.height(rowHeight).padding(end=5.dp)) {
                                        Text(LabPanelMatrix.shortLabel(param.title),fontSize=11.sp,maxLines=2,
                                            fontWeight=FontWeight.Medium)
                                        if(param.unit.isNotBlank()) Text(param.unit,
                                            fontSize=9.sp,color=Color(0xFF66788A),
                                            maxLines=1)
                                    }
                                }
                            }
                            Row(modifier=Modifier.weight(1f)
                                .horizontalScroll(rememberScrollState())) {
                                dates.forEach { date ->
                                    Column(Modifier.width(98.dp)) {
                                        Text(LabPanelMatrix.displayDate(date),
                                            fontSize=10.sp,fontWeight=FontWeight.Bold,
                                            modifier=Modifier.height(32.dp))
                                        parameterRows.forEach { param ->
                                            val entries=param.byDate[date].orEmpty()
                                            val single=entries.singleOrNull()
                                            Box(Modifier.height(rowHeight)
                                                .fillMaxWidth()
                                                .clickable(enabled=entries.isNotEmpty()) {
                                                    chosen=entries
                                                }.padding(end=5.dp)) {
                                                Text(
                                                    when {
                                                        entries.size>1 ->
                                                            "${entries.size} source values"
                                                        single!=null ->
                                                            ClinicalPresentation.displayValue(single)
                                                        else -> "—"
                                                    },
                                                    fontSize=11.sp,maxLines=2,
                                                    color=single?.let {
                                                        abnormalColor(it.abnormal)
                                                    } ?: Color(0xFF66788A))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if(parametersOnPage.size>20) {
                            TextButton(onClick={showAllParameters=!showAllParameters}) {
                                Text(if(showAllParameters) "Show first 20 parameters"
                                    else "Show all ${parametersOnPage.size} parameters",
                                    fontSize=11.sp)
                            }
                        }
                        if(chosen.isNotEmpty()) {
                            HorizontalDivider()
                            Text(chosen.first().parameter.ifBlank{chosen.first().test} +
                                " · " + LabPanelMatrix.displayDate(chosen.first().date),
                                fontSize=12.sp,fontWeight=FontWeight.Bold)
                            chosen.forEach { value ->
                                Text(ClinicalPresentation.displayValue(value)+
                                    (if(value.unit.isBlank()) "" else " "+value.unit),
                                    fontSize=12.sp)
                                if(value.refRange.isNotBlank()) Text(
                                    "Reference: "+value.refRange,fontSize=10.sp,
                                    color=Color(0xFF66788A))
                                if(value.labNumber.isNotBlank()) Text(
                                    "Source lab/study: "+value.labNumber,
                                    fontSize=10.sp)
                                if(value.sampleNumber.isNotBlank()) Text(
                                    "Source sample: "+value.sampleNumber,fontSize=10.sp)
                                if(value.collectionDateTime.isNotBlank()) Text(
                                    "Collected: "+LabPanelMatrix.displayDateTime(
                                        value.collectionDateTime),fontSize=10.sp)
                                if(value.reportedDate.isNotBlank()) Text(
                                    "Reported: "+LabPanelMatrix.displayDateTime(
                                        value.reportedDate),fontSize=10.sp)
                            }
                            val pdfChoices = remember(chosen, current.reports) {
                                SourceMetadataReview.candidates(chosen, current.reports)
                                    .filter { it.url.isNotBlank() }.distinctBy { it.url }
                            }
                            if (pdfChoices.isNotEmpty()) {
                                Text(if (pdfChoices.size == 1) "Possible source PDF" else
                                    "${pdfChoices.size} possible source PDFs",
                                    fontSize=10.sp,color=Color(0xFF875B22))
                                pdfChoices.take(5).forEach { candidate ->
                                    TextButton(onClick={openReport(candidate.url)}) {
                                        Text("Open PDF · " +
                                            LabPanelMatrix.displayDate(candidate.date) +
                                            if (candidate.labNumber.isBlank()) ""
                                            else " · " + candidate.labNumber,
                                            fontSize=11.sp)
                                    }
                                }
                                Text("Source PDF candidate only · accession unverified",
                                    fontSize=10.sp,color=Color(0xFF875B22))
                            }
                            TextButton(onClick={chosen=emptyList()}) {
                                Text("Close detail",fontSize=11.sp)
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun MicroScreen(current: ClinicalBundle, scroll: LazyListState) {
        var query by remember(current.patient.crNo) { mutableStateOf("") }
        var showSourceInventory by remember(current.patient.crNo) { mutableStateOf(false) }
        // Source inventory is intentionally independent of structured rows:
        // many NIMS microscopy/molecular reports have no parseable values.
        val sourceMicro = remember(current.reports, reportTitleEpoch) {
            current.reports.filter { report ->
                ClinicalReportRenderer.isMicrobiologyInvestigation(report.title) ||
                    report.department.contains("microbiology", ignoreCase = true) ||
                    ClinicalReportRenderer.isMicrobiologyInvestigation(
                        ReportTitleCache.get(report.url).orEmpty())
            }.distinctBy { it.url.ifBlank { "id|" + it.id } }
        }
        val grouped = remember(current.results, query, microFilter) {
            // Filter complete culture reports rather than individual rows: this
            // preserves accompanying susceptibility, resistance and notes.
            current.results.filter { isMicro(it) }
                // Keep same-day cultures from different proven lab accessions
                // separate; unknown accessions remain a flagged ambiguous group.
                .groupBy { row -> Triple(row.test, row.date, row.labNumber.trim()) }.toList()
                .filter { (key, rows) ->
                    val category = CultureReview.status(rows).name
                    (microFilter == "All" || category.equals(microFilter, true)) &&
                        (query.isBlank() || (key.first + " " + key.second + " " +
                            rows.joinToString(" ") { it.parameter + " " + it.valueText })
                            .contains(query, ignoreCase = true))
                }
                .sortedByDescending { (key, values) ->
                    BulkParser.dateKey(BulkParser.isoDate(
                        ClinicalPresentation.sentDate(values).ifBlank { key.second }))
                }
        }
        LazyColumn(state = scroll, 
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                Text("Microbiology reports", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Text(grouped.size.toString() + " investigations · " +
                    sourceMicro.size + " original microbiology PDFs available in All results.",
                    color = Color(0xFF66788A), fontSize = 11.sp)
                Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    listOf("All", "Positive", "Negative", "Pending", "Other").forEach { type ->
                        FilterChip(selected = microFilter == type,
                            onClick = { microFilter = type },
                            label = { Text(type, fontSize = 11.sp) })
                    }
                }
                OutlinedTextField(
                    value = query, onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                    placeholder = { Text("Search organism, specimen or date") }
                )
            }
            if (grouped.isEmpty()) {
                item { Text("No matching structured microbiology rows. Check the source PDF inventory below.",
                    color = Color(0xFF66788A)) }
            }
            items(grouped, key = { it.first.first + "|" + it.first.second + "|" + it.first.third }) { (key, rows) ->
                val (test, date) = key
                val clinical = ClinicalReportRenderer.preferredRows(rows)
                    .sortedWith(compareBy<LabResult> {
                        if (it.parameter.equals("Result", ignoreCase = true)) 0
                        else if (Regex("(?i)organism|sensitivity|susceptib|antibiotic|mic")
                                .containsMatchIn(it.parameter)) 1 else 2
                    })
                var expanded by remember(current.patient.crNo, key) { mutableStateOf(false) }
                var showOriginal by remember(current.patient.crNo, key) { mutableStateOf(false) }
                val isCulture = ClinicalPresentation.isCulture(test)
                val mapping = remember(rows, current.reports) {
                    val possible=SourceMetadataReview.candidates(rows,current.reports)
                        .filter { it.url.isNotBlank() }
                        .distinctBy { it.url }
                    ReportCandidates(null, possible)
                }
                val exact = mapping.verified
                var chooseSource by remember(current.patient.crNo, key) {
                    mutableStateOf(false)
                }
                val cacheVersion = reportTitleEpoch
                val verifiedPdf = if (cacheVersion >= 0) exact?.let {
                    ReportTitleCache.header(it.url)?.takeIf { head ->
                        head.crNo == current.patient.crNo
                    }
                } else null
                val accession = ClinicalPresentation.accession(rows)
                    .ifBlank { verifiedPdf?.labNumber.orEmpty() }
                val related = if (exact == null) mapping.candidates.singleOrNull()
                    else null
                val relatedHeader = related?.let {
                    ReportTitleCache.header(it.url)?.takeIf { header ->
                        header.crNo == current.patient.crNo
                    }
                }
                val sentDate = ClinicalPresentation.sentDate(rows)
                    .ifBlank { verifiedPdf?.sentDate.orEmpty() }
                val collectedDate = rows.firstOrNull {
                    it.collectionDateTime.isNotBlank()
                }?.collectionDateTime.orEmpty()
                    .ifBlank { verifiedPdf?.collectionDate.orEmpty() }
                val sampleId = rows.firstOrNull {
                    it.sampleNumber.isNotBlank()
                }?.sampleNumber.orEmpty()
                    .ifBlank { verifiedPdf?.sampleNumber.orEmpty() }
                val reportedDate = ClinicalPresentation.reportedDate(rows)
                    .ifBlank { verifiedPdf?.reportedDate.orEmpty() }
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Text(test, fontWeight = FontWeight.Bold, color = Color(0xFF102A43),
                            fontSize = 15.sp)
                        val status = CultureReview.status(rows)
                        val statusColor = when(status) {
                            CultureStatus.POSITIVE -> Color(0xFFB3261E)
                            CultureStatus.NEGATIVE -> Color(0xFF28744A)
                            CultureStatus.PENDING -> Color(0xFF996100)
                            else -> Color(0xFF66788A)
                        }
                        if (isCulture) Text(status.name,
                            color = statusColor, fontSize = 11.sp,
                            fontWeight = FontWeight.Bold)
                        Text("Result date: " + LabPanelMatrix.displayDate(date),
                            fontSize = 11.sp, color = Color(0xFF486581))
                        val verifiedFields=listOfNotNull(
                            accession.takeIf(String::isNotBlank)?.let { "Lab " + it },
                            sampleId.takeIf(String::isNotBlank)?.let { "Sample " + it },
                            collectedDate.takeIf(String::isNotBlank)?.let {
                                "Collected " + LabPanelMatrix.displayDateTime(it)
                            },
                            sentDate.takeIf(String::isNotBlank)?.let {
                                "Sent " + LabPanelMatrix.displayDateTime(it)
                            },
                            reportedDate.takeIf(String::isNotBlank)?.let {
                                "Reported " + LabPanelMatrix.displayDateTime(it)
                            },
                            rows.firstOrNull()?.specimenType?.takeIf(String::isNotBlank)
                                ?.let { "Specimen " + it }
                        )
                        if (verifiedFields.isNotEmpty()) Text(
                            verifiedFields.joinToString(" · "),
                            fontSize=10.sp,color=Color(0xFF486581),maxLines=3)
                        if (relatedHeader != null) {
                            val possible = listOfNotNull(
                                relatedHeader.labNumber.takeIf(String::isNotBlank)
                                    ?.let { "Lab " + it },
                                relatedHeader.sampleNumber.takeIf(String::isNotBlank)
                                    ?.let { "sample " + it },
                                relatedHeader.collectionDate.takeIf(String::isNotBlank)
                                    ?.let { "collected " + it },
                                relatedHeader.sentDate.takeIf(String::isNotBlank)
                                    ?.let { "sent " + it },
                                relatedHeader.reportedDate.takeIf(String::isNotBlank)
                                    ?.let { "reported " + it }
                            )
                            if (possible.isNotEmpty()) Text(
                                "Related source PDF (not specimen-verified): " +
                                    possible.joinToString(" · "),
                                fontSize = 10.sp, color = Color(0xFF875B22))
                        }
                        val reportRows = clinical.filter { row ->
                            row.parameter.equals("Result", true) ||
                            row.valueText.contains("CULTURE REPORT", true) ||
                            row.valueText.contains("SENSITIVITY REPORT", true)
                        }
                        val narrative = reportRows.joinToString("\n") { it.valueText }
                        val parts = CultureNarrative.parse(narrative)
                        if (parts.culture.isNotBlank()) {
                            Text(if (isCulture) "Culture finding" else "Laboratory finding",
                                color = Color(0xFF486581),
                                fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            Text(ClinicalChronology.clinicalText(parts.culture), fontSize = 13.sp,
                                maxLines = if (expanded) Int.MAX_VALUE else 5)
                            Spacer(Modifier.height(7.dp))
                        }
                        if (parts.susceptible.isNotBlank()) {
                            Text("Reported susceptibility", fontSize = 12.sp,
                                fontWeight = FontWeight.Bold, color = Color(0xFF206A46))
                            Text(parts.susceptible, fontSize = 13.sp,
                                maxLines = if (expanded) Int.MAX_VALUE else 6)
                            Spacer(Modifier.height(7.dp))
                        }
                        if (parts.intermediate.isNotBlank()) {
                            Text("Source intermediate section", fontSize = 12.sp,
                                fontWeight = FontWeight.Bold, color = Color(0xFF805400))
                            Text(parts.intermediate, fontSize = 13.sp,
                                maxLines = if (expanded) Int.MAX_VALUE else 6)
                            Spacer(Modifier.height(7.dp))
                        }
                        if (parts.resistant.isNotBlank()) {
                            Text("Reported resistance", fontSize = 12.sp,
                                fontWeight = FontWeight.Bold, color = Color(0xFF8B3131))
                            Text(parts.resistant, fontSize = 13.sp,
                                maxLines = if (expanded) Int.MAX_VALUE else 6)
                            Spacer(Modifier.height(7.dp))
                        }
                        if (parts.advice.isNotBlank()) {
                            Text("Laboratory comments", fontSize = 11.sp,
                                fontWeight = FontWeight.Bold, color = Color(0xFF486581))
                            Text(parts.advice, fontSize = 12.sp,
                                maxLines = if (expanded) Int.MAX_VALUE else 4)
                        }
                        clinical.filterNot { it in reportRows }.forEach { row ->
                            Text(row.parameter, fontSize = 11.sp,
                                color = Color(0xFF486581), fontWeight = FontWeight.SemiBold)
                            Text(ClinicalChronology.clinicalText(row.valueText), fontSize = 13.sp,
                                maxLines = if (expanded) Int.MAX_VALUE else 5)
                        }
                        if (clinical.any { it.valueText.length > 120 }) {
                            TextButton(onClick = { expanded = !expanded }) {
                                Text(if (expanded) "Condense details" else "Expand clinical details")
                            }
                        }
                        // Original prose stays available for audit, but is not
                        // redundantly displayed under every parsed finding.
                        if (narrative.isNotBlank() && (parts.susceptible.isNotBlank() ||
                                parts.resistant.isNotBlank() || parts.advice.isNotBlank())) {
                            TextButton(onClick = { showOriginal = !showOriginal }) {
                                Text(if (showOriginal) "Hide original wording" else "Verify original wording")
                            }
                            if (showOriginal) {
                                Text(narrative, fontSize = 11.sp, color = Color(0xFF486581))
                            }
                        }
                        if (exact != null) {
                            OutlinedButton(onClick = { openReport(exact.url) }) {
                                Text("Verified accession-linked PDF")
                            }
                        } else if (mapping.candidates.size == 1) {
                            TextButton(onClick = {
                                openReport(mapping.candidates.single().url)
                            }) { Text("Open related PDF · confirm identity") }
                        } else if (mapping.candidates.isNotEmpty()) {
                            TextButton(onClick = { chooseSource = true }) {
                                Text("Review " + mapping.candidates.size +
                                    " related source PDFs")
                            }
                        } else if (current.reports.isNotEmpty()) {
                            TextButton(onClick = { browseSourceReports(test) }) {
                                Text("Browse source PDFs")
                            }
                        }
                        if (chooseSource) {
                            AlertDialog(
                                onDismissRequest = { chooseSource = false },
                                title = { Text("Match source PDF to specimen") },
                                text = {
                                    Column {
                                        Text(test + " · result date " + LabPanelMatrix.displayDate(date) +
                                            " · accession " + accession.ifBlank { "unknown" },
                                            fontSize = 12.sp)
                                        Text("Candidate reports are not automatically verified. Confirm the lab/study number in the source PDF before using clinical findings.",
                                            fontSize = 11.sp, color = Color(0xFF875B22))
                                        LazyColumn(Modifier.heightIn(max = 380.dp)) {
                                            items(mapping.candidates, key = { it.url }) { report ->
                                                Column {
                                                    TextButton(onClick = {
                                                        chooseSource = false
                                                        openReport(report.url)
                                                    }) {
                                                        Text(report.title + " · " +
                                                            report.date.ifBlank { "date unavailable" } +
                                                            if (report.labNumber.isNotBlank())
                                                                " · " + report.labNumber else "",
                                                            fontSize = 12.sp)
                                                    }
                                                    HorizontalDivider()
                                                }
                                            }
                                        }
                                    }
                                },
                                confirmButton = {
                                    TextButton(onClick = {
                                        chooseSource = false
                                        reportQueryPrefill = ""

                    selectedTab = ResultsTab.ALL
                                    }) { Text("All source reports") }
                                },
                                dismissButton = {
                                    TextButton(onClick = { chooseSource = false }) { Text("Close") }
                                }
                            )
                        }
                        if (isCulture && clinical.none { row ->
                                Regex("(?i)sensitivity|susceptib|antibiogram|\\bmic\\b|resistan")
                                    .containsMatchIn(row.parameter + " " + row.valueText)
                            }) {
                            Text("Susceptibility not separately identified in structured rows; check the original report.",
                                fontSize = 10.sp, color = Color(0xFF66788A))
                        }
                    }
                }
            }
            if (sourceMicro.isNotEmpty()) item {
                TextButton(onClick = {
                    allResultsSourceFilter = "Microbiology"

                    selectedTab = ResultsTab.ALL
                }) { Text("View " + sourceMicro.size + " original microbiology PDFs in All results") }
            }

        }
    }


    @Composable
    private fun TrendsScreen(current: ClinicalBundle, scroll: LazyListState) {
        val series = remember(current.results) {
            current.results.filter { ClinicalResultRules.isTrendEligible(it) }
                .groupBy { ClinicalResultRules.parameterKey(it) }
                .mapValues { (_, values) ->
                    values.sortedByDescending { BulkParser.dateKey(it.date) }
                        .distinctBy { listOf(it.date, it.reportedDate, it.sentDate,
                            it.labNumber, it.valueText, it.sourceKey) }
                        .sortedWith(compareBy<LabResult> { BulkParser.dateKey(it.date) }
                            .thenBy { it.reportedDate }
                            .thenBy { it.sentDate })
                }
                .filterValues { it.size >= 2 }
                .toList().sortedByDescending { it.second.size }
        }
        var chosen by remember(current.patient.crNo) {
            mutableStateOf(series.firstOrNull()?.first.orEmpty())
        }
        var span by remember(current.patient.crNo) { mutableStateOf("All") }
        val selected = series.firstOrNull { it.first == chosen }
            ?: series.firstOrNull()
        val period: Long? = when (span) {
            "7D" -> 7L
            "30D" -> 30L
            "90D" -> 90L
            "1Y" -> 365L
            else -> null
        }
        val latest = selected?.second?.lastOrNull()?.date.orEmpty()
        val rows = selected?.second?.filter {
            ClinicalResultRules.inWindow(it.date, latest, period)
        }.orEmpty()
        LazyColumn(state = scroll,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 10.dp, top = 10.dp,
                end = 28.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            item {
                Text("Clinical laboratory trends", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Text("Only validated quantitative lab parameters are plotted. Administrative fields, specimen codes and processing counts are excluded.",
                    fontSize = 11.sp, color = Color(0xFF66788A))
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    series.forEach { (key, measurements) ->
                        val label = measurements.first().parameter
                        FilterChip(selected = key == selected?.first,
                            onClick = { chosen = key },
                            label = { Text(label, fontSize = 11.sp, maxLines = 1) })
                    }
                }
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    listOf("7D", "30D", "90D", "1Y", "All").forEach { option ->
                        FilterChip(selected = span == option, onClick = { span = option },
                            label = { Text(option, fontSize = 11.sp) })
                    }
                }
            }
            if (rows.size >= 2) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                        Column(Modifier.padding(12.dp)) {
                            val first = rows.first()
                            val last = rows.last()
                            Text(first.parameter + if (first.unit.isNotBlank()) " (" + first.unit + ")" else "",
                                fontWeight = FontWeight.Bold)
                            Text(rows.size.toString() + " measurements · " +
                                LabPanelMatrix.displayDate(first.date) + " → " +
                                LabPanelMatrix.displayDate(last.date), fontSize = 11.sp,
                                color = Color(0xFF66788A))
                            Spacer(Modifier.height(6.dp))
                            TrendChart(rows, Modifier.fillMaxWidth().height(180.dp))
                            Text("Dates on the horizontal axis reflect actual elapsed time.",
                                fontSize = 10.sp, color = Color(0xFF829AB1))
                            Text("Latest: " + last.valueText + " · " +
                                LabPanelMatrix.displayDate(last.date),
                                fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                items(rows.reversed(), key = { it.id }) { row -> ResultRow(row) }
            } else {
                item {
                    Text(if (series.isEmpty()) "No eligible lab parameter has repeated numeric measurements."
                         else "Fewer than two measurements in this date range. Select a longer interval.",
                        color = Color(0xFF66788A))
                }
            }
        }
    }

    @Composable
    private fun TrendChart(rows: List<LabResult>, modifier: Modifier = Modifier) {
        val points = rows.mapNotNull { row ->
            val day = runCatching {
                java.time.LocalDate.parse(row.date).toEpochDay().toDouble()
            }.getOrNull()
            val value = row.numericValue
            // Use source-supplied clock time when available. Do not invent
            // times for repeated samples with only a calendar date.
            val timestamp = row.reportedDate.ifBlank { row.sentDate }
            val hhmm = Regex("""(\d{1,2}):(\d{2})""").find(timestamp)
            val minutes = hhmm?.let {
                val hour = it.groupValues[1].toIntOrNull()
                val minute = it.groupValues[2].toIntOrNull()
                if (hour != null && minute != null &&
                    hour in 0..23 && minute in 0..59) hour * 60 + minute else null
            }
            if (day != null && value != null)
                (day + (minutes?.div(1440.0) ?: 0.0)) to value else null
        }
        if (points.size < 2) return
        val values = points.map { it.second }
        val min = values.minOrNull() ?: return
        val max = values.maxOrNull() ?: return
        val days = points.map { it.first }
        val minDay = days.minOrNull() ?: return
        val maxDay = days.maxOrNull() ?: return
        val valueRange = (max - min).takeIf { it != 0.0 } ?: 1.0
        val dayRange = (maxDay - minDay).takeIf { it != 0.0 } ?: 1.0
        Canvas(modifier = modifier.background(Color(0xFFF7FAFC),
            RoundedCornerShape(10.dp)).border(1.dp,
            Color(0xFFE2E8F0), RoundedCornerShape(10.dp))) {
            val pad = 18f
            val usableW = size.width - 2 * pad
            val usableH = size.height - 2 * pad
            val path = Path()
            points.forEachIndexed { index, point ->
                val x = pad + usableW * ((point.first - minDay) / dayRange).toFloat()
                val y = pad + usableH * (1f - ((point.second - min) / valueRange).toFloat())
                if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                drawCircle(Color(0xFF0B5CAB), radius = 4f, center = Offset(x, y))
            }
            drawPath(path, Color(0xFF0B5CAB), style = Stroke(width = 3f))
        }
    }


    /** A single reverse-date clinical timeline. This is presentation only:
     * source rows and PDF inventory are preserved independently. */
    @Composable
    private fun ChronologyResultsScreen(
        current: ClinicalBundle, scroll: LazyListState,
        onSources: () -> Unit, onOrders: () -> Unit
    ) {
        var query by remember(current.patient.crNo) { mutableStateOf("") }
        var category by remember(current.patient.crNo) { mutableStateOf("All") }
        var period by remember(current.patient.crNo) { mutableStateOf("All") }
        LaunchedEffect(allResultsSourceFilter) {
            if (allResultsSourceFilter in listOf("Microbiology","Metabolic",
                    "Pathology","Blood bank")) {
                category=allResultsSourceFilter
                scroll.scrollToItem(0)
            }
        }
        val within = when(period) {
            "7D" -> 7L; "30D" -> 30L; "90D" -> 90L; "1Y" -> 365L
            else -> null
        }
        val chronology=remember(current.results,query,category,period) {
            ClinicalChronology.days(current.results,query,category,within)
        }
        // Selection is scoped to the currently filtered, readable clinical
        // results. All raw HIS rows and source files remain unchanged.
        val exportRows=remember(chronology) {
            chronology.flatMap { day ->
                day.studies.flatMap { study ->
                    ClinicalResultsLayout.ordered(study.title,
                        ClinicalChronology.inlineRows(study))
                }
            }
        }
        val csvOptions=remember(exportRows) { SelectedResultsCsv.options(exportRows) }
        var showCsv by remember(current.patient.crNo) { mutableStateOf(false) }
        var selectedCsv by remember(current.patient.crNo) { mutableStateOf(setOf<String>()) }
        val shareRequest = activeRequestId
        val canShare = canShareLabResults(current, shareRequest)
        val chatRows = remember(exportRows) { NimsChatHandoff.rows(exportRows) }
        var showChat by remember(bundle, shareRequest, crInput, canShare, chatRows) {
            mutableStateOf(false)
        }
        if (showChat && canShare) {
            var question by remember { mutableStateOf("") }
            val prompt = remember(chatRows, question) { NimsChatHandoff.prompt(chatRows, question) }
            AlertDialog(
                onDismissRequest = { showChat = false },
                title = { Text("Review labs for ChatGPT") },
                text = {
                    Column(Modifier.heightIn(max = 330.dp).verticalScroll(rememberScrollState())) {
                        Text("Only numeric results in this view, up to 40 rows. Review before sending to an approved conversation.")
                        OutlinedTextField(
                            value = question,
                            onValueChange = { question = it.take(500) },
                            label = { Text("Question (optional)") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(prompt, fontSize = 12.sp)
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        if (canShareLabResults(current, shareRequest)) {
                            val intent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                setPackage("com.openai.chatgpt")
                                putExtra(Intent.EXTRA_TEXT, prompt)
                            }
                            runCatching { startActivity(intent) }.onSuccess {
                                showChat = false
                            }.onFailure {
                                Toast.makeText(this@MainActivity,
                                    "ChatGPT did not accept the share.", Toast.LENGTH_SHORT).show()
                            }
                        } else showChat = false
                    }) { Text("Open ChatGPT") }
                },
                dismissButton = {
                    TextButton(onClick = { showChat = false }) { Text("Cancel") }
                }
            )
        }
        LazyColumn(state=scroll,modifier=Modifier.fillMaxSize(),
            contentPadding=PaddingValues(start=10.dp,end=17.dp,top=5.dp,bottom=18.dp),
            verticalArrangement=Arrangement.spacedBy(2.dp)) {
            item {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                    FilterChip(selected=true,onClick={},
                        label={Text("Results",fontSize=11.sp)})
                    FilterChip(selected=false,onClick=onSources,
                        label={Text("Source PDFs",fontSize=11.sp)})
                    FilterChip(selected=false,onClick=onOrders,
                        label={Text("Orders",fontSize=11.sp)})
                    TextButton(onClick={showCsv=true},enabled=csvOptions.isNotEmpty()) {
                        Text("Select CSV",fontSize=11.sp)
                    }
                    TextButton(onClick={exportCompleteResultsCsv(current)}) {
                        Text("All CSV",fontSize=11.sp)
                    }
                    TextButton(onClick={previewCompleteResultsPdf(current)}) {
                        Text("Full PDF",fontSize=11.sp)
                    }
                    TextButton(onClick = { showChat = true },
                        enabled = canShare && chatRows.isNotEmpty()) {
                        Text("ChatGPT", fontSize = 11.sp)
                    }
                    TextButton(onClick={reconcileMicrobiologyIndex(current)},
                        enabled=!sourceReconcileRunning && current.reports.isNotEmpty()) {
                        Text(if(sourceReconcileRunning)"Reconciling…"
                            else "Reconcile PDFs",fontSize=11.sp)
                    }
                }
                if(sourceReconcileRunning)
                    Text("Matching signed microbiology PDFs: "+
                        sourceReconcileDone+"/"+sourceReconcileTotal,
                        fontSize=10.sp,color=Color(0xFF486581))
                OutlinedTextField(value=query,onValueChange={query=it},
                    modifier=Modifier.fillMaxWidth(),singleLine=true,
                    placeholder={Text("Search results, tests or dates")})
                Row(Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                    listOf("All","Microbiology","Metabolic","Pathology","Blood bank")
                        .forEach { type ->
                            FilterChip(selected=category==type,
                                onClick={category=type},label={Text(type,fontSize=10.sp)})
                        }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                    listOf("7D","30D","90D","1Y","All").forEach { span ->
                        FilterChip(selected=period==span,onClick={period=span},
                            label={Text(span,fontSize=10.sp)})
                    }
                }
            }
            if(chronology.isEmpty()) item {
                Text("No matching results in the fetched data.",
                    fontSize=12.sp,color=Color(0xFF66788A))
            }
            chronology.forEach { day ->
                item(key="date|"+day.date.toString()) {
                    Text(if(day.date==LocalDate.MIN) "Date unavailable"
                        else LabPanelMatrix.displayDate(day.date.toString()),
                        fontSize=12.sp,fontWeight=FontWeight.Bold,
                        color=Color(0xFF102A43),
                        modifier=Modifier.padding(top=5.dp,bottom=2.dp))
                }
                items(day.studies,key={ "study|"+it.key }) { study ->
                    val rows=study.rows
                    val relevant=study.visible
                    val candidates=remember(rows,current.reports,reportTitleEpoch) {
                        SourceMetadataReview.reviewCandidates(rows,current.reports,
                            current.patient.crNo)
                            .filter { it.url.isNotBlank() }.distinctBy { it.url }
                            .sortedWith(compareBy<ReportRef> { source ->
                                val sourceDate=RecentReportDates.parse(
                                    source.collectionDateTime.ifBlank{source.date})
                                if(sourceDate==null || study.date==LocalDate.MIN)
                                    Long.MAX_VALUE else kotlin.math.abs(
                                        java.time.temporal.ChronoUnit.DAYS.between(
                                            sourceDate,study.date))
                            }.thenBy { it.title })
                    }
                    val inlineRows=remember(study.rows,study.visible) {
                        ClinicalResultsLayout.ordered(study.title,
                            ClinicalChronology.inlineRows(study))
                    }
                    val candidatePart = remember(candidates,reportTitleEpoch,current.patient.crNo) {
                        candidates.singleOrNull()?.takeIf { report ->
                            val header=ReportTitleCache.header(report.url)
                            header?.crNo==current.patient.crNo &&
                                (report.labNumber.isBlank() ||
                                    header.labNumber.equals(report.labNumber,true))
                        }?.let { ReportTitleCache.matchingText(it.url) }
                            .orEmpty()
                    }
                    val verifiedHeader=remember(candidates,reportTitleEpoch,current.patient.crNo) {
                        candidates.singleOrNull()?.let { report ->
                            ReportTitleCache.header(report.url)?.takeIf { header ->
                                header.crNo==current.patient.crNo &&
                                    (report.labNumber.isBlank() ||
                                        header.labNumber.equals(report.labNumber,true))
                            }
                        }
                    }
                    val verifiedBlood=remember(study.title,candidatePart) {
                        if(Regex("(?i)blood\\s*group|antibody\\s*screen|\\bbgt\\b")
                                .containsMatchIn(study.title))
                            PdfClinicalSummaries.bloodGrouping(candidatePart)
                        else null
                    }
                    val candidateGeometry=remember(candidates,reportTitleEpoch,current.patient.crNo) {
                        candidates.singleOrNull()?.takeIf { report ->
                            val header=ReportTitleCache.header(report.url)
                            header?.crNo==current.patient.crNo &&
                                (report.labNumber.isBlank() ||
                                    header.labNumber.equals(report.labNumber,true))
                        }?.let { ReportTitleCache.geometry(it.url).orEmpty() }.orEmpty()
                    }
                    val verifiedParasite=remember(study.title,candidatePart,candidateGeometry) {
                        sequenceOf(candidateGeometry,candidatePart)
                            .firstNotNullOfOrNull { source ->
                                PdfParasiteSmears.extract(study.title,source)
                            }
                    }
                    val verifiedUrine=remember(study.title,candidatePart,candidateGeometry) {
                        if(ClinicalReportRenderer.isUrineRoutine(study.title))
                            PdfUrineSummaries.extract(candidateGeometry+"\n"+candidatePart)
                        else emptyList()
                    }
                    // Pick the first independently CR/lab-verified source
                    // with a named DAT/IAT result. The control and comment
                    // must come from that exact same source, never an opaque
                    // LIS dropdown or a different patient's PDF.
                    val verifiedCoombsPdf=remember(study.title,candidatePart,
                        candidateGeometry) {
                        sequenceOf(candidateGeometry,candidatePart)
                            .firstNotNullOfOrNull { source ->
                                PdfClinicalEvidence.coombs(study.title,source)
                                    ?.let { it to source }
                            }
                    }
                    val verifiedCoombs=remember(rows,verifiedCoombsPdf) {
                        ClinicalSourceQualitative.coombs(rows)
                            ?: verifiedCoombsPdf?.first
                    }
                    val verifiedCoombsControl=remember(study.title,verifiedCoombs,
                        verifiedCoombsPdf) {
                        verifiedCoombsPdf?.let { (pdfResult, source) ->
                            if(pdfResult==verifiedCoombs)
                                PdfClinicalEvidence.coombsControl(study.title,source)
                            else null
                        }
                    }
                    val verifiedCoombsComment=remember(study.title,verifiedCoombs,
                        verifiedCoombsPdf) {
                        verifiedCoombsPdf?.let { (pdfResult, source) ->
                            if(pdfResult==verifiedCoombs &&
                                Regex("""(?i)\b(?:direct\s+(?:coombs|antiglobulin)|DAT|DCT)\b""")
                                    .containsMatchIn(study.title) &&
                                !study.title.contains("indirect",true))
                                PdfClinicalEvidence.coombsComment(source)
                            else null
                        }
                    }
                    val isFluidStudy=remember(study.title) {
                        Regex("""(?i)csf|pleural|ascitic|synovial|pericardial|fluid\s+cell""")
                            .containsMatchIn(study.title)
                    }
                    val fluidChemistry=remember(isFluidStudy,candidatePart,candidateGeometry,rows) {
                        if(isFluidStudy)
                            PdfFluidChemistry.reconcile(rows,candidatePart,candidateGeometry)
                        else null
                    }
                    val verifiedFluid=remember(isFluidStudy,candidatePart,rows,fluidChemistry) {
                        if(isFluidStudy) fluidChemistry?.specimen.orEmpty()
                            .ifBlank { PdfClinicalEvidence.specimen(candidatePart) }
                            .ifBlank {
                                rows.map { row ->
                                    PdfClinicalEvidence.specimen("Specimen: "+
                                        row.specimenType)
                                }.filter(String::isNotBlank)
                                    .distinct().singleOrNull().orEmpty()
                            }.ifBlank {
                                // Named HIS choice labels carry meaning; bare
                                // integers/symbols remain undetermined.
                                rows.filter { row ->
                                    row.parameter.equals("Nature Of Specimen",true) &&
                                        !ClinicalReportRenderer.isUninterpretedCode(row)
                                }.map { row ->
                                    PdfClinicalEvidence.specimen(
                                        "Specimen: "+row.valueText)
                                }.filter(String::isNotBlank)
                                    .distinct().singleOrNull().orEmpty()
                            }
                        else ""
                    }
                    val verifiedPdfItems=remember(study.title,candidatePart,
                        candidateGeometry,reportTitleEpoch) {
                        sequenceOf(candidateGeometry,candidatePart)
                            .filter(String::isNotBlank)
                            .map { VerifiedPdfResults.extract(study.title,it) }
                            .firstOrNull { it.isNotEmpty() } ?: emptyList()
                    }
                    val compactRows=if(isFluidStudy && verifiedFluid.isNotBlank())
                        inlineRows.filterNot {
                            it.parameter.replace(Regex("""(?i)\s*\(result\)\s*$"""),"")
                                .trim().equals("Nature Of Specimen",true)
                        } else inlineRows
                    val replaceRaw=verifiedPdfItems.isNotEmpty() &&
                        Regex("""(?i)pcr|viral[ -]*load|quantiferon|igra|lupus[ -]*anticoagulant|lac[ -]*(?:screen|confirm)|pt/aptt|pt[ /]*inr|prothrombin|fibrinogen""")
                            .containsMatchIn(study.title)
                    val displayRows=if(replaceRaw) emptyList<LabResult>() else compactRows
                    val isMicro=ClinicalReportRenderer.isMicrobiologyInvestigation(study.title)
                    val isCulture=ClinicalPresentation.isCulture(study.title)
                    val resolvedMicro=remember(rows,candidates,reportTitleEpoch,
                        current.patient.crNo,study.date) {
                        if(isMicro) MicrobiologyPdfIdentity.unique(
                            rows,candidates,current.patient.crNo,study.date)
                        else null
                    }
                    val microSpecimen=resolvedMicro?.specimen.orEmpty()
                    LaunchedEffect(study.key,reportTitleEpoch,candidates) {
                        if(isMicro && resolvedMicro==null && candidates.isNotEmpty())
                            autoVerifyVisiblePdf(rows,candidates,current.patient.crNo)
                    }
                    val showReportMetadata=isMicro ||
                        Regex("""(?i)smear|pcr|viral[ -]*load|quantiferon|igra|lupus[ -]*anticoagulant|lac[ -]*(?:screen|confirm)|fibrinogen|bone[ -]*marrow|trephine|coombs|blood[ -]*(?:group|type)|antibody[ -]*screen|cardiolipin|glycoprotein""")
                            .containsMatchIn(study.title)
                    val microLine=remember(rows,verifiedHeader,resolvedMicro,showReportMetadata) {
                        if(showReportMetadata) ClinicalResultsLayout.oneLineMicrobiologyMetadata(
                            rows,emptyList(),
                            resolvedMicro?.header ?: if(!isMicro) verifiedHeader else null)
                        else ""
                    }
                    val urineCodes=remember(study.rows) {
                        study.rows.filter(ClinicalResultsLayout::urineChemistryCode)
                    }
                    val unresolvedRows=remember(study.rows,study.visible,verifiedBlood) {
                        if(ClinicalReportRenderer.isUrineRoutine(study.title) ||
                            verifiedBlood!=null)
                            emptyList<LabResult>()  // raw rows retained in Source PDFs
                        else ClinicalChronology.unresolvedRows(study)
                            .filterNot(ClinicalResultsLayout::urineChemistryCode)
                    }
                    var showSourceCodes by remember(current.patient.crNo,study.key) {
                        mutableStateOf(false)
                    }
                    var showCultureGuidance by remember(current.patient.crNo,study.key) {
                        mutableStateOf(false)
                    }
                    var showSourceComment by remember(current.patient.crNo,study.key) {
                        mutableStateOf(false)
                    }
                    var pickPdf by remember(current.patient.crNo,study.key) {
                        mutableStateOf(false)
                    }
                    Surface(color=Color.White,shape=RoundedCornerShape(8.dp)) {
                        Column(Modifier.fillMaxWidth().padding(horizontal=9.dp,vertical=5.dp),
                            verticalArrangement=Arrangement.spacedBy(2.dp)) {
                            Row(Modifier.fillMaxWidth(),
                                horizontalArrangement=Arrangement.SpaceBetween,
                                verticalAlignment=Alignment.CenterVertically) {
                                if(!ClinicalResultsLayout.omitRoutineHeading(
                                        study.title,inlineRows) &&
                                    !ClinicalResultsLayout.omitRedundantHeading(
                                        study.title,inlineRows)) {
                                    Text(when {
                                        fluidChemistry!=null ->
                                            fluidChemistry.specimen+" — Chemistry"
                                        isFluidStudy && study.title.contains("cell count",true) ->
                                            "Fluid cell count"
                                        isFluidStudy && Regex("""(?i)csf/pleural|ascitic/syno""")
                                            .containsMatchIn(study.title) ->
                                            "Fluid chemistry"
                                        BloodCultureCard.isBloodCulture(study.title) ->
                                            BloodCultureCard.title(study.title,
                                                rows.map { it.reportStage.trim() }
                                                    .filter(String::isNotBlank).distinct()
                                                    .singleOrNull().orEmpty())
                                        microSpecimen.isNotBlank() ->
                                            MicrobiologyPdfIdentity.displayTitle(study.title,rows)+
                                                " · "+microSpecimen
                                        isMicro -> MicrobiologyPdfIdentity.displayTitle(study.title,rows)
                                        else -> study.title
                                    },fontSize=13.sp,
                                        fontWeight=FontWeight.Bold,
                                        color=Color(0xFF102A43),
                                        modifier=Modifier.weight(1f))
                                } else {
                                    Spacer(Modifier.weight(1f))
                                }
                                val exactReport=resolvedMicro?.report
                                val directAccession=MicrobiologyPdfIdentity.accession(rows)
                                // Never show multiple competing urine or blood PDFs as
                                // though they all belong to this one result.
                                val indexedDirect=if(isMicro && exactReport==null &&
                                    directAccession.isNotBlank())
                                    candidates.singleOrNull()?.takeIf { report ->
                                        report.labNumber.equals(directAccession,true)
                                    }
                                    else null
                                val displayPdf=exactReport ?: indexedDirect
                                if(isMicro) {
                                    if(displayPdf!=null) {
                                        TextButton(onClick={openReport(displayPdf.url)}) {
                                            Text("PDF",fontSize=10.sp)
                                        }
                                    } else if(candidates.isNotEmpty()) {
                                        // Restored source-PDF review. This opens a
                                        // chooser, NEVER an inferred specimen link.
                                        TextButton(onClick={pickPdf=true}) {
                                            Text(if(candidates.size==1)"Review PDF"
                                                else "PDFs ("+candidates.size+")",
                                                fontSize=10.sp)
                                        }
                                    } else {
                                        TextButton(onClick={browseSourceReports(study.title)}) {
                                            Text("Browse PDFs",fontSize=10.sp)
                                        }
                                    }
                                } else if(candidates.isNotEmpty() &&
                                    (!ClinicalResultsLayout.omitRoutinePdf(study.title,inlineRows) ||
                                        urineCodes.isNotEmpty() ||
                                        unresolvedRows.isNotEmpty() ||
                                        study.title.contains("coombs",true) ||
                                        CoagulationDisplay.missingPTComponents(
                                            study.title,inlineRows).isNotEmpty())) {
                                    TextButton(onClick={
                                        val only=candidates.singleOrNull()
                                        if(only!=null) openReport(only.url) else pickPdf=true
                                    }) {
                                        Text(if(candidates.size==1) "PDF" else
                                            "PDFs (${candidates.size})",fontSize=10.sp)
                                    }
                                } else if(candidates.isEmpty() &&
                                    (urineCodes.isNotEmpty() ||
                                        study.title.contains("coombs",true))) {
                                    TextButton(onClick={browseSourceReports(study.title)}) {
                                        Text("Find source PDF",fontSize=10.sp)
                                    }
                                }
                            }
                            val provenance=listOfNotNull(
                                rows.map{it.reportedDate.trim()}.filter(String::isNotBlank)
                                    .distinct().singleOrNull()?.let {
                                        "Reported "+LabPanelMatrix.displayDateTime(it) },
                                rows.map{it.collectionDateTime.trim()}
                                    .filter(String::isNotBlank).distinct().singleOrNull()
                                    ?.let{"Collected "+LabPanelMatrix.displayDateTime(it)},
                                rows.map{it.specimenType.trim()}
                                    .filter(String::isNotBlank).distinct().singleOrNull()
                                    ?.let{"Specimen "+it},
                                rows.map{it.labNumber.trim()}
                                    .filter(String::isNotBlank).distinct().singleOrNull()
                                    ?.let{"Lab "+it},
                                rows.map{it.sampleNumber.trim()}
                                    .filter(String::isNotBlank).distinct().singleOrNull()
                                    ?.let{"Sample "+it}
                            )
                            if(isFluidStudy && fluidChemistry?.appearance?.isNotBlank()==true)
                                Text("Appearance: "+fluidChemistry.appearance,fontSize=10.sp,
                                    color=Color(0xFF486581))
                            else if(isFluidStudy && verifiedFluid.isNotBlank())
                                Text("Specimen: "+verifiedFluid,fontSize=10.sp,
                                    color=Color(0xFF486581))
                            // One compact metadata line; keep raw sample IDs and
                            // PDF-source verification details in diagnostics.
                            if(showReportMetadata && microLine.isNotBlank())
                                Text(microLine,fontSize=9.sp,
                                    color=Color(0xFF486581),maxLines=1,
                                    softWrap=true,
                                    overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    lineHeight=11.sp)
                            else if(isMicro)
                                Text("Laboratory dates not linked · Verify source PDF",
                                    fontSize=9.sp,color=Color(0xFF875B22),maxLines=1)
                            if(isMicro && (resolvedMicro?.discordant==true ||
                                (study.title.contains("culture",true) &&
                                    rows.any { MicrobiologyPdfIdentity.contradictoryCulture(
                                        it.valueText) }))) {
                                Text("Contradictory culture statements in source — review original PDF and request laboratory clarification.",
                                    fontSize=11.sp,color=Color(0xFFB3261E),
                                    fontWeight=FontWeight.SemiBold)
                            }
                            if(verifiedParasite!=null)
                                Text(verifiedParasite,fontSize=12.sp,
                                    fontWeight=FontWeight.Medium,
                                    color=Color(0xFF102A43))
                            if(verifiedCoombs!=null &&
                                inlineRows.none { it.valueText.equals(verifiedCoombs,true) }) {
                                Text("Coombs: "+verifiedCoombs,fontSize=12.sp,
                                    fontWeight=FontWeight.Medium,
                                    color=Color(0xFF102A43))
                            }
                            if(verifiedCoombsControl!=null)
                                Text("DAT control: "+verifiedCoombsControl,
                                    fontSize=11.sp,color=Color(0xFF486581))
                            if(verifiedCoombsComment!=null)
                                Text("Comment: "+verifiedCoombsComment,
                                    fontSize=11.sp,color=Color(0xFF486581))
                            if(verifiedBlood!=null) {
                                Text("ABO/Rh: "+verifiedBlood.group,
                                    fontSize=13.sp,fontWeight=FontWeight.Bold,
                                    color=Color(0xFF102A43))
                                if(verifiedBlood.antibodyScreen.isNotBlank())
                                    Text("Antibody screen: "+verifiedBlood.antibodyScreen,
                                        fontSize=11.sp,color=Color(0xFF486581))
                            }
                            if(verifiedUrine.isNotEmpty()) {
                                verifiedUrine.forEach { v ->
                                    Row(Modifier.fillMaxWidth(),
                                        verticalAlignment=Alignment.CenterVertically) {
                                        Text(v.label,fontSize=11.sp,
                                            modifier=Modifier.weight(1f).padding(end=8.dp))
                                        Row(modifier=Modifier.weight(1.3f)) {
                                            Text(v.result,fontSize=12.sp,
                                                fontWeight=FontWeight.Medium,
                                                modifier=Modifier.weight(0.8f))
                                            Spacer(Modifier.weight(1f))
                                        }
                                    }
                                }
                            }
                            if(verifiedPdfItems.isNotEmpty()) {
                                verifiedPdfItems.forEach { finding ->
                                    Row(Modifier.fillMaxWidth(),
                                        horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                        Text(finding.label,fontSize=11.sp,
                                            color=Color(0xFF486581),
                                            modifier=Modifier.weight(1f))
                                        Text(finding.result,fontSize=12.sp,
                                            fontWeight=FontWeight.Medium,
                                            modifier=Modifier.weight(1.1f))
                                    }
                                }
                            }
                            if(displayRows.isEmpty()) {
                                if(verifiedBlood==null && verifiedCoombs==null &&
                                    verifiedParasite==null && verifiedFluid.isBlank() &&
                                    verifiedPdfItems.isEmpty())
                                    Text(if(study.title.contains("coombs",true))
                                        "Result unavailable"
                                        else "No reported result",
                                        fontSize=11.sp,color=Color(0xFF66788A))
                            } else {
                                // Render every result in the ordinary scroll, with
                                // no preview truncation, collapsed details or PDF dependency.
                                displayRows.forEachIndexed { index, row ->
                                    val label=if(CoagulationDisplay.isPTPanel(study.title) ||
                                        CoagulationDisplay.isAPTTPanel(study.title))
                                        CoagulationDisplay.displayLabel(row,inlineRows)
                                        else ClinicalChronology.parameterLabel(row)
                                    val rawValue=ClinicalReadableSummaries.compactValue(row)+
                                        if(fluidChemistry!=null && row.unit.isBlank()) {
                                            PdfFluidChemistry.unitFor(row.parameter,fluidChemistry)
                                                .takeIf(String::isNotBlank)?.let { " "+it }.orEmpty()
                                        } else ""
                                    val unmapped=ClinicalChronology.isUnmapped(row)
                                    val longText=ClinicalChronology.isNarrativeRow(study,row)
                                    val caption=if(unmapped)
                                        "Unmapped source field: "+row.parameter
                                        else label
                                    val serology=SerologyReportDisplay.extract(
                                        study.title,row.valueText)
                                    if(serology.isNotEmpty()) {
                                        Column(verticalArrangement=Arrangement.spacedBy(2.dp)) {
                                            serology.forEach { finding ->
                                                Row(Modifier.fillMaxWidth(),
                                                    horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                                    Text(finding.label,fontSize=11.sp,
                                                        color=Color(0xFF486581),
                                                        modifier=Modifier.weight(1f))
                                                    Text(finding.result+
                                                        finding.testValue.takeIf(String::isNotBlank)
                                                            ?.let { " · "+it }.orEmpty(),
                                                        fontSize=12.sp,
                                                        fontWeight=FontWeight.Medium,
                                                        modifier=Modifier.weight(1.1f))
                                                }
                                                if(finding.reference.isNotBlank())
                                                    Text("Reference: "+finding.reference,
                                                        fontSize=10.sp,
                                                        color=Color(0xFF66788A))
                                            }
                                        }
                                    } else if(longText) {
                                        Column(verticalArrangement=Arrangement.spacedBy(2.dp)) {
                                            if(!ClinicalReadableSummaries.redundantNarrativeLabel(
                                                    caption,study.title))
                                                Text(caption,fontSize=11.sp,
                                                    color=if(unmapped) Color(0xFF875B22)
                                                        else Color(0xFF486581),
                                                    fontWeight=FontWeight.Medium)
                                            val culture = if(study.title.contains("culture",
                                                    ignoreCase=true))
                                                ClinicalResultsLayout.culture(study.title,row.valueText)
                                                else null
                                            val imaging = Regex(
                                                """(?i)\b(?:doppler|ct|mri|ultrasound|usg|radiology|echocardiography|x.?ray|pet|fdg|nuclear|cardiac\s+study)\b"""
                                                ).containsMatchIn(study.title)
                                            if(culture != null) {
                                                val cultureSections=if(study.title.contains(
                                                        "urine",true))
                                                    ClinicalReadableSummaries.urineCulture(
                                                        culture.result.ifBlank { rawValue })
                                                    else emptyList()
                                                if(cultureSections.isNotEmpty())
                                                    cultureSections.forEach { part ->
                                                        Text(part.heading,fontSize=10.sp,
                                                            fontWeight=FontWeight.SemiBold,
                                                            color=Color(0xFF24496A))
                                                        Text(part.content,fontSize=12.sp,
                                                            color=abnormalColor(row.abnormal))
                                                    }
                                                else Text(BloodCultureCard.finding(
                                                        study.title,
                                                        culture.result.ifBlank { rawValue }),
                                                    fontSize=12.sp,color=abnormalColor(row.abnormal))
                                                if(culture.guidance.isNotBlank()) {
                                                    TextButton(onClick={
                                                        showCultureGuidance=!showCultureGuidance
                                                    }) { Text(if(showCultureGuidance)
                                                        "Hide laboratory guidance"
                                                        else "Read laboratory guidance",
                                                        fontSize=10.sp) }
                                                    if(showCultureGuidance) Text(
                                                        culture.guidance,fontSize=11.sp,
                                                        color=Color(0xFF486581))
                                                }
                                            } else if(imaging) {
                                                val structured=ClinicalResultsLayout.radiology(
                                                    row.valueText)
                                                structured.sections.forEach { part ->
                                                    Text(part.heading,fontSize=11.sp,
                                                        fontWeight=FontWeight.Bold,
                                                        color=Color(0xFF24496A))
                                                    Text(part.content,fontSize=12.sp,
                                                        color=abnormalColor(row.abnormal))
                                                }
                                                if(structured.reporter.isNotBlank()) Text(
                                                    "Reported by: " + structured.reporter,
                                                    fontSize=10.sp,color=Color(0xFF486581))
                                            } else {
                                                val summary=ClinicalReadableSummaries.crp(
                                                    study.title,row.valueText)
                                                    ?:ClinicalReadableSummaries.hiv(
                                                        study.title,row.valueText)
                                                if(summary!=null) {
                                                    Text(summary.finding,fontSize=12.sp,
                                                        fontWeight=FontWeight.Medium,
                                                        color=abnormalColor(row.abnormal))
                                                    if(summary.comment.isNotBlank()) {
                                                        TextButton(onClick={
                                                            showSourceComment=!showSourceComment
                                                        }) {Text(if(showSourceComment)
                                                            "Hide laboratory comment"
                                                            else "Read laboratory comment",
                                                            fontSize=10.sp)}
                                                        if(showSourceComment)
                                                            Text(summary.comment,fontSize=11.sp,
                                                                color=Color(0xFF486581))
                                                    }
                                                } else {
                                                    val fungal=FungalReportSummary.extract(
                                                        study.title,row.valueText)
                                                    if(fungal.isNotEmpty())
                                                        fungal.forEach { finding ->
                                                            Text(finding.label+": "+finding.result,
                                                                fontSize=12.sp,
                                                                color=abnormalColor(row.abnormal))
                                                        }
                                                    else Text(rawValue,fontSize=12.sp,
                                                        color=abnormalColor(row.abnormal))
                                                }
                                            }
                                            // Culture provenance is displayed with the
                                            // set/bottle above; do not repeat the same
                                            // lab ID and date under its narrative.
                                            // Named table entries are extracted only from
                                            // explicit source labels. Never decode combo/cb
                                            // controls to fabricated organisms or ABO groups.
                                            val cells = when {
                                                Regex("(?i)biofire|filmarray").containsMatchIn(
                                                    study.title) ->
                                                    SourceReportTables.biofire(row.valueText)
                                                Regex("(?i)blood\\s*group|antibody\\s*screen|\\bbgt\\b")
                                                    .containsMatchIn(study.title) ->
                                                    SourceReportTables.bloodGrouping(row.valueText)
                                                else -> emptyList()
                                            }
                                            cells.forEach { cell ->
                                                Row(Modifier.fillMaxWidth(),
                                                    horizontalArrangement=Arrangement.SpaceBetween) {
                                                    Text(cell.label,fontSize=11.sp,
                                                        modifier=Modifier.weight(1f))
                                                    Text(cell.value,fontSize=11.sp,
                                                        fontWeight=FontWeight.Medium,
                                                        modifier=Modifier.weight(1f))
                                                }
                                            }
                                        }
                                    } else {
                                        Row(Modifier.fillMaxWidth(),
                                            horizontalArrangement=Arrangement.SpaceBetween,
                                            verticalAlignment=Alignment.Top) {
                                            Text(caption,fontSize=11.sp,
                                                color=if(unmapped) Color(0xFF875B22)
                                                    else Color(0xFF486581),
                                                modifier=Modifier.weight(1f)
                                                    .padding(end=8.dp))
                                            // One-line value and small reference range,
                                            // aligned without a second vertical row.
                                            Row(modifier=Modifier.weight(1.3f),
                                                verticalAlignment=Alignment.CenterVertically,
                                                horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                                                Text(rawValue,fontSize=12.sp,
                                                    color=abnormalColor(row.abnormal),
                                                    modifier=Modifier.weight(0.8f))
                                                if(ClinicalReadableSummaries.usefulReference(
                                                        row.refRange).isNotBlank()) Text(
                                                    ClinicalReadableSummaries.usefulReference(
                                                        row.refRange),
                                                    fontSize=9.sp,
                                                    color=Color(0xFF7B8794),
                                                    maxLines=1,
                                                    modifier=Modifier.weight(1f))
                                            }
                                        }
                                    }
                                    if(index<compactRows.lastIndex) HorizontalDivider(
                                        thickness=0.5.dp,color=Color(0xFFEDF1F5))
                                }
                            }
                            val pendingUrineCodes=urineCodes.filterNot { code ->
                                verifiedUrine.any {
                                    it.label==ClinicalResultsLayout.urineChemistryLabel(code)
                                }
                            }
                            // Unresolved urine codes are retained in source diagnostics.
                            if(CoagulationDisplay.isAPTTPanel(study.title)) {
                                val apttMissing=CoagulationDisplay.missingAPTTComponents(
                                    study.title,inlineRows)
                                if(apttMissing.isNotEmpty()) Text(
                                    "Not reported: "+apttMissing.joinToString(", "),
                                    fontSize=10.sp,color=Color(0xFF875B22))
                            }
                            if(CoagulationDisplay.isPTPanel(study.title)) {
                                val missing=CoagulationDisplay.missingPTComponents(
                                    study.title,inlineRows)
                                if(missing.isNotEmpty()) Text(
                                    "Not in structured data: "+missing.joinToString(", ")+
                                        ". Confirm in the original report.",
                                    fontSize=10.sp,color=Color(0xFF875B22))
                                if(CoagulationDisplay.divergentINR(inlineRows)) Text(
                                    "Multiple differing INR source values shown separately.",
                                    fontSize=10.sp,color=Color(0xFF875B22))
                            }
                            // Opaque LIS controls remain in raw source/diagnostics.
                            // Do not render technical audit disclosures as clinical results.
                        }
                    }
                    if(pickPdf) {
                        AlertDialog(onDismissRequest={pickPdf=false},
                            title={Text(if(isMicro) "Review candidate PDFs"
                                else "Select PDF")},
                            text={
                                Column {
                                    if(isMicro) Text(
                                        "Listed by investigation and available dates. These are not confirmed source matches. Verify the original specimen, lab number and reporting stage before use.",
                                        fontSize=11.sp,color=Color(0xFF875B22))
                                    LazyColumn(Modifier.heightIn(max=390.dp)) {
                                        items(candidates,key={it.url}) { report ->
                                            TextButton(onClick={
                                                pickPdf=false
                                                openReport(report.url)
                                            }) {
                                                Text(LabPanelMatrix.displayDate(
                                                    report.collectionDateTime.ifBlank{
                                                        report.date})+" · "+report.title+
                                                    if(report.labNumber.isBlank()) ""
                                                    else " · "+report.labNumber,
                                                    fontSize=11.sp)
                                            }
                                            HorizontalDivider()
                                        }
                                    }
                                }
                            },
                            confirmButton={
                                Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                                    if(isMicro) TextButton(onClick={
                                        pickPdf=false
                                        verifyMicrobiologySources(rows,candidates,
                                            current.patient.crNo)
                                    }) { Text("Verify matching") }
                                    TextButton(onClick={pickPdf=false}) {
                                        Text("Close")
                                    }
                                }
                            })
                    }
                }
            }
        }
        if(showCsv) {
            val available=csvOptions.map { it.id }.toSet()
            val chosen=selectedCsv.intersect(available)
            AlertDialog(
                onDismissRequest={showCsv=false},
                title={Text("Select results for CSV")},
                text={
                    Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Checkbox(checked=chosen.isNotEmpty() && chosen.size==available.size,
                                onCheckedChange={ all ->
                                    selectedCsv=if(all) available else emptySet()
                                })
                            Text("Select all (${available.size})",fontSize=12.sp)
                        }
                        Text("Only readable result fields are exported; unknown HIS codes " +
                            "and patient identifiers are excluded.",
                            fontSize=10.sp,color=Color(0xFF66788A))
                        LazyColumn(Modifier.heightIn(max=360.dp)) {
                            items(csvOptions,key={it.id}) { option ->
                                Row(Modifier.fillMaxWidth()
                                    .clickable {
                                        selectedCsv=if(option.id in chosen)
                                            selectedCsv-option.id else selectedCsv+option.id
                                    },
                                    verticalAlignment=Alignment.CenterVertically) {
                                    Checkbox(checked=option.id in chosen,
                                        onCheckedChange={ check ->
                                            selectedCsv=if(check) selectedCsv+option.id
                                                else selectedCsv-option.id
                                        })
                                    Text(option.title,fontSize=11.sp,
                                        modifier=Modifier.weight(1f))
                                }
                            }
                        }
                    }
                },
                confirmButton={
                    TextButton(enabled=chosen.isNotEmpty(),onClick={
                        showCsv=false
                        exportCompleteResultsCsv(current,chosen)
                    }) {Text("Export (${chosen.size})")}
                },
                dismissButton={TextButton(onClick={showCsv=false}) {
                    Text("Cancel")
                }}
            )
        }
    }

    @Composable
    private fun AllResultsScreen(current: ClinicalBundle, scroll: LazyListState,
        startInPdfs: Boolean = false) {
        var subview by remember(current.patient.crNo, startInPdfs) {
            mutableStateOf(if (startInPdfs) "Report index / PDFs" else "Investigations")
        }
        var expandedEnquiryRows by remember(current.patient.crNo) {
            mutableStateOf(setOf<Int>())
        }
        var query by remember(current.patient.crNo) { mutableStateOf("") }
        var category by remember(current.patient.crNo) { mutableStateOf("All") }
        var range by remember(current.patient.crNo) { mutableStateOf("All") }
        if (subview == "Investigations") {
            ChronologyResultsScreen(current,scroll,
                onSources={
                    subview="Report index / PDFs"
                    UiDiagnosticHistory.visit(this@MainActivity,"SOURCE_PDFS",current)
                },
                onOrders={
                    subview="Enquiry orders"
                    UiDiagnosticHistory.visit(this@MainActivity,"ENQUIRY_ORDERS",current)
                })
            return
        }
        val days = when (range) {
            "7D" -> 7L
            "30D" -> 30L
            "90D" -> 90L
            else -> null
        }
        // The former Clinical results / Original PDFs switch duplicated the
        // same episode and stranded bundled reports. Both now share one feed.
        LaunchedEffect(allResultsSourceFilter) {
            if (allResultsSourceFilter in listOf("Microbiology", "Blood bank",
                    "Metabolic", "Pathology")) {
                category = allResultsSourceFilter
                query = ""
                scroll.scrollToItem(0)
            }
        }
        val baseFeed = remember(current.results, current.reports, reportTitleEpoch) {
            UnifiedResultsFeed.baseEntries(current)
        }
        val feed = remember(baseFeed, query, category, range) {
            UnifiedResultsFeed.filterEntries(baseFeed, query, category, days)
        }
        // REST and report inventory have their own scopes: investigation
        // category filters and bulk result date filters must not hide them.
        val visibleFeed = remember(baseFeed, subview, query, feed) {
            when (subview) {
            "Enquiry orders" -> emptyList()
            "REST API" -> baseFeed.filter {
                it.report?.sourceTag?.startsWith("nims_rest_reportList") == true &&
                    (query.isBlank() || UnifiedResultsFeed.filterEntries(
                        listOf(it), query, "All", null).isNotEmpty())
            }
            "Report index / PDFs" -> baseFeed.filter { entry ->
                val report = entry.report
                if (report == null) false
                else {
                    val restOnly = report.sourceTag.startsWith("nims_rest_reportList")
                    // REST catalogue rows are integrated into the source list
                    // only when no plausible source PDF already represents
                    // that test/date. Raw REST rows remain in diagnostics.
                    val meaningful = (report.url.isNotBlank() ||
                        report.title.isNotBlank() &&
                        !report.title.equals("Investigation title unavailable", true)) &&
                        (!restOnly || SourceMetadataReview.catalogCandidates(
                            report, current.reports).isEmpty())
                    meaningful && (query.isBlank() ||
                        UnifiedResultsFeed.filterEntries(
                            listOf(entry), query, "All", null).isNotEmpty())
                }
            }
            else -> feed.filter { it.report == null }
            }
        }
        val studyCount = feed.count { it.report == null }
        val sourceCount = baseFeed.count {
            it.report != null &&
                !it.report.sourceTag.startsWith("nims_rest_reportList")
        }
        val restCount = baseFeed.count {
            it.report?.sourceTag?.startsWith("nims_rest_reportList") == true
        }
        // Keep large REST catalogues responsive while preserving access to every row.
        var restLimit by remember(current.patient.crNo, subview, query) {
            mutableStateOf(40)
        }
        val shownFeed = remember(subview, visibleFeed, restLimit) {
            if (subview == "REST API") visibleFeed.take(restLimit)
            else visibleFeed
        }
        LaunchedEffect(subview) { scroll.scrollToItem(0) }
        LazyColumn(state = scroll, modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 10.dp, top = 10.dp,
                end = 27.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                // Screen title and patient context live in the app navigation.
                // Avoid repeating a multi-line technical counter on every tab.
                Text(when (subview) {
                    "Report index / PDFs" -> "$sourceCount source index records"
                    "REST API" -> "$restCount catalogue entries"
                    "Enquiry orders" -> "${current.enquiryOrders.size} enquiry orders"
                    else -> "$studyCount investigations"
                }, fontSize = 11.sp, color = Color(0xFF486581), maxLines = 1)
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    listOf("Investigations" to "Results",
                        "Report index / PDFs" to "Source reports",
                        "Enquiry orders" to "Orders").forEach { (name, label) ->
                        FilterChip(selected = subview == name,
                            onClick = {
                                subview = name
                                query = ""
                                category = "All"
                                range = "All"
                            },
                            label = { Text(label, fontSize = 11.sp) })
                    }
                }
                if (subview == "REST API") {
                    val apiCount = current.reports.count {
                        it.sourceTag.startsWith("nims_rest_reportList")
                    }
                    val contextOnly = current.reports.count {
                        it.sourceTag == "nims_rest_reportList_context"
                    }
                    Text("Catalogue only · $contextOnly rows use verified patient context. " +
                        "Open an entry to review possible source PDFs (not specimen-linked).",
                        fontSize = 10.sp, color = Color(0xFF486581), maxLines = 2)
                }
                if (pdfTotalCount > 0 && subview == "Report index / PDFs") Text(
                    "$pdfTotalCount source PDFs · Open a report to inspect it securely",
                    fontSize = 10.sp, color = Color(0xFF66788A))
                if (subview != "Enquiry orders") OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp),
                    placeholder = { Text("Search tests, dates or reports", fontSize = 12.sp) }
                )
                if (subview == "Investigations") {
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    listOf("All", "Microbiology", "Metabolic", "Pathology",
                        "Blood bank", "Labs", "Flagged", "Raw").forEach { choice ->
                        FilterChip(selected = category == choice,
                            onClick = {
                                category = choice
                                allResultsSourceFilter = choice
                            },
                            label = { Text(choice, fontSize = 11.sp) })
                    }
                }
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    listOf("7D", "30D", "90D", "All").forEach { value ->
                        FilterChip(selected = range == value,
                            onClick = { range = value },
                            label = { Text(value, fontSize = 11.sp) })
                    }
                }
                // Provenance details are shown on expanded studies, not repeated
                // above the list where they displace clinical data.
                }
            }
            if (subview == "Enquiry orders") {
                item {
                    Text(if (current.enquiryOrders.isEmpty())
                        "No Enquiry orders imported. NIMS currently displays a " +
                            "maintenance page in the Enquiry browser. " +
                            "The separate source-report index remains available."
                    else "${current.enquiryOrders.size} imported enquiry orders · " +
                        "source identifiers preserved",
                        fontSize = 12.sp, color = Color(0xFF486581))
                    Row(horizontalArrangement=Arrangement.spacedBy(7.dp)) {
                        Button(onClick = { openEnquiryReview() }) {
                            Text(if (current.enquiryOrders.isEmpty())
                                "Check NIMS Enquiry" else "Update enquiry orders",
                                fontSize = 11.sp)
                        }
                        if(current.enquiryOrders.isEmpty()) {
                            TextButton(onClick={ subview="Report index / PDFs" }) {
                                Text("View source reports",fontSize=11.sp)
                            }
                        }
                    }
                    if(current.enquiryOrders.isEmpty()) {
                        val available=current.reports.filter { ref ->
                            !ref.sourceTag.startsWith("nims_rest_reportList") &&
                                ref.labNumber.isNotBlank() && ref.url.isNotBlank()
                        }
                        Text(available.size.toString() +
                            " original source-index entries have lab/study identifiers. " +
                            "These are reports, NOT verified Enquiry order rows.",
                            fontSize=11.sp,color=Color(0xFF486581))
                        available.take(12).forEach { report ->
                            Text(report.title+" · Lab "+report.labNumber+
                                if(report.collectionDateTime.isBlank()) ""
                                else " · Collected "+LabPanelMatrix.displayDateTime(
                                    report.collectionDateTime),
                                fontSize=10.sp,color=Color(0xFF486581))
                        }
                        if(available.size>12) Text("View Source reports for the complete index",
                            fontSize=10.sp,color=Color(0xFF66788A))
                    }
                }
                items(current.enquiryOrders.mapIndexed { index, order -> index to order },
                    key = { (index, _) -> "enquiry|$index" }) { (index, order) ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(order.testName, fontWeight = FontWeight.SemiBold)
                            Text("NIMS status: " + order.status, fontSize = 11.sp)
                            if (order.sampleNumber.isNotBlank())
                                Text("Sample No.: " + order.sampleNumber, fontSize = 11.sp)
                            if (order.labNumber.isNotBlank())
                                Text("Lab/Study No.: " + order.labNumber, fontSize = 11.sp)
                            if (order.requestDateTime.isNotBlank())
                                Text("Requested: " + order.requestDateTime, fontSize = 11.sp)
                            if (order.collectionDateTime.isNotBlank())
                                Text("Collected: " + order.collectionDateTime, fontSize = 11.sp)
                            if (order.requisitionNumber.isNotBlank())
                                Text("Requisition: " + order.requisitionNumber, fontSize = 11.sp)
                            if (order.packingListNumber.isNotBlank())
                                Text("Packing list: " + order.packingListNumber, fontSize = 11.sp)
                            if (order.packingListDate.isNotBlank())
                                Text("Packing-list date: " + order.packingListDate, fontSize = 11.sp)
                            if (order.billNumber.isNotBlank())
                                Text("Bill number: " + order.billNumber, fontSize = 11.sp)
                            if (order.department.isNotBlank())
                                Text("Department: " + order.department, fontSize = 11.sp)
                            val decision = remember(order, current.reports) {
                                EnquirySourceBridge.assess(order, current.reports)
                            }
                            if (decision.state == EnquirySourceBridge.State.VERIFIED_INDEX &&
                                decision.source != null) {
                                Text("Exact Sample/Lab identifier verified in report index",
                                    fontSize = 10.sp, color = Color(0xFF276749))
                                val source=decision.source
                                if (source?.labNumber?.isNotBlank() == true)
                                    Text("Report-index lab no.: " + source.labNumber,
                                        fontSize = 11.sp)
                                if (source?.collectionDateTime?.isNotBlank() == true)
                                    Text("Report-index collection: " + source.collectionDateTime,
                                        fontSize = 11.sp)
                            } else {
                                Text("Report-index relationship: " + decision.state.name,
                                    fontSize = 10.sp, color = Color(0xFF875B22))
                            }
                            Text("Enquiry order only: not automatically assigned " +
                                "to a Custom Sheet result or PDF.",
                                fontSize = 10.sp, color = Color(0xFF875B22))
                            TextButton(onClick = {
                                expandedEnquiryRows = if (index in expandedEnquiryRows)
                                    expandedEnquiryRows - index else expandedEnquiryRows + index
                            }) {
                                Text(if (index in expandedEnquiryRows) "Hide original Enquiry fields"
                                    else "Show original Enquiry fields")
                            }
                            if (index in expandedEnquiryRows)
                                Text(order.sourceFieldsJson, fontSize = 10.sp,
                                    color = Color(0xFF486581))
                        }
                    }
                }
            }
            if (subview != "Enquiry orders" && visibleFeed.isEmpty()) item {
                Text(if (subview == "REST API")
                    "No REST records retained. Check REST diagnostics for status and patient context."
                else if (subview == "Report index / PDFs")
                    "No report-index entries match this search."
                else "No investigations match these filters.",
                    color = Color(0xFF66788A))
            }
            items(shownFeed, key = { it.key },
                contentType = { if (it.report == null) "study"
                    else if (it.report.sourceTag.startsWith("nims_rest_reportList"))
                        "rest" else "source" }) { entry ->
                var expanded by remember(current.patient.crNo, entry.key) {
                    mutableStateOf(false)
                }
                var showCandidates by remember(current.patient.crNo, entry.key) {
                    mutableStateOf(false)
                }
                var showEntireSource by remember(current.patient.crNo, entry.key) {
                    mutableStateOf(false)
                }
                var showRawJson by remember(current.patient.crNo, entry.key) {
                    mutableStateOf(false)
                }
                val report = entry.report
                val rows = entry.rows
                // No matching work while scrolling collapsed cards. On expansion,
                // use the independently retrieved PDF index and verified PDF evidence.
                val resultLinks = remember(entry.key, current.reports, expanded,
                    reportTitleEpoch, current.patient.crNo) {
                    if (report == null && expanded)
                        ReportLinkResolver.candidates(rows, current.reports,
                            current.patient.crNo)
                    else ReportCandidates(null, emptyList())
                }
                val verifiedReport = resultLinks.verified
                val accession = ClinicalPresentation.accession(rows)
                val linkedPart = verifiedReport?.url?.let { url ->
                    ReportTitleCache.sections(url).filter { part ->
                        accession.isNotBlank() && part.header.labNumber.isNotBlank() &&
                            normalizeKey(part.header.labNumber) == normalizeKey(accession)
                    }.distinctBy { it.header.labNumber }.singleOrNull()
                }
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.fillMaxWidth().padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth().clickable { expanded = !expanded },
                            verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(entry.title.ifBlank { "Investigation title unavailable" },
                                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFF102A43))
                                Text(
                                    if (report != null) (if (report.sourceTag.startsWith("nims_rest_reportList"))
                                            "REST catalogue · "
                                        else if (report.url.isNotBlank()) "Original PDF · "
                                        else "NIMS source index (PDF unavailable) · ") +
                                        (if (entry.date == LocalDate.MIN) "date not provided"
                                         else LabPanelMatrix.displayDate(entry.date.toString()))
                                    else rows.size.toString() + " result fields · result date " +
                                        (if (entry.date == LocalDate.MIN) "date not provided"
                                         else LabPanelMatrix.displayDate(entry.date.toString())),
                                    fontSize = 10.sp, color = Color(0xFF66788A))
                            }
                            Text(if (expanded) "Collapse ↑" else "Expand ↓",
                                fontSize = 11.sp, color = Color(0xFF0B5CAB))
                        }
                        if (report == null) {
                            val summary = remember(rows) {
                                ClinicalReportRenderer.preferredRows(rows)
                                    .firstOrNull {
                                        it.valueText.isNotBlank() &&
                                            !ClinicalResultRules.isAdministrativeParameter(it.parameter)
                                    }?.valueText.orEmpty()
                            }
                            if (!expanded && summary.isNotBlank()) Text(
                                summary.replace(Regex("[\\r\\n]+"), " ").take(155) +
                                    if (summary.length > 155) "…" else "",
                                fontSize = 11.sp, maxLines = 2,
                                color = Color(0xFF486581))
                            else if (!expanded) Text(
                                "Only source-coded or technical fields; expand to review.",
                                fontSize = 10.sp, color = Color(0xFF66788A))
                            val collected = rows.firstOrNull { it.collectionDateTime.isNotBlank() }
                                ?.collectionDateTime.orEmpty()
                            val sent = rows.firstOrNull { it.sentDate.isNotBlank() }?.sentDate.orEmpty()
                            val reported = ClinicalPresentation.reportedDate(rows)
                                .ifBlank { linkedPart?.header?.reportedDate.orEmpty() }
                            if (!expanded) {
                                val known = listOfNotNull(
                                    accession.takeIf(String::isNotBlank)?.let { "Lab $it" },
                                    rows.firstOrNull()?.sampleNumber
                                        ?.takeIf(String::isNotBlank)?.let { "Sample $it" },
                                    collected.takeIf(String::isNotBlank)?.let {
                                        "Collected " + LabPanelMatrix.displayDateTime(it)
                                    },
                                    reported.takeIf(String::isNotBlank)?.let {
                                        "Reported " + LabPanelMatrix.displayDateTime(it)
                                    }
                                )
                                if (known.isNotEmpty()) Text(known.joinToString(" · "),
                                    fontSize = 10.sp, color = Color(0xFF486581),
                                    maxLines = 2)
                            } else {
                                if (accession.isNotBlank()) Text(
                                    "Lab/study no.: " + accession, fontSize = 11.sp)
                                if (collected.isNotBlank()) Text(
                                    "Collected/studied: " +
                                        LabPanelMatrix.displayDateTime(collected), fontSize = 11.sp)
                                if (sent.isNotBlank()) Text(
                                    "Sample sent: " + LabPanelMatrix.displayDateTime(sent),
                                    fontSize = 11.sp)
                                rows.firstOrNull()?.let { first ->
                                    if (first.sampleNumber.isNotBlank()) Text("Sample: " + first.sampleNumber, fontSize=11.sp)
                                    if (first.accessionNumber.isNotBlank()) Text("Accession: " + first.accessionNumber, fontSize=11.sp)
                                    if (first.specimenType.isNotBlank()) Text("Specimen: " + first.specimenType, fontSize=11.sp)
                                    if (first.laboratory.isNotBlank()) Text("Laboratory: " + first.laboratory, fontSize=11.sp)
                                    if (first.receivedDateTime.isNotBlank()) Text("Received: " + first.receivedDateTime, fontSize=11.sp)
                                    if (first.validationDateTime.isNotBlank()) Text("Validated: " + first.validationDateTime, fontSize=11.sp)
                                    if (first.requisitionDateTime.isNotBlank()) Text("Requisition: " + first.requisitionDateTime, fontSize=11.sp)
                                    if (first.sourceOrderId.isNotBlank()) Text("Order: " + first.sourceOrderId, fontSize=11.sp)
                                    if (first.reportNumber.isNotBlank()) Text("Report No: " + first.reportNumber, fontSize=11.sp)
                                    if (first.reportStage.isNotBlank()) Text("Stage: " + first.reportStage, fontSize=11.sp)
                                }
                                if (reported.isNotBlank()) Text(
                                    "Reported: " + LabPanelMatrix.displayDateTime(reported),
                                    fontSize = 11.sp)
                                // Missing metadata stays absent; avoid a repeated
                                // warning on every card. The PDF action below
                                // provides the independent provenance route.
                            }
                            val ordered = rows.firstOrNull { it.orderDate.isNotBlank() }
                                ?.orderDate.orEmpty().ifBlank {
                                    linkedPart?.header?.orderDate.orEmpty()
                                }
                            if (ordered.isNotBlank()) Text("Ordered: $ordered", fontSize = 10.sp)
                            if (expanded) {
                                val sourceDecision = remember(rows, current.reports) {
                                    SourceEventReconciliation.assess(rows, current.reports)
                                }
                                val verifiedIndex = sourceDecision.source
                                    ?.takeIf { sourceDecision.verified }
                                if (verifiedIndex != null) {
                                    HorizontalDivider()
                                    Text("Exact source-index identifiers verified",
                                        fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                                        color = Color(0xFF276749))
                                    if (verifiedIndex.labNumber.isNotBlank())
                                        Text("Lab/Study: " + verifiedIndex.labNumber,
                                            fontSize = 11.sp)
                                    if (verifiedIndex.sampleNumber.isNotBlank())
                                        Text("Sample: " + verifiedIndex.sampleNumber,
                                            fontSize = 11.sp)
                                    if (verifiedIndex.collectionDateTime.isNotBlank())
                                        Text("Source-index collection: " +
                                            verifiedIndex.collectionDateTime, fontSize = 11.sp)
                                    if (verifiedIndex.reportNumber.isNotBlank())
                                        Text("Source report no.: " + verifiedIndex.reportNumber,
                                            fontSize = 11.sp)
                                    if (verifiedIndex.reportStage.isNotBlank())
                                        Text("Source report stage: " + verifiedIndex.reportStage,
                                            fontSize = 11.sp)
                                    Text("Source-index match only. Report content is not verified; " +
                                        "the original structured result is unchanged.",
                                        fontSize = 10.sp, color = Color(0xFF486581))
                                }
                                val unlinkedSources = remember(rows, current.reports) {
                                    SourceMetadataReview.candidates(rows, current.reports)
                                }
                                if (verifiedIndex == null && unlinkedSources.isNotEmpty()) {
                                    HorizontalDivider()
                                    Text("Possible source PDF · verify specimen",
                                        fontSize = 11.sp, color = Color(0xFF875B22),
                                        fontWeight = FontWeight.SemiBold)
                                    unlinkedSources.take(3).forEach { source ->
                                        Text(source.title + " · " +
                                            LabPanelMatrix.displayDate(source.date),
                                            fontSize = 11.sp, maxLines = 2,
                                            fontWeight = FontWeight.Medium)
                                        val verifiedFields = listOfNotNull(
                                            source.labNumber.takeIf { it.isNotBlank() }?.let {
                                                "Lab: " + it
                                            },
                                            source.sampleNumber.takeIf { it.isNotBlank() }?.let {
                                                "Sample: " + it
                                            },
                                            source.collectionDateTime.takeIf { it.isNotBlank() }?.let {
                                                "Collected: " + LabPanelMatrix.displayDateTime(it)
                                            },
                                            source.reportNumber.takeIf { it.isNotBlank() }?.let {
                                                "Report: " + it
                                            }
                                        )
                                        if (verifiedFields.isNotEmpty()) Text(
                                            verifiedFields.joinToString(" · "),
                                            fontSize = 10.sp, color = Color(0xFF486581))
                                        if (source.url.isNotBlank()) TextButton(
                                            onClick = { openReport(source.url) }) {
                                            Text("Open original PDF · unverified",
                                                fontSize = 11.sp)
                                        }
                                    }
                                    if (unlinkedSources.size > 3) TextButton(onClick = {
                                        subview = "Report index / PDFs"
                                        query = entry.title
                                    }) {
                                        Text("Review all ${unlinkedSources.size} source records",
                                            fontSize = 11.sp)
                                    }
                                }
                                HorizontalDivider()
                                // Preserve even unclassified source values. Codes are
                                // labelled, never falsely interpreted or discarded.
                                val preferred = ClinicalReportRenderer.preferredRows(rows)
                                val display = if (category == "Raw" || preferred.isEmpty())
                                    rows else preferred
                                display.forEach { result ->
                                    val compact = result.numericValue?.isFinite() == true &&
                                        result.valueText.length <= 35
                                    if (compact) {
                                        Row(Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically) {
                                            Text(result.parameter.ifBlank { result.test },
                                                modifier = Modifier.weight(1f),
                                                fontSize = 11.sp,
                                                color = Color(0xFF486581), maxLines = 2)
                                            Text(ClinicalPresentation.displayValue(result) +
                                                (if (result.unit.isBlank()) ""
                                                 else " " + result.unit),
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = abnormalColor(result.abnormal))
                                        }
                                        if (result.refRange.isNotBlank())
                                            Text("Ref: " + result.refRange,
                                                fontSize = 10.sp, color = Color(0xFF66788A))
                                    } else {
                                        Text(result.parameter.ifBlank { result.test },
                                            fontSize = 11.sp, color = Color(0xFF486581),
                                            fontWeight = FontWeight.SemiBold)
                                        Text(ClinicalPresentation.displayValue(result),
                                            fontSize = 12.sp,
                                            color = abnormalColor(result.abnormal),
                                            maxLines = if (showEntireSource) Int.MAX_VALUE else 7)
                                        if (result.refRange.isNotBlank())
                                            Text("Ref: " + result.refRange, fontSize = 10.sp)
                                    }
                                }
                                if (category == "Raw") {
                                    TextButton(onClick = { showRawJson = !showRawJson }) {
                                        Text(if (showRawJson) "Hide raw JSON"
                                            else "Show original source JSON",
                                            fontSize = 11.sp)
                                    }
                                    if (showRawJson) {
                                        val rawForTest = remember(current.rawRows, entry.title) {
                                            current.rawRows.filter {
                                                it.investigation == entry.title
                                            }
                                        }
                                        rawForTest.forEach { source ->
                                            Text("Source row " + source.rowIndex, fontSize = 10.sp)
                                            Text(source.sourceJson, fontSize = 10.sp,
                                                color = Color(0xFF486581))
                                        }
                                    }
                                }
                                if (linkedPart != null) {
                                    Text("Confirmed source section · page " + linkedPart.page,
                                        fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    val extractedValues = remember(linkedPart.text) {
                                        PdfClinicalValues.parse(linkedPart.text)
                                    }
                                    extractedValues.take(25).forEach { value ->
                                        Text(value.parameter + ": " + value.value +
                                            if (value.unit.isNotBlank()) " " + value.unit else "",
                                            fontSize = 11.sp, color = Color(0xFF243B53))
                                    }
                                    Text(if (showEntireSource) linkedPart.text.take(4000)
                                         else linkedPart.text.take(900) +
                                            if (linkedPart.text.length > 900) "…" else "",
                                        fontSize = 11.sp, color = Color(0xFF486581))
                                    if (linkedPart.text.length > 900) TextButton(onClick = {
                                        showEntireSource = !showEntireSource
                                    }) { Text(if (showEntireSource) "Collapse original text"
                                        else "Read complete PDF-derived narrative") }
                                }
                            }
                            when {
                                verifiedReport != null -> TextButton(onClick = {
                                    openReport(verifiedReport.url)
                                }) { Text("Open accession-linked original PDF") }
                                resultLinks.candidates.size == 1 && !expanded -> TextButton(onClick = {
                                    openReport(resultLinks.candidates.single().url)
                                }) { Text("Review possible PDF · match unverified") }
                                resultLinks.candidates.isNotEmpty() && !expanded -> {
                                    TextButton(onClick = {
                                        showCandidates = !showCandidates
                                    }) {
                                        Text(if (showCandidates) "Hide candidate PDFs"
                                            else "Review " + resultLinks.candidates.size +
                                                " possible PDFs")
                                    }
                                    if (showCandidates) {
                                        Text("These links are not specimen verified. " +
                                            "Check accession, collection time and patient CR.",
                                            fontSize = 10.sp, color = Color(0xFF875B22))
                                        resultLinks.candidates.forEach { candidate ->
                                            TextButton(onClick = { openReport(candidate.url) }) {
                                                Text(candidate.title + " · " +
                                                    LabPanelMatrix.displayDate(candidate.date), fontSize = 11.sp)
                                            }
                                        }
                                    }
                                }
                                current.reports.any {
                                    !it.sourceTag.startsWith("nims_rest_reportList")
                                } && expanded -> TextButton(onClick = {
                                    subview = "Report index / PDFs"
                                    query = ""
                                }) {
                                    Text("Browse original NIMS PDFs · no verified match",
                                        fontSize = 11.sp)
                                }
                            }
                        } else {
                            // Parse source metadata only after expansion; dozens of
                            // index cards must not trigger PDF evidence traversal.
                            val parts = if (expanded) ReportTitleCache.sections(report.url)
                                else emptyList()
                            val header = if (expanded) ReportTitleCache.header(report.url)
                                ?.takeIf { it.crNo == current.patient.crNo } else null
                            val lab = header?.labNumber.orEmpty().ifBlank { report.labNumber }
                            val collected = header?.collectionDate.orEmpty()
                                .ifBlank { report.collectionDateTime }
                            val sent = header?.sentDate.orEmpty()
                                .ifBlank { report.sentDate }
                            val reported = header?.reportedDate.orEmpty()
                                .ifBlank { report.reportedDate }
                            val restOnly =
                                report.sourceTag.startsWith("nims_rest_reportList")
                            if (!expanded) {
                                if (restOnly) {
                                    Text("REST report date · " + LabPanelMatrix.displayDateTime(
                                        report.reportedDate.ifBlank { report.date }),
                                        fontSize = 11.sp, color = Color(0xFF486581),
                                        maxLines = 1)
                                } else {
                                    val reportSummary = listOfNotNull(
                                        report.orderDate.takeIf { it.isNotBlank() }?.let {
                                            "Requisition " + LabPanelMatrix.displayDateTime(it)
                                        },
                                        reported.takeIf { it.isNotBlank() }?.let {
                                            "Report " + LabPanelMatrix.displayDateTime(it)
                                        },
                                        report.department.takeIf { it.isNotBlank() }?.let {
                                            "Lab " + it
                                        },
                                        report.labNumber.takeIf { it.isNotBlank() }?.let {
                                            "Study " + it
                                        }
                                    )
                                    if (reportSummary.isNotEmpty()) Text(
                                        reportSummary.joinToString(" · "), fontSize = 10.sp,
                                        color = Color(0xFF486581), maxLines = 3)
                                    if (report.url.isNotBlank()) TextButton(
                                        onClick = { openReport(report.url) }) {
                                        Text("View original report", fontSize = 11.sp)
                                    }
                                }
                            } else {
                                if (restOnly) {
                                    Text("NIMS REST catalogue · not specimen verified",
                                        fontSize = 10.sp, color = Color(0xFF66788A))
                                    if (report.sourceOrderId.isNotBlank()) Text(
                                        "Requisition ID: " + report.sourceOrderId,
                                        fontSize = 11.sp, color = Color(0xFF486581))
                                }
                                if (lab.isNotBlank()) Text("Lab/study: " + lab,
                                    fontSize = 11.sp)
                                val identifiedSample = header?.sampleNumber.orEmpty()
                                    .ifBlank { report.sampleNumber }
                                if (identifiedSample.isNotBlank()) Text(
                                    "Sample: " + identifiedSample, fontSize = 11.sp)
                                if (report.sourceSampleLabText.isNotBlank()) Text(
                                    "Original sample/lab: " + report.sourceSampleLabText,
                                    fontSize = 11.sp)
                                if (report.department.isNotBlank()) Text(
                                    "Laboratory: " + report.department, fontSize = 11.sp)
                                if (report.reportNumber.isNotBlank()) Text(
                                    "Report no.: " + report.reportNumber, fontSize = 11.sp)
                                if (report.reportStage.isNotBlank()) Text(
                                    "Stage: " + report.reportStage, fontSize = 11.sp)
                                if (collected.isNotBlank()) Text(
                                    "Collected: " + LabPanelMatrix.displayDateTime(collected),
                                    fontSize = 11.sp)
                                if (sent.isNotBlank()) Text(
                                    "Sent: " + LabPanelMatrix.displayDateTime(sent),
                                    fontSize = 11.sp)
                                if (reported.isNotBlank()) Text(
                                    (if (restOnly) "REST report date: " else "Reported: ") +
                                        LabPanelMatrix.displayDateTime(reported),
                                    fontSize = 11.sp)
                                if (!restOnly && lab.isBlank() && collected.isBlank() &&
                                    reported.isBlank()) Text(
                                    "No accession or timing metadata in this index row. " +
                                        "Open the original PDF when available.",
                                    fontSize = 10.sp, color = Color(0xFF66788A))
                            }
                            if (expanded && restOnly) {
                                val catalogCandidates = remember(report.id, current.reports) {
                                    SourceMetadataReview.catalogCandidates(report, current.reports)
                                }
                                HorizontalDivider()
                                Text("Original PDF inventory · independent NIMS source",
                                    fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                if (catalogCandidates.isEmpty()) {
                                    Text("No matching candidate in the source PDF index.",
                                        fontSize = 10.sp, color = Color(0xFF66788A))
                                    TextButton(onClick = {
                                        subview = "Report index / PDFs"
                                        query = ""
                                    }) {
                                        Text("Browse all original PDFs", fontSize = 11.sp)
                                    }
                                } else {
                                    Text("${catalogCandidates.size} possible source PDFs. " +
                                        "Title/date proximity is NOT specimen verification.",
                                        fontSize = 10.sp, color = Color(0xFF875B22))
                                    catalogCandidates.forEach { candidate ->
                                        TextButton(onClick = { openReport(candidate.url) }) {
                                            Text(candidate.title + " · " +
                                                LabPanelMatrix.displayDate(candidate.date) +
                                                " · review accession", fontSize = 11.sp)
                                        }
                                    }
                                }
                            }
                            if (expanded && !restOnly) {
                                HorizontalDivider()
                                val uniqueAccessions = parts.map {
                                    it.header.labNumber
                                }.filter(String::isNotBlank).distinct()
                                if (uniqueAccessions.isNotEmpty()) Text(
                                    uniqueAccessions.size.toString() +
                                        " explicitly labelled lab/study accession(s) " +
                                        "inside this source PDF: " +
                                        uniqueAccessions.joinToString(", "),
                                    fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                val associated = current.results.filter { result ->
                                    result.labNumber.isNotBlank() &&
                                        uniqueAccessions.any { labNo ->
                                            normalizeKey(result.labNumber) ==
                                                normalizeKey(labNo)
                                        }
                                }.map { it.test }.distinct()
                                if (associated.isNotEmpty()) Text(
                                    "Structured tests sharing this accession (not " +
                                        "automatically verified against PDF sections): " +
                                        associated.joinToString(" · "),
                                    fontSize = 11.sp, color = Color(0xFF875B22))
                                if (parts.isEmpty()) {
                                    Text("Source PDF not indexed yet.",
                                        fontSize = 10.sp, color = Color(0xFF66788A))
                                } else {
                                    val visibleParts = if (showEntireSource) parts else parts.take(3)
                                    visibleParts.forEach { part ->
                                        HorizontalDivider()
                                        Text("PDF page " + part.page +
                                            if (part.title.isNotBlank()) " · " + part.title else "",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold)
                                        Text("Study type: " + part.kind.name.replace('_',' '),
                                            fontSize=10.sp,color=Color(0xFF486581))
                                        if(part.reportStage.isNotBlank()) Text(
                                            "Report stage: " + part.reportStage,fontSize=10.sp)
                                        if (part.header.labNumber.isNotBlank()) Text(
                                            "Lab/study: " + part.header.labNumber, fontSize = 10.sp)
                                        if (part.sampleNumber.isNotBlank()) Text(
                                            "Sample: " + part.sampleNumber,fontSize=10.sp)
                                        if (part.specimen.isNotBlank()) Text(
                                            "Specimen: " + part.specimen,fontSize=10.sp)
                                        if (part.header.collectionDate.isNotBlank()) Text(
                                            "Collected: " + part.header.collectionDate,fontSize=10.sp)
                                        if (part.header.sentDate.isNotBlank()) Text(
                                            "Sent: " + part.header.sentDate,fontSize=10.sp)
                                        if (part.header.reportedDate.isNotBlank()) Text(
                                            "Reported: " + part.header.reportedDate,fontSize=10.sp)
                                        val sourceValues = remember(part.text) {
                                            PdfClinicalValues.parse(part.text)
                                        }
                                        if (sourceValues.isNotEmpty()) {
                                            Text(sourceValues.size.toString() +
                                                " named PDF-derived laboratory values",
                                                fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                            sourceValues.take(if (showEntireSource) 100 else 8)
                                                .forEach { value ->
                                                    Text(value.parameter + ": " + value.value +
                                                        if (value.unit.isNotBlank()) " " + value.unit else "",
                                                        fontSize = 11.sp)
                                                }
                                        }
                                        Text(if (showEntireSource) part.text.take(4000)
                                            else part.text.take(450) +
                                                if (part.text.length > 450) "…" else "",
                                            fontSize = 11.sp, color = Color(0xFF486581))
                                    }
                                    if (parts.size > 3 || parts.any { it.text.length > 450 }) {
                                        TextButton(onClick = {
                                            showEntireSource = !showEntireSource
                                        }) {
                                            Text(if (showEntireSource) "Collapse PDF text"
                                                else "Show longer PDF excerpts (" + parts.size +
                                                    " sections)")
                                        }
                                    }
                                }
                            }
                            if (expanded && report.url.isNotBlank()) {
                                TextButton(onClick = { openReport(report.url) }) {
                                    Text("View original PDF", fontSize = 11.sp)
                                }
                            }
                            if (expanded && report.sourceRow.isNotBlank()) {
                                TextButton(onClick = { showEntireSource = !showEntireSource }) {
                                    Text(if (showEntireSource) "Hide complete original source record"
                                        else if (report.sourceTag.startsWith("nims_rest_reportList"))
                                            "Show complete REST record"
                                        else "Show complete source index row")
                                }
                                if (showEntireSource) Text(report.sourceRow,
                                    fontSize = 10.sp, color = Color(0xFF486581))
                            }
                        }
                    }
                }
            }
            if (subview == "REST API" && visibleFeed.size > shownFeed.size) {
                item {
                    TextButton(onClick = { restLimit += 40 },
                        modifier = Modifier.fillMaxWidth()) {
                        Text("Load next 40 catalogue rows · " +
                            "${shownFeed.size} of ${visibleFeed.size} shown")
                    }
                }
            }
        }
    }

    @Composable
    private fun ResultRow(row: LabResult) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(end = 20.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(row.parameter.ifBlank { row.test }, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = Color(0xFF243B53))
                if (row.parameter.isNotBlank() && row.test.isNotBlank()) {
                    Text(row.test, fontSize = 11.sp, color = Color(0xFF829AB1))
                }
                if (row.refRange.isNotBlank()) Text("Ref: ${row.refRange}", fontSize = 10.sp, color = Color(0xFF9AA8B5))
            }
            Column(
                modifier = Modifier.widthIn(max = 118.dp),
                horizontalAlignment = Alignment.End
            ) {
                Text(
                    row.valueText + if (row.unit.isNotBlank()) " ${row.unit}" else "",
                    fontWeight = FontWeight.Bold,
                    color = abnormalColor(row.abnormal)
                )
                Text(LabPanelMatrix.displayDate(row.date),
                    fontSize = 10.sp, color = Color(0xFF829AB1))
            }
        }
    }

    private fun tabLabel(tab: ResultsTab): String = when (tab) {
        ResultsTab.OVERVIEW -> "Overview"
        ResultsTab.RECENT -> "Last 7 days"
        ResultsTab.ID -> "ID focus"
        ResultsTab.LABS -> "Labs"
        ResultsTab.MICROBIOLOGY -> "Microbiology"
        ResultsTab.TRENDS -> "Trends"
        ResultsTab.ALL -> "All results"
        ResultsTab.PDFS -> "PDFs"
    }

    private fun isMicro(row: LabResult): Boolean {
        // Source narrative may mention earlier cultures/PCR in radiology or
        // pathology history. Classify by investigation identity, not prose.
        return ClinicalReportRenderer.isMicrobiologyInvestigation(row.test)
    }

    private fun normalizeKey(value: String): String = value.lowercase().replace(Regex("[^a-z0-9]+"), "")

    @Composable
    private fun abnormalColor(flag: String): Color {
        val value = flag.lowercase()
        return when {
            "critical" in value -> Color(0xFFB71C1C)
            value == "h" || "high" in value -> Color(0xFFC62828)
            value == "l" || "low" in value -> Color(0xFF1565C0)
            else -> Color(0xFF102A43)
        }
    }

    override fun onDestroy() {
        cancelTimeout()
        handler.removeCallbacksAndMessages(null)
        cancelCatalogue()
        catalogueWorker.shutdownNow()
        worker.shutdownNow()
        inventoryWorker.shutdownNow()
        diagnosticsWorker.shutdownNow()
        pdfEvidenceWorker.shutdownNow()
        pdfIndexSelection = ""
        engine.destroy()
        super.onDestroy()
    }
}
