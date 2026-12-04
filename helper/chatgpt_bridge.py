"""Loopback-only, in-memory job bridge between the existing Chrome connector and MCP.

No NIMS credentials, cookies, report URLs, or patient results are persisted here.
The browser extension must remain the authenticated source of NIMS data.
"""
from __future__ import annotations

import os
import secrets
import threading
import time
import uuid
from pathlib import Path
from typing import Any

from fastapi import APIRouter, HTTPException, Request
from pydantic import BaseModel, Field

router = APIRouter(prefix="/chatgpt", tags=["local-chatgpt"])

JOB_TTL_SECONDS = 600
EXTENSION_STALE_SECONDS = 20
CR_PATTERN = r"^[0-9]{15}$"

_jobs: dict[str, dict[str, Any]] = {}
_queue: list[str] = []
_lock = threading.RLock()
_last_extension_poll = 0.0
_last_session_update = 0.0
_nims_authenticated: bool | None = None
_nims_session_state = "unknown"


def get_local_token() -> str:
    """Share one local-only secret between helper and MCP processes."""
    configured = os.getenv("NIMS_CHATGPT_LOCAL_TOKEN", "").strip()
    if len(configured) >= 32:
        return configured
    token_file = Path(os.getenv(
        "NIMS_CHATGPT_TOKEN_FILE",
        str(Path.home() / ".nims-chatgpt-token"),
    )).expanduser()
    try:
        value = token_file.read_text(encoding="utf-8").strip()
        if len(value) >= 32:
            return value
    except FileNotFoundError:
        pass
    token_file.parent.mkdir(parents=True, exist_ok=True)
    generated = secrets.token_urlsafe(48)
    try:
        fd = os.open(str(token_file), os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
        with os.fdopen(fd, "w", encoding="utf-8") as handle:
            handle.write(generated + "\n")
        try:
            os.chmod(token_file, 0o600)
        except OSError:
            pass
        return generated
    except FileExistsError:
        value = token_file.read_text(encoding="utf-8").strip()
        if len(value) < 32:
            raise RuntimeError("Local NIMS ChatGPT token file is invalid")
        return value


def _is_loopback(request: Request) -> bool:
    host = request.client.host if request.client else ""
    return host in {"127.0.0.1", "::1", "localhost", "testclient"}


def require_local_mcp(request: Request) -> None:
    if not _is_loopback(request):
        raise HTTPException(403, "Local MCP access only")
    scheme, _, supplied = request.headers.get("authorization", "").partition(" ")
    expected = get_local_token()
    if scheme.lower() != "bearer" or not secrets.compare_digest(supplied, expected):
        raise HTTPException(401, "Local MCP authorization required")


def require_extension(request: Request) -> None:
    if not _is_loopback(request):
        raise HTTPException(403, "Browser extension loopback access only")
    origin = request.headers.get("origin", "")
    if not origin.startswith("chrome-extension://") or len(origin) <= len("chrome-extension://"):
        raise HTTPException(403, "NIMS Results Chrome extension origin required")


def _prune_locked(now: float | None = None) -> None:
    current = time.monotonic() if now is None else now
    expired = [
        job_id for job_id, job in _jobs.items()
        if current - job["created_monotonic"] >= JOB_TTL_SECONDS
    ]
    for job_id in expired:
        _jobs.pop(job_id, None)
    if expired:
        _queue[:] = [job_id for job_id in _queue if job_id in _jobs]


def _active_locked() -> dict[str, Any] | None:
    return next(
        (job for job in _jobs.values()
         if job["status"] in {"queued", "running", "awaiting_auth"}),
        None,
    )


def _job_ref(job: dict[str, Any]) -> dict[str, str]:
    return {
        "job_id": job["job_id"],
        "request_id": job["request_id"],
        "cr_no": job["cr_no"],
        "kind": job["kind"],
    }


class CreateRequest(BaseModel):
    cr_no: str = Field(pattern=CR_PATTERN)


class JobEvent(BaseModel):
    job_id: str = Field(min_length=32, max_length=64)
    request_id: str = Field(min_length=16, max_length=128)
    cr_no: str = Field(pattern=CR_PATTERN)


class CompleteRequest(JobEvent):
    payload: dict[str, Any]


class FailureRequest(JobEvent):
    error: str = Field(default="NIMS retrieval failed", max_length=500)


class SessionRequest(BaseModel):
    logged_in: bool
    state: str = Field(default="unknown", max_length=40)


@router.post("/request")
def create_request(body: CreateRequest, request: Request) -> dict[str, Any]:
    require_local_mcp(request)
    if os.getenv("NIMS_HELPER_REMOTE_MODE", "").strip().lower() in {"1", "true", "yes", "on"}:
        raise HTTPException(409, "ChatGPT bridge is disabled in remote-helper mode")
    with _lock:
        _prune_locked()
        active = _active_locked()
        if active:
            raise HTTPException(409, "Another NIMS retrieval is already in progress")
        job_id = uuid.uuid4().hex
        request_id = "chatgpt-" + uuid.uuid4().hex
        job = {
            "job_id": job_id,
            "request_id": request_id,
            "cr_no": body.cr_no,
            "kind": "results",
            "status": "queued",
            "created_monotonic": time.monotonic(),
            "updated_monotonic": time.monotonic(),
            "result": None,
            "error": "",
        }
        _jobs[job_id] = job
        _queue.append(job_id)
    return {"ok": True, "job_id": job_id, "request_id": request_id, "status": "queued"}


@router.get("/next")
def next_request(request: Request) -> dict[str, Any]:
    global _last_extension_poll
    require_extension(request)
    now = time.monotonic()
    with _lock:
        _prune_locked(now)
        _last_extension_poll = now
        candidate_id = None
        for job_id in list(_queue):
            job = _jobs.get(job_id)
            if job and job["status"] == "queued":
                candidate_id = job_id
                break
        if candidate_id is None:
            # Recover an auth-waiting request if the dashboard tab was reloaded.
            candidate = next((
                job for job in _jobs.values()
                if job["status"] == "awaiting_auth"
                and now - job["updated_monotonic"] >= EXTENSION_STALE_SECONDS
            ), None)
            if candidate:
                candidate_id = candidate["job_id"]
        if candidate_id is None:
            return {"ok": True, "job": None}
        job = _jobs[candidate_id]
        job["status"] = "running"
        job["updated_monotonic"] = now
        if candidate_id in _queue:
            _queue.remove(candidate_id)
        return {"ok": True, "job": _job_ref(job)}


@router.post("/awaiting-auth")
def awaiting_auth(body: JobEvent, request: Request) -> dict[str, Any]:
    require_extension(request)
    with _lock:
        _prune_locked()
        job = _jobs.get(body.job_id)
        if not job or job["request_id"] != body.request_id or job["cr_no"] != body.cr_no:
            raise HTTPException(404, "NIMS request not found")
        if job["status"] not in {"running", "awaiting_auth"}:
            raise HTTPException(409, "NIMS request is not active")
        job["status"] = "awaiting_auth"
        job["updated_monotonic"] = time.monotonic()
    return {"ok": True, "status": "awaiting_auth"}


@router.post("/session")
def session_status(body: SessionRequest, request: Request) -> dict[str, Any]:
    global _last_extension_poll, _last_session_update, _nims_authenticated, _nims_session_state
    require_extension(request)
    with _lock:
        _last_extension_poll = time.monotonic()
        _last_session_update = _last_extension_poll
        _nims_authenticated = body.logged_in
        _nims_session_state = body.state
    return {"ok": True}


@router.post("/complete")
def complete_request(body: CompleteRequest, request: Request) -> dict[str, Any]:
    require_extension(request)
    patient = body.payload.get("patient")
    if not isinstance(patient, dict) or str(patient.get("crNo", "")) != body.cr_no:
        raise HTTPException(409, "NIMS result CR does not match the requested CR")
    provenance = patient.get("provenance")
    if not isinstance(provenance, dict) or provenance.get("identityVerified") is not True:
        raise HTTPException(409, "NIMS patient identity was not independently verified")
    results = body.payload.get("results")
    reports = body.payload.get("reports")
    if not isinstance(results, list) or not results:
        raise HTTPException(409, "No structured NIMS results were returned")
    if not isinstance(reports, list):
        raise HTTPException(409, "NIMS report inventory is malformed")
    if len(results) > 20000 or len(reports) > 10000:
        raise HTTPException(413, "NIMS result bundle exceeds the supported size")
    with _lock:
        _prune_locked()
        job = _jobs.get(body.job_id)
        if not job or job["request_id"] != body.request_id or job["cr_no"] != body.cr_no:
            raise HTTPException(404, "NIMS request not found")
        if job["status"] not in {"running", "awaiting_auth"}:
            raise HTTPException(409, "NIMS request is not awaiting results")
        job["result"] = body.payload
        job["status"] = "completed"
        job["updated_monotonic"] = time.monotonic()
    return {"ok": True, "status": "completed"}


@router.post("/fail")
def fail_request(body: FailureRequest, request: Request) -> dict[str, Any]:
    require_extension(request)
    with _lock:
        _prune_locked()
        job = _jobs.get(body.job_id)
        if not job or job["request_id"] != body.request_id or job["cr_no"] != body.cr_no:
            raise HTTPException(404, "NIMS request not found")
        if job["status"] not in {"running", "awaiting_auth"}:
            raise HTTPException(409, "NIMS request is not active")
        job["error"] = body.error.strip()[:500] or "NIMS retrieval failed"
        job["status"] = "failed"
        job["updated_monotonic"] = time.monotonic()
    return {"ok": True, "status": "failed"}


@router.get("/result/{job_id}")
def get_result(job_id: str, request: Request) -> dict[str, Any]:
    require_local_mcp(request)
    with _lock:
        _prune_locked()
        job = _jobs.get(job_id)
        if not job:
            raise HTTPException(404, "NIMS request expired or not found")
        return {
            "ok": True,
            "job_id": job_id,
            "request_id": job["request_id"],
            "status": job["status"],
            "error": job["error"],
            "result": job["result"] if job["status"] == "completed" else None,
        }


@router.post("/ack/{job_id}")
def acknowledge_result(job_id: str, request: Request) -> dict[str, Any]:
    require_local_mcp(request)
    with _lock:
        _jobs.pop(job_id, None)
        if job_id in _queue:
            _queue.remove(job_id)
    return {"ok": True}


@router.get("/status")
def connection_status(request: Request) -> dict[str, Any]:
    require_local_mcp(request)
    now = time.monotonic()
    with _lock:
        _prune_locked(now)
        last_poll = _last_extension_poll
        last_session = _last_session_update
        authenticated = _nims_authenticated
        state = _nims_session_state
        active = _active_locked()
    return {
        "ok": True,
        "helper": "running",
        "extension_connected": bool(last_poll and now - last_poll < 15),
        "last_extension_seen_seconds_ago": round(now - last_poll, 1) if last_poll else None,
        "nims_authenticated": authenticated if last_session and now - last_session < 60 else None,
        "nims_session_state": state if last_session and now - last_session < 60 else "unknown",
        "request_in_progress": bool(active),
        "result_retention_seconds": JOB_TTL_SECONDS,
        "storage": "memory_only",
    }


def reset_state_for_tests() -> None:
    global _last_extension_poll, _last_session_update, _nims_authenticated, _nims_session_state
    with _lock:
        _jobs.clear()
        _queue.clear()
        _last_extension_poll = 0.0
        _last_session_update = 0.0
        _nims_authenticated = None
        _nims_session_state = "unknown"
