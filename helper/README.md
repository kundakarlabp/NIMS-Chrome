# NIMS Fast Summary Helper

Local FastAPI parser service for the NIMS Fast Summary Chrome extension.

V2 safety behavior:

- Raw PDFs are parsed in memory only.
- `row-1`/`row-2` style generated IDs are not trusted as cache keys.
- Parsed JSON cache uses report bytes when available.
- Login/session-expired HTML is rejected instead of parsed.
- AI interpretation remains disabled/rule-based for the MVP.

## Run

```powershell
cd helper
python -m venv .venv
.venv\Scripts\activate
pip install -r requirements.txt
uvicorn main:app --host 127.0.0.1 --port 8765
```

Check:

```powershell
curl.exe http://127.0.0.1:8765/health
```

Expected response:

```json
{"ok": true}
```

## Endpoints

- `GET /health`
- `POST /parse-report`
- `POST /summarize`
- `POST /clear-cache`

Raw PDFs are parsed in memory only. The cache stores parsed JSON in `cache.db`; it does not store raw PDFs.

## OCR and AI

OCR is disabled by default because it is slower and may require extra local dependencies. AI interpretation is not required for the MVP. If an API key is configured in the environment later, only de-identified structured JSON should be sent outside the machine.


## Direct ChatGPT retrieval

The existing local helper also supports a read-only, loopback-only ChatGPT MCP bridge. It uses the already authenticated Chrome connector and does not require another website, public hosting, or a cloud patient-data relay. Setup, Secure MCP Tunnel configuration, supported ChatGPT plans, and source-PDF identity rules are documented in [CHATGPT_LOCAL_MCP.md](CHATGPT_LOCAL_MCP.md).
