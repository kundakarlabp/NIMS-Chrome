"""Pure MCP response shaping; deliberately independent of FastAPI and the MCP SDK."""
from __future__ import annotations

import copy
import re
from typing import Any


def safe_bundle(bundle: dict[str, Any]) -> dict[str, Any]:
    """Recursively remove signed URLs/tokens while retaining availability flags."""
    result = copy.deepcopy(bundle)
    def clean(value: Any) -> Any:
        if isinstance(value, list):
            return [clean(item) for item in value]
        if not isinstance(value, dict):
            return value
        output: dict[str, Any] = {}
        source_available = False
        for key, item in value.items():
            normalized = re.sub(r"[^a-z0-9]", "", str(key).lower())
            sensitive = (
                "url" in normalized
                or "href" in normalized
                or "token" in normalized
                or "filename" in normalized
                or normalized == "file"
                or ("link" in normalized and isinstance(item, str) and item.lower().startswith(("http://", "https://")))
            )
            if sensitive:
                source_available = source_available or bool(item)
                continue
            output[key] = clean(item)
        if source_available:
            output["original_document_available"] = True
        return output

    return clean(result)


def present_job_status(data: dict[str, Any], job_id: str) -> dict[str, Any]:
    status = data.get("status", "unknown")
    if status == "completed" and isinstance(data.get("result"), dict):
        result = data["result"]
        if "identity_status" in result and "report_id" in result:
            return {
                "ok": True,
                "status": "completed",
                "job_id": job_id,
                "report": result,
                "warnings": [
                    "The extracted report text is returned only when the original PDF contains a uniquely labelled matching 15-digit CR number.",
                    "If identity_status is unverified, no report text is released to the conversation.",
                ],
            }
        bundle = safe_bundle(result)
        return {
            "ok": True,
            "status": "completed",
            "job_id": job_id,
            "schema_version": bundle.get("schemaVersion", ""),
            "patient": bundle.get("patient", {}),
            "source": bundle.get("source", ""),
            "retrieved_at": bundle.get("retrievedAt", bundle.get("generatedAt", "")),
            "coverage": bundle.get("coverage", {}),
            "retrieval": bundle.get("retrieval", {}),
            "diagnostics": bundle.get("diagnostics", {}),
            "interpretation": "Raw NIMS source values and metadata; no clinical interpretation has been applied.",
            "results": bundle.get("results", []),
            "reports": bundle.get("reports", []),
            "enquiry_rows": bundle.get("enquiryRows", []),
            "report_inventory": bundle.get("reportInventory", {}),
            "warnings": [
                "Original NIMS report URLs are intentionally withheld from the chat response; the existing dashboard retains the authenticated links.",
                "Structured Custom Sheet values and report inventory are independent sources. Do not treat catalogue rows as clinical results.",
                "A non-empty response does not establish complete historical coverage; inspect the coverage and retrieval metadata.",
            ],
        }
    return {
        "ok": status not in {"failed"},
        "status": status,
        "job_id": job_id,
        "error": data.get("error", ""),
        "message": (
            "Complete the manual NIMS login/CAPTCHA in the browser window. "
            "The existing connector will resume this request; check this job again afterward."
            if status == "awaiting_auth" else ""
        ),
    }
