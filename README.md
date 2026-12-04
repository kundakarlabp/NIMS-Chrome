# NIMS Results — Desktop Connector and Native Android App

This repository contains the Chrome connector for the desktop NIMS Results Dashboard and the independent native Android client under `android-native/`. Both use authenticated NIMS HIS retrieval and must preserve source provenance.

## Live dashboard

https://nims-results-cockpit-ne5nig.v2.appdeploy.ai/

## Canonical flow

```text
Dashboard
   ↓
Chrome connector
   ↓
manual clinician NIMS login / CAPTCHA
   ↓
authenticated NIMS session
   ├─ REST reportList discovery first
   │    └─ verified NIMS report fetch + parser
   └─ existing CR-wise browser bridge fallback
        └─ proven direct-report processor + parser
   ↓
canonical structured results
   ↓
Dashboard
```

The REST endpoint is an optimization layered on top of the existing working bridge. It does not replace authentication and it does not bypass CAPTCHA.

## Repository boundaries

- The deployed `appdeploy.ai` dashboard frontend is not included here; desktop dashboard code/deployment must be independently identified and verified.
- The Chrome connector and native Android client are separate runtimes. Do not assume their builds or retrieval results are identical.
- There is no mobile relay/pairing workflow, side-panel product, Chrome Web Store publishing workflow, or shared backend authentication bypass. A local-only ChatGPT MCP tool bridge is supported through the existing extension and loopback helper; it does not expose a public endpoint or upload patient data to a separate cloud relay.

## Runtime components

- `extension/src/dashboardBridge.js`: dashboard ↔ extension contract.
- `extension/src/nimsSessionBridge.js`: authenticated NIMS session, CR navigation and dashboard bridge.
- `extension/src/nimsRestApi.js`: HBIMS reportList adapter and safe NIMS report URL/token policy.
- `extension/src/navigationCore.js`: NIMS navigation/report-row logic.
- `extension/src/contentUtils.js` + `contentScript.js`: the proven report processor used only by the fallback path; its old toolbar UI is disabled.
- `helper/`: deterministic report parser used by the proven retrieval path.

## Routine use

1. Keep the validated connector loaded in Chrome.
2. Start the existing local PDF helper on 127.0.0.1:8765.
3. Open the NIMS Results Cockpit dashboard.
4. Click **Connect NIMS**.
5. Complete NIMS login and CAPTCHA manually. If a CR request started while logged out, the same CR resumes automatically after login.
6. Enter the 15-digit CR and click **Get results**.
7. The connector retrieves structured Custom Sheet values first, enriches them with the report inventory, and uses REST/browser report parsing only as bounded fallbacks.
8. For direct ChatGPT retrieval, configure the local MCP connection described in [CHATGPT_LOCAL_MCP.md](helper/CHATGPT_LOCAL_MCP.md). ChatGPT can retrieve by CR or by a pasted NIMS PRINTREPORT link plus CR. Original PDF text is returned only after the PDF's own CR is verified.

## Development validation

```bash
npm ci
npm test
pip install -r helper/requirements-dev.txt
PYTHONPATH=helper python -m pytest -q tests/test_parsers.py tests/test_remote_helper.py tests/test_chatgpt_bridge.py
```

## Native Android app

- Sources: `android-native/app/src/main/`; Gradle project: `android-native/`.
- Clinical ingestion: `BulkParser.kt` retains source rows, distinct accession/specimen/report identifiers, and source-scoped observation identity.
- Report inventory: `ReportRepository.kt` keeps New table Report No. and source document metadata distinct; matching by title/date alone is not identity verification.
- Source links: `ReportLinkResolver.kt` requires PDF-derived CR and accession evidence to mark automatic association verified. Inventory-only matches remain suggestions.
- PDFs: `PdfSourceEvidence.kt` indexes multiple report sections while keeping original PDFs available. The runtime deliberately does not prefetch every PDF, to limit memory/network load.
- Build: GitHub Actions runs unit tests, lint, and `assembleDebug`. Successful builds upload a debug APK artifact. The APK is **not** a reproducible production-signed release; debug signatures may differ between runners.

## Release verification and known limits

Unit tests and a valid APK archive do not prove that a particular phone runs the latest commit, that all NIMS HIS sources were captured, or that the deployed desktop dashboard uses this model. Capture installed version/build provenance and perform an authenticated same-CR reconciliation before declaring clinical end-to-end completeness. Track Enquiry rows, raw Custom Sheet cells, structured observations, inventory rows, received PDFs, rendered PDFs and fully identity-verified PDFs independently. Never infer completeness from a nonempty result set.
