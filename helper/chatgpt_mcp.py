"""Local stdio MCP tools for ChatGPT. Run through OpenAI Secure MCP Tunnel.

This process calls only the loopback FastAPI helper. It never connects to NIMS
directly and never receives NIMS credentials or browser cookies.
"""
from __future__ import annotations

import asyncio
import os
import re
import time
from typing import Any
from urllib.parse import urlsplit

import httpx
from mcp.server.fastmcp import FastMCP

from chatgpt_security import get_local_token
from chatgpt_contracts import present_job_status, safe_bundle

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


@mcp.tool(annotations={"readOnlyHint": True, "destructiveHint": False, "idempotentHint": False, "openWorldHint": True})
async def fetch_nims_report_from_link(cr_number: str, report_url: str) -> dict[str, Any]:
    """Fetch one user-supplied NIMS PRINTREPORT URL through the authenticated browser.

    Supply the 15-digit CR and the exact NIMS PRINTREPORT link. The helper
    allowlists the NIMS host/path, and PDF text is released only after the
    document itself contains a uniquely labelled matching CR number. The URL
    may contain a bearer-like fileName token and is included in this tool call;
    prefer CR-based retrieval when you do not want that token in the chat.
    """
    cr = str(cr_number or "").strip()
    url = str(report_url or "").strip()
    if not CR_PATTERN.fullmatch(cr):
        raise ValueError("Enter the 15-digit NIMS CR number.")
    if not url or len(url) > 2048:
        raise ValueError("Enter a valid NIMS report link.")
    created = await api(
        "POST",
        "/chatgpt/report-link-request",
        body={"cr_no": cr, "report_url": url},
    )
    job_id = str(created.get("job_id", ""))
    if not job_id:
        raise RuntimeError("Local helper did not create a report-link job")
    deadline = time.monotonic() + 90
    while time.monotonic() < deadline:
        data = await api("GET", f"/chatgpt/result/{job_id}")
        status = data.get("status", "unknown")
        if status in {"completed", "failed", "awaiting_auth"}:
            return present_job_status(data, job_id)
        await asyncio.sleep(1.0)
    return {
        "ok": True,
        "status": "processing",
        "job_id": job_id,
        "message": "NIMS report-link retrieval is still running. Call get_nims_request_status with this job ID.",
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
