# NIMS Results — local ChatGPT MCP connection

## Purpose

Expose the existing authenticated NIMS Results Chrome connector to ChatGPT without building another website, deploying a public API, or uploading a second copy of patient data to a cloud relay.

The local bridge uses:

1. The existing NIMS Results Cockpit dashboard tab.
2. The existing Chrome extension's structured Custom Sheet → report inventory → REST/browser fallback retrieval.
3. The existing FastAPI helper on `127.0.0.1:8765`.
4. A read-only stdio MCP server.
5. OpenAI Secure MCP Tunnel, which makes the local MCP server available to supported ChatGPT clients without exposing the helper to the public internet.

The extension remains the only component that accesses NIMS. The MCP server does not receive NIMS cookies, passwords, CAPTCHA values, or direct NIMS credentials.

## Data flow

- ChatGPT calls `fetch_nims_results(cr_number)`.
- The MCP server creates a short-lived, in-memory job in the local helper.
- The dashboard extension polls the local helper and claims the job.
- The existing `fetchCrForDashboard` pipeline retrieves the CR through the authenticated browser session.
- The returned bundle must carry the exact requested CR and `patient.provenance.identityVerified === true`.
- The local helper stores the bundle in memory for up to ten minutes and returns it to the MCP server.
- Original NIMS report URLs and `PRINTREPORT` tokens are removed from the ChatGPT result.
- `fetch_nims_original_report(source_job_id, report_id)` requests one report on demand. The extension fetches the original PDF with the existing NIMS session. The helper extracts text and releases it to ChatGPT only if the PDF itself contains a uniquely labelled matching 15-digit CR.

No ChatGPT job, PDF bytes, report URL, NIMS cookie, or patient result is written to a new database. The helper's existing optional PDF parser cache remains unchanged.

## Local setup (Linux)

Use the same computer and Chrome profile that already has the NIMS Results extension.

### 1. Install helper dependencies

From the repository root:

```bash
cd helper
python3 -m venv .venv
source .venv/bin/activate
python -m pip install --upgrade pip
python -m pip install -r requirements.txt
```

### 2. Start the existing local helper

In terminal 1:

```bash
cd /absolute/path/to/NIMS-Chrome/helper
source .venv/bin/activate
uvicorn main:app --host 127.0.0.1 --port 8765
```

Confirm:

```bash
curl --fail http://127.0.0.1:8765/health
```

The helper must bind to loopback (`127.0.0.1`), not `0.0.0.0`.

### 3. Install the desktop connector update

Install the validated NIMS Results Connector 0.6.11 build. Open the existing NIMS Results Cockpit tab and keep it open. The extension polls the local helper only from that dashboard tab.

The existing helper setting must be **Local**. Remote helper mode is intentionally not supported by this ChatGPT bridge.

### 4. Configure Secure MCP Tunnel

There is no need to create or deploy a separate website or ChatGPT Site for this workflow. Add the private MCP server directly in ChatGPT Plugins using the Secure MCP Tunnel connection.

First install OpenAI's tunnel-client from Platform tunnel settings or the official release, then check `tunnel-client help quickstart`.

Create a separate MCP virtual environment so the MCP SDK does not upgrade the existing PDF helper's pinned Pydantic/FastAPI dependencies:

```bash
cd /absolute/path/to/NIMS-Chrome/helper
python3 -m venv .venv-mcp
source .venv-mcp/bin/activate
python -m pip install --upgrade pip
python -m pip install -r requirements-mcp.txt
```

Create a private tunnel in OpenAI Platform settings and obtain its `tunnel_id` and runtime API key. Associate it with the ChatGPT workspace that will use the connector. The tunnel operator needs Tunnels Read + Use; tunnel creation/editing requires Tunnels Read + Manage. Keep the API key in a local environment variable or secret manager; never paste it into ChatGPT or commit it to the repository.

In terminal 2, from the helper directory with the MCP virtual environment active:

```bash
export CONTROL_PLANE_API_KEY='ENTER_LOCALLY'
tunnel-client init \
  --sample sample_mcp_stdio_local \
  --profile nims-results \
  --tunnel-id 'ENTER_TUNNEL_ID' \
  --mcp-command "/absolute/path/to/NIMS-Chrome/helper/.venv-mcp/bin/python /absolute/path/to/NIMS-Chrome/helper/chatgpt_mcp.py"

tunnel-client doctor --profile nims-results --explain
tunnel-client run --profile nims-results
```

Keep both the helper and tunnel-client processes running. Do not expose port 8765 to the internet.

Official guide: https://developers.openai.com/api/docs/guides/secure-mcp-tunnels

### 5. Connect ChatGPT

In ChatGPT web, open Plugins, select `+`, then **Add custom MCP server**. Choose **Tunnel**, select the tunnel created above, review the tools and permissions, and create the private connection.

Custom MCP access is plan/workspace dependent. As checked on 14 December 2026, OpenAI's Help Center documents custom MCP server connections on ChatGPT web for Business and Enterprise/Edu, subject to workspace permissions. Do not assume Free, Plus, or Pro can create this connection. Check that **Add custom MCP server** is actually available in the intended account/workspace before creating a tunnel or changing subscriptions. See: https://help.openai.com/en/articles/12584461-connecting-custom-mcp-servers-in-chatgpt

A local Codex MCP configuration or the Responses API through a private tunnel may support development/testing where authorized, but neither installs a tool into ordinary ChatGPT web/mobile conversations. Do not create a public endpoint or another clinical database to work around account eligibility.

## Available ChatGPT tools

| Tool | Function |
|---|---|
| `get_nims_connection_status` | Checks local helper, dashboard extension heartbeat and NIMS session state |
| `fetch_nims_results` | Fetches the complete available structured result bundle by 15-digit CR |
| `get_nims_request_status` | Collects a pending request after manual NIMS login or a long retrieval |
| `fetch_nims_original_report` | Fetches one report from the returned inventory and releases extracted text only after PDF CR verification |
| `fetch_nims_report_from_link` | Fetches a supplied NIMS PRINTREPORT link plus CR, after host allowlisting and PDF identity verification |

Example prompt:

> Fetch NIMS results for CR 123456789012345. Show the result values, dates, units, flags, report inventory and any missing or ambiguous mappings.

For original-report cross-checking:

> Fetch the original report with report ID report-id from NIMS request job-id and compare it with the structured result.

For a report link copied from NIMS:

> Fetch this NIMS report link for CR 123456789012345 and verify the PDF identity before extracting its contents: [paste the NIMS PRINTREPORT link].

## Important boundaries

- The clinician must complete NIMS login and CAPTCHA manually. An expired session opens the existing login flow; the connector resumes after authentication.
- A CR number is not treated as an access credential.
- The structured Custom Sheet result and report inventory are different source types. A catalogue entry is never treated as a laboratory value.
- The requested CR echo is not sufficient. The existing connector must verify the patient banner and the returned bundle's identity provenance.
- Original PDF text is released only when the PDF itself contains one unique, matching labelled 15-digit CR. Missing or conflicting identity means the PDF text is withheld.
- Direct links must use the exact allowlisted NIMS PRINTREPORT host/path and include its report reference. Other NIMS pages or generic URLs are rejected; use the existing dashboard's authenticated report workflow for those.
- A user-supplied PRINTREPORT link may contain a bearer-like fileName token. When using the direct-link tool, that URL is necessarily included in the ChatGPT tool request. Prefer CR-based retrieval when you want to avoid putting the report token in the conversation; the extension then retrieves report URLs locally.
- OCR is not performed. Scanned PDFs may remain unverified.
- Jobs and report bytes are held in memory only, with a ten-minute expiry. The MCP client must remain local.
- ChatGPT receives the patient data requested by the clinician. Use only with institutional authorization and in accordance with applicable patient-data and AI-use policies.

## Activation acceptance gates

Complete these in order using an institutionally approved test record, not an arbitrary production CR. Record pass/fail and a redacted error category only; do not copy CRs, report URLs, PDFs, cookies, credentials or result values into GitHub or operational logs.

| Gate | Required evidence | Stop condition |
|---|---|---|
| Account | Intended ChatGPT web workspace permits Add custom MCP server; institution authorizes patient-data processing | Missing workspace or institutional permission |
| Local runtime | Helper `/health` succeeds on loopback; extension 0.6.11 or a validated successor is installed; dashboard tab open; helper mode Local | Helper unreachable or connector absent |
| Tunnel | `tunnel-client doctor --profile nims-results --explain` succeeds; local admin UI confirms readiness and polling; tunnel associated with intended workspace | Tunnel permissions or readiness failure |
| MCP | ChatGPT discovers the five expected tools; `get_nims_connection_status` returns without requesting patient data | Tool discovery or connection failure |
| NIMS session | Clinician authenticates manually; session state is verified | Login or CAPTCHA pending |
| Structured retrieval | Approved test CR matches independently verified patient identity; compare values, units, flags, timestamps and specimen/accession identifiers against NIMS | Any patient mismatch, missing critical value or unsupported field mapping |
| Original report | Retrieve a verified report ID from the same result job; compare PDF text against structured results and source identifiers | Missing/mismatched CR, inaccessible report, ambiguous specimen or scanned PDF without readable identity |
| Dashboard | Verify event receipt **and actual persistence** in the authorized consultation record; reload and check the record; repeat retrieval and check for duplicate or wrong-patient entries | Event forwarding alone, missing persistence or duplicate/misassigned data |
| Recovery | Expired authentication resumes only after manual login; wrong or unreadable CR is withheld; disconnected helper/tunnel fails without leaking data | Silent failure or identity bypass |

The MCP tools do not write to NIMS. However, structured result retrieval forwards the existing dashboard event; the receiving dashboard may update clinical records. Treat this as a potential downstream write and verify its behavior and authorization before routine use. Existing dashboard source is outside this repository. Do not infer persistence from delivery of the event.

The local tunnel is a private transport, not a guarantee of zero retention in ChatGPT. Institutionally approved account/workspace, access controls, audit and patient-data handling remain mandatory. Until all gates pass, classify the deployment as software-validated but clinically unverified.

## Validation

Synthetic tests cover local authorization, request queueing, manual-auth resumption, CR mismatch rejection, source URL allowlisting, original PDF CR verification, memory-only retention and token-file creation.

CI validation is not a substitute for a consented live NIMS retrieval test. Before clinical use, verify one known CR with a Custom Sheet, one report inventory, and one original PDF in the actual authenticated NIMS session.
