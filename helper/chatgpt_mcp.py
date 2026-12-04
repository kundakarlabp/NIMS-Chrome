"""Local stdio MCP tools for ChatGPT. Run through OpenAI Secure MCP Tunnel.

This process calls only the loopback FastAPI helper. It never connects to NIMS
directly and never receives NIMS credentials or browser cookies.
"""
from __future__ import annotations

import asyncio
import copy
import os
import re
import time
from typing import Any
from urllib.parse import urlsplit

import httpx
from mcp.server.fastmcp import FastMCP

from chatgpt_bridge import get_local_token

mcp = FastMCP("NIMS Results")
BASE_URL = os.getenv("NIMS_CHATGPT_HELPER_URL", "http://127.0.0.1:8765").rstrip("/")
CR_PATTERN = re.compile(r"^[0-9]{15}$")


async def api(method: str, path: str, *, body: dict[str, Any] | None = None) -> dict[str, Any]:
    parsed = urlsplit(BASE_URL)
    if (
        parsed.scheme != "http"
        or parsed.hostname not in {"127.0.0.1", "localhost", "::1"}
        or parsed.port != 8765
        or parsed.username or parsed.password or parsed.path or parsed.query or parsed.fragment
    ):
        raise RuntimeError("NIMS ChatGPT MCP is restricted to the local helper at 127.0.0.1:8765")
    headers = {"Authorization": "Bearer " + get_local_token()}
    async with httpx.AsyncClient(
        timeout=httpx.Timeout(35.0, connect=3.0),
        trust_env=False,
        follow_redirects=False,
    ) as client:
        response = await client.request(
            method, BASE_URL + path, json=body, headers=headers
        )
    if response.status_code >= 400:
        try:
            detail = response.json().get("detail", "Local NIMS helper request failed")
        except Exception:
            detail = "Local NIMS helper request failed"
        raise RuntimeError(f"{detail} (HTTP {response.status_code})")
    data = response.json()
    if not isinstance(data, dict):
        raise RuntimeError("Local NIMS helper returned an invalid response")
    return data


def safe_bundle(bundle: dict[str, Any]) -> dict[str, Any]:
    """Recursively remove signed URLs/tokens while retaining availability flags."""
    result = copy.deepcopy(bundle)
    sensitive_exact = {
        "url", "href", "filename", "reporttoken", "sourcedocumenturl",
        "source_document_url", "resolvedurl", "resolved_url",
    }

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
                normalized in sensitive_exact
                or normalized.endswith("url")
                or normalized.endswith("href")
                or "token" in normalized
                or normalized in {"filename", "file"}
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
            "patient": bundle.get("patient", {}),
            "source": bundle.get("source", ""),
            "retrieved_at": bundle.get("retrievedAt", bundle.get("generatedAt", "")),
            "coverage": bundle.get("coverage", {}),
            "retrieval": bundle.get("retrieval", {}),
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


@mcp.tool(annotations={"readOnlyHint": True, "destructiveHint": False, "idempotentHint": True, "openWorldHint": False})
async def get_nims_connection_status() -> dict[str, Any]:
    """Check whether the local helper, dashboard connector and NIMS session are ready."""
    return await api("GET", "/chatgpt/status")


@mcp.tool(annotations={"readOnlyHint": True, "destructiveHint": False, "idempotentHint": False, "openWorldHint": True})
async def fetch_nims_results(cr_number: str) -> dict[str, Any]:
    """Fetch a patient's current NIMS results through the existing authenticated Chrome connector.

    Requires the NIMS Results Cockpit tab and local helper to be running. If the
    NIMS session has expired, the clinician must complete the hospital login and
    CAPTCHA manually. The tool does not automate authentication.
    """
    cr = str(cr_number or "").strip()
    if not CR_PATTERN.fullmatch(cr):
        raise ValueError("Enter the 15-digit NIMS CR number.")
    created = await api("POST", "/chatgpt/request", body={"cr_no": cr})
    job_id = str(created.get("job_id", ""))
    if not job_id:
        raise RuntimeError("Local helper did not create a retrieval job")
    deadline = time.monotonic() + 90
    while time.monotonic() < deadline:
        data = await api("GET", f"/chatgpt/result/{job_id}")
        status = data.get("status", "unknown")
        if status in {"completed", "failed"}:
            return present_job_status(data, job_id)
        if status == "awaiting_auth":
            return present_job_status(data, job_id)
        await asyncio.sleep(1.0)
    return {
        "ok": True,
        "status": "processing",
        "job_id": job_id,
        "message": "Retrieval is still running. Call get_nims_request_status with this job ID.",
    }


@mcp.tool(annotations={"readOnlyHint": True, "destructiveHint": False, "idempotentHint": False, "openWorldHint": True})
async def fetch_nims_original_report(source_job_id: str, report_id: str) -> dict[str, Any]:
    """Fetch and CR-verify one original NIMS PDF from a completed results request.

    Use the source job ID returned by fetch_nims_results and a report ID from
    that response. PDF text is released only if its own labelled 15-digit CR
    matches the requested patient. The original PDF URL is never returned.
    """
    source = str(source_job_id or "").strip()
    report = str(report_id or "").strip()
    if not re.fullmatch(r"[a-f0-9]{32}", source):
        raise ValueError("Invalid source NIMS results job ID")
    if not report or len(report) > 200:
        raise ValueError("Invalid NIMS report ID")
    created = await api(
        "POST",
        "/chatgpt/report-request",
        body={"source_job_id": source, "report_id": report},
    )
    job_id = str(created.get("job_id", ""))
    if not job_id:
        raise RuntimeError("Local helper did not create an original-report job")
    deadline = time.monotonic() + 90
    while time.monotonic() < deadline:
        data = await api("GET", f"/chatgpt/result/{job_id}")
        status = data.get("status", "unknown")
        if status in {"completed", "failed"}:
            return present_job_status(data, job_id)
        if status == "awaiting_auth":
            return present_job_status(data, job_id)
        await asyncio.sleep(1.0)
    return {
        "ok": True,
        "status": "processing",
        "job_id": job_id,
        "message": "Original report retrieval is still running. Call get_nims_request_status with this job ID.",
    }


@mcp.tool(annotations={"readOnlyHint": True, "destructiveHint": False, "idempotentHint": True, "openWorldHint": False})
async def get_nims_request_status(job_id: str) -> dict[str, Any]:
    """Check or collect a previously started NIMS retrieval, including after manual login."""
    value = str(job_id or "").strip()
    if not re.fullmatch(r"[a-f0-9]{32}", value):
        raise ValueError("Invalid NIMS request job ID")
    data = await api("GET", f"/chatgpt/result/{value}")
    return present_job_status(data, value)


if __name__ == "__main__":
    mcp.run(transport="stdio")
