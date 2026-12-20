"""Tests for Legacy Firebase JSON Audit, Import (keeping duplicates for review), Delete, Follow-Up, and Job Card Dispatch."""

from __future__ import annotations

from datetime import datetime, timezone
from pathlib import Path

from fastapi.testclient import TestClient

from purveyor_auth.app import create_app
from purveyor_auth.config import AuthConfig
from purveyor_auth.database import PurveyorDatabase


SAMPLE_LEGACY_EXPORT = {
    "exportedAt": "2026-12-19T10:21:45.101Z",
    "collections": {
        "clients": [
            {
                "id": "dup-rowa-1",
                "clientName": "ROWA DROPS",
                "phoneNumber": "",
                "machineType": "RO 250LPH & VENDING",
                "location": "MLOLONGO",
                "userId": "iC4ZkxDgAma50lTE53w6LaHZdOc2",
                "services": [
                    {
                        "id": "srv-r1",
                        "serviceDate": "2026-05-08",
                        "dueDate": "2026-08-08",
                        "daysRemaining": 82,
                        "componentsChanged": "SERVICE",
                        "lastServiceDone": "Overall check up & backwash",
                        "machineReport": "well functioning",
                        "totalAmount": 0,
                        "amountPaid": 0,
                        "amountDue": 0,
                        "paymentStatus": "Paid",
                    }
                ],
            },
            {
                "id": "dup-rowa-2",
                "clientName": "ROWA DROPS",
                "phoneNumber": "",
                "machineType": "RO 250LPH & VENDING",
                "location": "MLOLONGO",
                "userId": "iC4ZkxDgAma50lTE53w6LaHZdOc2",
                "services": [
                    {
                        "id": "srv-r2",
                        "serviceDate": "2026-05-08",
                        "dueDate": "2026-08-08",
                        "daysRemaining": 82,
                        "componentsChanged": "SERVICE",
                        "lastServiceDone": "Overall check up & backwash",
                        "machineReport": "well functioning",
                        "totalAmount": 0,
                        "amountPaid": 0,
                        "amountDue": 0,
                        "paymentStatus": "Paid",
                    }
                ],
            },
            {
                "id": "client-kumon",
                "clientName": "KUMON FRESH",
                "phoneNumber": "0794986602 (peter)",
                "machineType": "RO 5OO LPH",
                "location": "Pending",
                "userId": "iC4ZkxDgAma50lTE53w6LaHZdOc2",
                "services": [
                    {
                        "id": "srv-k1",
                        "serviceDate": "1025-09-10",
                        "dueDate": "1025-12-10",
                        "daysRemaining": -365217,
                        "componentsChanged": "MEMBRANES",
                        "lastServiceDone": "replacement of RO membranes - TDS- 14ppm PH- 7.44 high pressure- 140psi",
                        "machineReport": "there is a leackage that has to be sorted,kindly consider with immediate effect",
                        "totalAmount": 23750,
                        "amountPaid": 0,
                        "amountDue": 23750,
                        "paymentStatus": "Pending",
                    }
                ],
            },
            {
                "id": "client-maxica",
                "clientName": "MAXICA",
                "phoneNumber": "0100127022 / 0712266273",
                "machineType": "DIALIYSIS RO 500H/PH",
                "location": "ISIOLO",
                "userId": "KG8OhShmv3PGV3OS6tzfZP3Xz5V2",
                "services": [
                    {
                        "id": "srv-m1",
                        "serviceDate": "20205-09-08",
                        "dueDate": "+020205-12-07",
                        "daysRemaining": 6640122,
                        "componentsChanged": "cip",
                        "lastServiceDone": "CIP of RO done",
                        "machineReport": "well",
                        "totalAmount": 0,
                        "amountPaid": 0,
                        "amountDue": 0,
                        "paymentStatus": "Paid",
                    }
                ],
            },
        ]
    },
}


def _make_client(tmp_path: Path) -> tuple[TestClient, dict[str, str]]:
    cfg = AuthConfig(admin_api_key="test-admin-key")
    db = PurveyorDatabase(str(tmp_path / "legacy_test.db"))
    app = create_app(
        config=cfg,
        time_provider=lambda: datetime(2026, 12, 20, 12, 0, 0, tzinfo=timezone.utc),
        db=db,
    )
    return TestClient(app), {"X-Admin-Key": "test-admin-key"}


def test_legacy_preview_and_commit_keeps_duplicates_repairs_dates_and_extracts_signals(tmp_path: Path) -> None:
    client, headers = _make_client(tmp_path)

    preview = client.post(
        "/api/admin/legacy-clients/import/preview",
        headers=headers,
        json={"payload": SAMPLE_LEGACY_EXPORT},
    )
    assert preview.status_code == 200
    pdata = preview.json()
    assert pdata["new_records_count"] == 4
    assert pdata["repaired_dates_count"] == 2
    assert pdata["summary"]["duplicate_rows_count"] == 2
    assert pdata["summary"]["duplicate_groups_count"] == 1
    assert pdata["summary"]["open_fault_count"] == 1
    assert pdata["summary"]["pending_balance_count"] == 1

    commit = client.post(
        "/api/admin/legacy-clients/import/commit",
        headers=headers,
        json={"payload": SAMPLE_LEGACY_EXPORT},
    )
    assert commit.status_code == 200
    cdata = commit.json()
    assert cdata["imported_count"] == 4
    assert len(cdata["clients"]) == 4  # Duplicates preserved intact!

    by_id = {c["legacy_client_id"]: c for c in cdata["clients"]}
    assert by_id["dup-rowa-1"]["is_potential_duplicate"] is True
    assert by_id["dup-rowa-1"]["duplicate_group_size"] == 2
    assert by_id["dup-rowa-2"]["is_potential_duplicate"] is True

    kumon = by_id["client-kumon"]
    assert kumon["primary_phone"] == "0794986602"
    assert kumon["contact_name"] == "Peter"
    assert kumon["capacity_lph"] == 500
    assert kumon["next_due_date"] == "2025-12-10"
    assert kumon["has_open_fault"] is True
    assert kumon["pending_balance_kes"] == 23750.0
    assert kumon["services"][0]["extracted_telemetry"]["tds_ppm"] == 14.0
    assert kumon["services"][0]["extracted_telemetry"]["ph"] == 7.44
    assert kumon["services"][0]["extracted_telemetry"]["high_pressure_psi"] == 140.0

    maxica = by_id["client-maxica"]
    assert maxica["normalized_system_type"] == "Dialysis RO Plant"
    assert maxica["primary_phone"] == "0100127022"
    assert maxica["secondary_phone"] == "0712266273"
    assert maxica["next_due_date"] == "2025-12-07"


def test_legacy_delete_after_review_clears_duplicate_badge_and_dispatches_job_card(tmp_path: Path) -> None:
    client, headers = _make_client(tmp_path)

    commit = client.post(
        "/api/admin/legacy-clients/import/commit",
        headers=headers,
        json={"payload": SAMPLE_LEGACY_EXPORT},
    )
    assert commit.status_code == 200

    # Delete one duplicate row after review
    del_resp = client.delete("/api/admin/legacy-clients/dup-rowa-2", headers=headers)
    assert del_resp.status_code == 200
    assert del_resp.json()["deleted"] is True

    listed = client.get("/api/admin/legacy-clients", headers=headers)
    assert listed.status_code == 200
    by_id = {c["legacy_client_id"]: c for c in listed.json()["clients"]}
    assert "dup-rowa-2" not in by_id
    assert by_id["dup-rowa-1"]["is_potential_duplicate"] is False
    assert by_id["dup-rowa-1"]["duplicate_group_size"] == 1

    # Update missing location + log follow-up call on KUMON FRESH
    patch_resp = client.patch(
        "/api/admin/legacy-clients/client-kumon",
        headers=headers,
        json={
            "site_location": "Ruiru Industrial Park",
            "follow_up_status": "FOLLOW_UP_ACTIVE",
            "follow_up_outcome": "SERVICE_APPROVED",
            "client_feedback": "Client confirmed technician can come tomorrow morning.",
        },
    )
    assert patch_resp.status_code == 200
    patched = patch_resp.json()["client"]
    assert patched["site_location"] == "Ruiru Industrial Park"
    assert "MISSING_LOCATION" not in patched["data_quality_flags"]

    # Convert follow-up into a live Dispatched Job Card
    dispatch_resp = client.post(
        "/api/admin/legacy-clients/client-kumon/create-job-card",
        headers=headers,
        json={
            "assigned_technician": "tech-01",
            "urgency": "Critical",
            "work_done_description": "Inspect RO leakage and replace membrane seals",
            "create_asset_channel": True,
        },
    )
    assert dispatch_resp.status_code == 200
    ddata = dispatch_resp.json()
    assert ddata["client"]["follow_up_status"] == "JOB_CARD_CREATED"
    assert ddata["client"]["linked_job_card_id"] == ddata["job_card"]["id"]
    assert ddata["client"]["promoted_asset_id"]
    # Technician pre-checklist recommendation includes fault context, never pricing
    rec_text = ddata["job_card"].get("pre_checklist_recommendation") or ""
    assert "leackage" in rec_text.lower()
    assert "23750" not in rec_text
