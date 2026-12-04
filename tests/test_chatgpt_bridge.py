from __future__ import annotations

from pathlib import Path
import base64
import sys

from fastapi.testclient import TestClient

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "helper"))

import chatgpt_bridge as bridge  # noqa: E402
from main import app  # noqa: E402
from chatgpt_contracts import safe_bundle  # noqa: E402
from chatgpt_security import get_local_token  # noqa: E402

CR = "123456789012345"
TOKEN = "synthetic-local-mcp-token-0123456789abcdef"
MCP_HEADERS = {"Authorization": "Bearer " + TOKEN}
EXT_HEADERS = {"Origin": "chrome-extension://synthetic-test-extension"}


def setup_local(monkeypatch) -> None:
    monkeypatch.delenv("NIMS_HELPER_REMOTE_MODE", raising=False)
    monkeypatch.setenv("NIMS_CHATGPT_LOCAL_TOKEN", TOKEN)
    bridge.reset_state_for_tests()


def create_job(client: TestClient) -> dict:
    response = client.post("/chatgpt/request", headers=MCP_HEADERS, json={"cr_no": CR})
    assert response.status_code == 200
    return response.json()


def verified_bundle(cr: str = CR) -> dict:
    return {
        "schemaVersion": "nims-clinical-bundle/1.0",
        "source": "nims_bulk_api",
        "patient": {
            "crNo": cr,
            "name": "Synthetic Patient",
            "provenance": {"source": "nims", "identityVerified": True},
        },
        "results": [
            {
                "group": "Renal function",
                "test": "Serum creatinine",
                "parameter": "Creatinine",
                "date": "2026-12-04",
                "value": "2.4",
                "unit": "mg/dL",
                "provenance": {"source": "nims", "retrieval": "nims_bulk_api"},
            }
        ],
        "reports": [
            {
                "id": "report-1",
                "title": "Serum creatinine",
                "date": "2026-12-04",
                "url": "https://www.nimsts.edu.in/HISInvestigationG5/new_investigation/invDuplicateResultReportPrinting.cnt?hmode=PRINTREPORT&fileName=synthetic-token.pdf",
            }
        ],
        "coverage": {"resultCount": 1, "reportCount": 1},
    }


def test_mcp_request_requires_local_token(monkeypatch) -> None:
    setup_local(monkeypatch)
    client = TestClient(app)
    missing = client.post("/chatgpt/request", json={"cr_no": CR})
    wrong = client.post(
        "/chatgpt/request",
        headers={"Authorization": "Bearer wrong"},
        json={"cr_no": CR},
    )
    assert missing.status_code == 401
    assert wrong.status_code == 401


def test_cr_validation_and_single_active_request(monkeypatch) -> None:
    setup_local(monkeypatch)
    client = TestClient(app)
    invalid = client.post("/chatgpt/request", headers=MCP_HEADERS, json={"cr_no": "123"})
    assert invalid.status_code == 422
    create_job(client)
    duplicate = client.post("/chatgpt/request", headers=MCP_HEADERS, json={"cr_no": CR})
    assert duplicate.status_code == 409


def test_extension_origin_required_and_job_is_claimed_once(monkeypatch) -> None:
    setup_local(monkeypatch)
    client = TestClient(app)
    job = create_job(client)
    denied = client.get("/chatgpt/next", headers={"Origin": "https://example.invalid"})
    assert denied.status_code == 403
    claimed = client.get("/chatgpt/next", headers=EXT_HEADERS)
    assert claimed.status_code == 200
    assert claimed.json()["job"]["job_id"] == job["job_id"]
    assert client.get("/chatgpt/next", headers=EXT_HEADERS).json()["job"] is None


def test_manual_auth_wait_can_resume_and_connection_status_is_non_phi(monkeypatch) -> None:
    setup_local(monkeypatch)
    client = TestClient(app)
    job = create_job(client)
    client.get("/chatgpt/next", headers=EXT_HEADERS)
    waiting = client.post(
        "/chatgpt/awaiting-auth",
        headers=EXT_HEADERS,
        json={"job_id": job["job_id"], "request_id": job["request_id"], "cr_no": CR},
    )
    assert waiting.status_code == 200
    client.post(
        "/chatgpt/session",
        headers=EXT_HEADERS,
        json={"logged_in": True, "state": "logged_in"},
    )
    status = client.get("/chatgpt/status", headers=MCP_HEADERS)
    assert status.status_code == 200
    assert status.json()["extension_connected"] is True
    assert status.json()["nims_authenticated"] is True
    assert "cr_no" not in status.json()
    assert status.json()["storage"] == "memory_only"


def test_completion_rejects_wrong_patient_and_unverified_identity(monkeypatch) -> None:
    setup_local(monkeypatch)
    client = TestClient(app)
    job = create_job(client)
    client.get("/chatgpt/next", headers=EXT_HEADERS)
    body = {
        "job_id": job["job_id"],
        "request_id": job["request_id"],
        "cr_no": CR,
        "payload": verified_bundle("999999999999999"),
    }
    assert client.post("/chatgpt/complete", headers=EXT_HEADERS, json=body).status_code == 409
    bad = verified_bundle()
    bad["patient"]["provenance"]["identityVerified"] = False
    body["payload"] = bad
    assert client.post("/chatgpt/complete", headers=EXT_HEADERS, json=body).status_code == 409


def test_only_identity_verified_bundle_is_returned_to_mcp(monkeypatch) -> None:
    setup_local(monkeypatch)
    client = TestClient(app)
    job = create_job(client)
    client.get("/chatgpt/next", headers=EXT_HEADERS)
    completed = client.post(
        "/chatgpt/complete",
        headers=EXT_HEADERS,
        json={
            "job_id": job["job_id"],
            "request_id": job["request_id"],
            "cr_no": CR,
            "payload": verified_bundle(),
        },
    )
    assert completed.status_code == 200
    result = client.get(f"/chatgpt/result/{job['job_id']}", headers=MCP_HEADERS)
    assert result.status_code == 200
    assert result.json()["status"] == "completed"
    assert result.json()["result"]["patient"]["crNo"] == CR
    assert result.json()["result"]["results"][0]["value"] == "2.4"
    assert client.post(f"/chatgpt/ack/{job['job_id']}", headers=MCP_HEADERS).status_code == 200
    assert client.get(f"/chatgpt/result/{job['job_id']}", headers=MCP_HEADERS).status_code == 404


def test_failed_request_does_not_return_clinical_payload(monkeypatch) -> None:
    setup_local(monkeypatch)
    client = TestClient(app)
    job = create_job(client)
    client.get("/chatgpt/next", headers=EXT_HEADERS)
    failed = client.post(
        "/chatgpt/fail",
        headers=EXT_HEADERS,
        json={
            "job_id": job["job_id"],
            "request_id": job["request_id"],
            "cr_no": CR,
            "error": "Synthetic source timeout",
        },
    )
    assert failed.status_code == 200
    result = client.get(f"/chatgpt/result/{job['job_id']}", headers=MCP_HEADERS).json()
    assert result["status"] == "failed"
    assert result["result"] is None


def test_expired_jobs_are_removed_from_memory(monkeypatch) -> None:
    setup_local(monkeypatch)
    monkeypatch.setattr(bridge, "JOB_TTL_SECONDS", 0)
    client = TestClient(app)
    job = create_job(client)
    response = client.get(f"/chatgpt/result/{job['job_id']}", headers=MCP_HEADERS)
    assert response.status_code == 404


def test_local_token_is_generated_once_with_private_file(monkeypatch, tmp_path) -> None:
    monkeypatch.delenv("NIMS_CHATGPT_LOCAL_TOKEN", raising=False)
    token_file = tmp_path / "nims-chatgpt-token"
    monkeypatch.setenv("NIMS_CHATGPT_TOKEN_FILE", str(token_file))
    first = get_local_token()
    second = bridge.get_local_token()
    assert len(first) >= 32
    assert first == second
    assert token_file.exists()


def create_completed_source_job(client: TestClient) -> dict:
    job = create_job(client)
    client.get("/chatgpt/next", headers=EXT_HEADERS)
    completed = client.post(
        "/chatgpt/complete",
        headers=EXT_HEADERS,
        json={
            "job_id": job["job_id"],
            "request_id": job["request_id"],
            "cr_no": CR,
            "payload": verified_bundle(),
        },
    )
    assert completed.status_code == 200
    return job


def test_original_report_request_uses_only_a_verified_nims_printreport_url(monkeypatch) -> None:
    setup_local(monkeypatch)
    client = TestClient(app)
    source = create_completed_source_job(client)
    created = client.post(
        "/chatgpt/report-request",
        headers=MCP_HEADERS,
        json={"source_job_id": source["job_id"], "report_id": "report-1"},
    )
    assert created.status_code == 200
    job = client.get("/chatgpt/next", headers=EXT_HEADERS).json()["job"]
    assert job["kind"] == "report"
    assert job["report"]["id"] == "report-1"
    assert "fileName=synthetic-token.pdf" in job["report"]["url"]
    assert client.post(
        "/chatgpt/report-request",
        headers=MCP_HEADERS,
        json={"source_job_id": source["job_id"], "report_id": "missing"},
    ).status_code == 404


def test_original_report_text_is_released_only_after_matching_pdf_cr(monkeypatch) -> None:
    setup_local(monkeypatch)
    client = TestClient(app)
    source = create_completed_source_job(client)
    created = client.post(
        "/chatgpt/report-request",
        headers=MCP_HEADERS,
        json={"source_job_id": source["job_id"], "report_id": "report-1"},
    ).json()
    client.get("/chatgpt/next", headers=EXT_HEADERS)
    pdf = (
        b"%PDF-1.4\n"
        + f"CR No: {CR}\nPatient Name: Synthetic Patient\nCreatinine: 2.4 mg/dL\n".encode()
    )
    completed = client.post(
        "/chatgpt/report-complete",
        headers=EXT_HEADERS,
        json={
            "job_id": created["job_id"],
            "request_id": created["request_id"],
            "cr_no": CR,
            "report_id": "report-1",
            "final_url": "https://www.nimsts.edu.in/HISInvestigationG5/new_investigation/invDuplicateResultReportPrinting.cnt?hmode=PRINTREPORT&fileName=synthetic-token.pdf",
            "pdf_base64": base64.b64encode(pdf).decode(),
            "content_type": "application/pdf",
        },
    )
    assert completed.status_code == 200
    result = client.get(
        f"/chatgpt/result/{created['job_id']}", headers=MCP_HEADERS
    ).json()["result"]
    assert result["identity_status"] == "verified"
    assert result["matched_cr"] == CR
    assert "Creatinine: 2.4 mg/dL" in result["extracted_text"]
    assert len(result["source_pdf_sha256"]) == 64


def test_unlabelled_pdf_text_is_withheld_and_mismatched_cr_fails(monkeypatch) -> None:
    setup_local(monkeypatch)
    client = TestClient(app)
    source = create_completed_source_job(client)
    created = client.post(
        "/chatgpt/report-request",
        headers=MCP_HEADERS,
        json={"source_job_id": source["job_id"], "report_id": "report-1"},
    ).json()
    client.get("/chatgpt/next", headers=EXT_HEADERS)
    pdf = b"%PDF-1.4\nCreatinine: 2.4 mg/dL\n"
    completed = client.post(
        "/chatgpt/report-complete",
        headers=EXT_HEADERS,
        json={
            "job_id": created["job_id"],
            "request_id": created["request_id"],
            "cr_no": CR,
            "report_id": "report-1",
            "final_url": "https://www.nimsts.edu.in/HISInvestigationG5/new_investigation/invDuplicateResultReportPrinting.cnt?hmode=PRINTREPORT&fileName=synthetic-token.pdf",
            "pdf_base64": base64.b64encode(pdf).decode(),
        },
    )
    assert completed.status_code == 200
    result = client.get(
        f"/chatgpt/result/{created['job_id']}", headers=MCP_HEADERS
    ).json()["result"]
    assert result["identity_status"] == "unverified"
    assert result["extracted_text"] == ""

    source2 = create_completed_source_job(client)
    created2 = client.post(
        "/chatgpt/report-request",
        headers=MCP_HEADERS,
        json={"source_job_id": source2["job_id"], "report_id": "report-1"},
    ).json()
    client.get("/chatgpt/next", headers=EXT_HEADERS)
    wrong_pdf = b"%PDF-1.4\nCR No: 999999999999999\nCreatinine: 2.4 mg/dL\n"
    mismatch = client.post(
        "/chatgpt/report-complete",
        headers=EXT_HEADERS,
        json={
            "job_id": created2["job_id"],
            "request_id": created2["request_id"],
            "cr_no": CR,
            "report_id": "report-1",
            "final_url": "https://www.nimsts.edu.in/HISInvestigationG5/new_investigation/invDuplicateResultReportPrinting.cnt?hmode=PRINTREPORT&fileName=synthetic-token.pdf",
            "pdf_base64": base64.b64encode(wrong_pdf).decode(),
        },
    )
    assert mismatch.status_code == 409
    failed = client.get(
        f"/chatgpt/result/{created2['job_id']}", headers=MCP_HEADERS
    ).json()
    assert failed["status"] == "failed"
    assert failed["result"] is None


def test_chatgpt_bundle_redacts_authenticated_nims_report_tokens() -> None:
    original = verified_bundle()
    cleaned = safe_bundle(original)
    assert cleaned["reports"][0]["original_document_available"] is True
    assert "url" not in cleaned["reports"][0]
    assert "synthetic-token.pdf" not in str(cleaned)
    assert original["reports"][0]["url"].endswith("synthetic-token.pdf")


def test_chatgpt_bundle_preserves_result_values_and_provenance() -> None:
    cleaned = safe_bundle(verified_bundle())
    result = cleaned["results"][0]
    assert result["value"] == "2.4"
    assert result["unit"] == "mg/dL"
    assert result["provenance"]["retrieval"] == "nims_bulk_api"


def test_chatgpt_bundle_recursively_redacts_nested_url_and_token_fields() -> None:
    original = verified_bundle()
    original["reportInventory"] = {
        "items": [{
            "report_url": "https://nimsts.edu.in/PRINTREPORT?fileName=hidden.pdf",
            "reportToken": "private-token",
            "title": "CBC",
        }]
    }
    cleaned = safe_bundle(original)
    item = cleaned["reportInventory"]["items"][0]
    assert item["title"] == "CBC"
    assert item["original_document_available"] is True
    assert "report_url" not in item
    assert "reportToken" not in item
    assert "hidden.pdf" not in str(cleaned)
    assert "private-token" not in str(cleaned)


def test_pending_auth_heartbeat_prevents_stale_job_reclaim(monkeypatch) -> None:
    setup_local(monkeypatch)
    client = TestClient(app)
    job = create_job(client)
    client.get("/chatgpt/next", headers=EXT_HEADERS)
    body = {"job_id": job["job_id"], "request_id": job["request_id"], "cr_no": CR}
    assert client.post("/chatgpt/awaiting-auth", headers=EXT_HEADERS, json=body).status_code == 200
    assert client.post("/chatgpt/heartbeat", headers=EXT_HEADERS, json=body).status_code == 200
    assert client.get("/chatgpt/result/" + job["job_id"], headers=MCP_HEADERS).json()["status"] == "awaiting_auth"


def test_original_report_redirect_to_external_host_is_rejected(monkeypatch) -> None:
    setup_local(monkeypatch)
    client = TestClient(app)
    source = create_completed_source_job(client)
    created = client.post(
        "/chatgpt/report-request",
        headers=MCP_HEADERS,
        json={"source_job_id": source["job_id"], "report_id": "report-1"},
    ).json()
    client.get("/chatgpt/next", headers=EXT_HEADERS)
    pdf = b"%PDF-1.4\nCR No: " + CR.encode() + b"\nSynthetic result value 1.2 mg/dL\n"
    response = client.post(
        "/chatgpt/report-complete",
        headers=EXT_HEADERS,
        json={
            "job_id": created["job_id"],
            "request_id": created["request_id"],
            "cr_no": CR,
            "report_id": "report-1",
            "final_url": "https://evil.example/report.pdf",
            "pdf_base64": base64.b64encode(pdf).decode(),
        },
    )
    assert response.status_code == 403


def test_direct_user_report_link_is_allowlisted_and_kept_local(monkeypatch) -> None:
    setup_local(monkeypatch)
    client = TestClient(app)
    valid_url = "https://www.nimsts.edu.in/HISInvestigationG5/new_investigation/invDuplicateResultReportPrinting.cnt?hmode=PRINTREPORT&fileName=user-supplied-token.pdf"
    created = client.post(
        "/chatgpt/report-link-request",
        headers=MCP_HEADERS,
        json={"cr_no": CR, "report_url": valid_url},
    )
    assert created.status_code == 200
    job = client.get("/chatgpt/next", headers=EXT_HEADERS).json()["job"]
    assert job["kind"] == "report"
    assert job["cr_no"] == CR
    assert job["report"]["url"] == valid_url
    assert "user-supplied-token" in job["report"]["url"]
    assert client.post(
        "/chatgpt/report-link-request",
        headers=MCP_HEADERS,
        json={"cr_no": CR, "report_url": "https://evil.example/report.pdf"},
    ).status_code == 403
    assert client.post(
        "/chatgpt/report-link-request",
        headers=MCP_HEADERS,
        json={"cr_no": CR, "report_url": "https://www.nimsts.edu.in/other/page?fileName=x"},
    ).status_code == 403


def test_verified_report_only_bundle_is_accepted_when_custom_sheet_is_empty(monkeypatch) -> None:
    setup_local(monkeypatch)
    client = TestClient(app)
    job = create_job(client)
    client.get("/chatgpt/next", headers=EXT_HEADERS)
    payload = verified_bundle()
    payload["results"] = []
    response = client.post(
        "/chatgpt/complete",
        headers=EXT_HEADERS,
        json={
            "job_id": job["job_id"],
            "request_id": job["request_id"],
            "cr_no": CR,
            "payload": payload,
        },
    )
    assert response.status_code == 200
    result = client.get(f"/chatgpt/result/{job['job_id']}", headers=MCP_HEADERS).json()
    assert result["status"] == "completed"
    assert result["result"]["results"] == []
    assert len(result["result"]["reports"]) == 1
