package org.kundakarlab.nimsresults

import android.util.JsonReader
import android.util.JsonToken
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.StringReader
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit

/** User-selected original PDFs. This client never uses WebView cookies. */
internal object SelectedRestPdf {
    data class Candidate(val requisition: String, val title: String, val date: String)
    data class Catalogue(val candidates: List<Candidate>, val payload: Any)
    private val crPattern = Regex("""[0-9]{15}""")
    private val reqPattern = Regex("""[A-Za-z0-9][A-Za-z0-9._/-]{0,127}""")
    private val reqLabel = Regex(
        """(?i)\b(?:req\s*d\s*no\.?|req(?:uisition)?\s*(?:no\.?|number|#)|request\s*(?:no\.?|number|#))\s*[:=\-]?\s*([A-Za-z0-9][A-Za-z0-9._/-]{0,127})(?![A-Za-z0-9._/-])"""
    )
    private val crKeys = setOf("crno", "crnumber", "patientcrno", "patientcrnumber", "patcrno")
    private val reqKeys = setOf("reqdno", "requisitionno", "requisitionnumber")
    private const val MAX_BYTES = 8 * 1024 * 1024
    private const val MAX_CANDIDATES = 500
    private val client by lazy {
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .callTimeout(40, TimeUnit.SECONDS).build()
    }

    private val catalogueClient by lazy {
        client.newBuilder().callTimeout(8, TimeUnit.SECONDS).build()
    }

    fun validCr(cr: String) = crPattern.matches(cr)
    fun validReq(req: String) = reqPattern.matches(req) && ".." !in req

    private fun canonical(key: String) =
        key.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "")

    fun catalogue(cr: String, registerCall: (okhttp3.Call) -> Unit = {}): Catalogue {
        require(validCr(cr))
        val json = get(NimsUrls.REPORT_LIST_API, cr, null, 1024 * 1024, registerCall)
        return parseCatalogue(json, cr)
    }

    internal fun parseCatalogue(json: String, cr: String): Catalogue {
        require(validCr(cr))
        val payload = if (json.trimStart().startsWith("[")) JSONArray(json) else JSONObject(json)
        // A catalogue without an echoed CR is only a candidate list, never verified clinical data.
        fun assertCr(obj: JSONObject) {
            if (!obj.keys().asSequence().filter { canonical(it) in crKeys }
                    .all { obj.opt(it)?.toString() == cr }) {
                throw IdentityMismatchException("Conflicting catalogue patient identity")
            }
        }
        if (payload is JSONObject) {
            assertCr(payload)
            for (key in listOf("patient", "patientDetails", "patient_details", "data")) {
                payload.optJSONObject(key)?.let(::assertCr)
            }
        }
        val rows = RestReportDiagnostics.bestArray(payload)
        require(rows.length() < MAX_CANDIDATES) { "Catalogue is too large for unique selection" }
        val candidates = (0 until rows.length()).mapNotNull { ix ->
            val row = rows.optJSONObject(ix) ?: return@mapNotNull null
            assertCr(row)
            val keys = row.keys().asSequence().filter { it.equals("reqdno", true) }.toList()
            if (keys.size != 1) return@mapNotNull null
            val req = row.opt(keys.single())?.toString().orEmpty()
            if (!validReq(req)) return@mapNotNull null
            fun field(key: String): String = row.keys().asSequence()
                .firstOrNull { it.equals(key, true) }
                ?.let { row.optString(it, "").replace(Regex("""\s+"""), " ").trim().take(100) }
                .orEmpty()
            Candidate(req, field("testname").ifBlank { "Investigation" }, field("reportdate"))
        }
        val multiplicity = candidates.groupingBy { it.requisition }.eachCount()
        return Catalogue(candidates.filter { multiplicity[it.requisition] == 1 }, payload)
    }

    fun fetch(cr: String, req: String): ByteArray {
        require(validCr(cr) && validReq(req))
        val json = get(NimsUrls.REPORT_LIST_API.substringBeforeLast("/") + "/reportData",
            cr, req, 2 * MAX_BYTES + 65536)
        val encoded = JsonReader(StringReader(json)).use { reader ->
            val wrapped = reader.peek() == JsonToken.BEGIN_ARRAY
            if (wrapped) reader.beginArray()
            reader.beginObject()
            var pdf: String? = null
            val seen = mutableSetOf<String>()
            while (reader.hasNext()) {
                val key = reader.nextName()
                require(seen.add(canonical(key))) { "Ambiguous PDF response" }
                when {
                    key == "PDFDATA" -> {
                        require(reader.peek() == JsonToken.STRING)
                        pdf = reader.nextString()
                    }
                    canonical(key) in crKeys -> require(reader.nextString() == cr)
                    canonical(key) in reqKeys -> require(reader.nextString() == req)
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            if (wrapped) reader.endArray()
            require(reader.peek() == JsonToken.END_DOCUMENT)
            requireNotNull(pdf)
        }
        val blob = encoded.removePrefix("data:application/pdf;base64,")
            .filterNot { it == ' ' || it == '\t' || it == '\r' || it == '\n' }
        require(blob.isNotEmpty() && blob.length <= 4 * ((MAX_BYTES + 2) / 3))
        return Base64.getDecoder().decode(blob).also {
            require(it.size <= MAX_BYTES && it.size >= 5 &&
                it.copyOfRange(0, 5).contentEquals("%PDF-".toByteArray(Charsets.US_ASCII)))
        }
    }

    fun verifiedIdentity(pages: List<String>, cr: String, req: String): Boolean =
        validCr(cr) && validReq(req) && pages.isNotEmpty() &&
            pages.all { PdfSourceEvidence.patientCrs(listOf(it)) == setOf(cr) } &&
            pages.flatMap { page -> reqLabel.findAll(page).map { it.groupValues[1] }.toList() }
                .toSet() == setOf(req)

    private fun get(endpoint: String, cr: String, req: String?, max: Int,
        registerCall: (okhttp3.Call) -> Unit = {}): String {
        val url = endpoint.toHttpUrl().newBuilder()
            .addQueryParameter("crNo", cr)
            .addQueryParameter("hosCode", NimsUrls.HOSPITAL_CODE)
            .apply { if (req != null) addQueryParameter("reqDNo", req) }
            .build()
        val call = (if (req == null) catalogueClient else client).newCall(Request.Builder().url(url).header("Accept", "application/json").build())
        registerCall(call)
        call.execute().use { response ->
                if (response.code == 401 || response.code == 403) {
                    throw AuthenticationRequiredException()
                }
                require(response.isSuccessful) { "Selected PDF service unavailable" }
                val stream = requireNotNull(response.body).source()
                // Request one byte over the cap so a truncated response cannot masquerade as complete.
                require(!stream.request(max.toLong() + 1) && stream.buffer.size <= max)
                return stream.readUtf8()
            }
    }
}
