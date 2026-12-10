"""Tests for Camera-Captured Volume (m³) & Capture-Timestamp Filter Lifecycle / RUL Engine."""

from __future__ import annotations

from datetime import datetime, timedelta, timezone
from fastapi.testclient import TestClient

from purveyor_auth.app import create_app
from purveyor_auth.config import AuthConfig
from purveyor_auth.volume_lifecycle import MechanicalDialInput, VolumeInputUnit, normalize_volume_to_m3


class MutableClock:
    def __init__(self, initial: datetime) -> None:
        self.current = initial

    def now(self) -> datetime:
        return self.current

    def advance(self, **kwargs: float) -> datetime:
        self.current = self.current + timedelta(**kwargs)
        return self.current


def _bootstrap_technician(clock: MutableClock):
    cfg = AuthConfig(database_path=":memory:", admin_api_key="test-admin-key")
    app = create_app(config=cfg, time_provider=clock.now)
    client = TestClient(app)
    headers = {"X-Admin-Key": "test-admin-key"}

    app.state.service.register_technician("tech-1", "alice_tech", "Alice Tech", "Pass123!")
    client.post(
        "/admin/devices/register",
        headers=headers,
        json={
            "device_id": "DEV-CAM-01",
            "device_label": "Pixel 9 Field Meter",
            "assigned_technician": "tech-1",
            "app_version": "1.2.0",
        },
    )
    client.post("/admin/devices/DEV-CAM-01/approve", headers=headers)

    login_resp = client.post(
        "/auth/technician/login",
        headers={"X-Device-Id": "DEV-CAM-01"},
        json={
            "username": "alice_tech",
            "password": "Pass123!",
            "device_id": "DEV-CAM-01",
            "location": {"lat": -1.286389, "lng": 36.817223, "accuracy_m": 8.0, "is_mock_location": False},
        },
    ).json()

    state = {"refresh_token": login_resp["refresh_token"], "access_token": login_resp["access_token"]}

    def get_tech_headers(refresh: bool = False) -> dict[str, str]:
        if refresh:
            ref = client.post(
                "/auth/refresh",
                headers={"X-Device-Id": "DEV-CAM-01"},
                json={
                    "refresh_token": state["refresh_token"],
                    "device_id": "DEV-CAM-01",
                    "location": {"lat": -1.286389, "lng": 36.817223, "accuracy_m": 8.0, "is_mock_location": False},
                },
            )
            assert ref.status_code == 200, ref.text
            data = ref.json()
            state["refresh_token"] = data["refresh_token"]
            state["access_token"] = data["access_token"]
        return {
            "Authorization": f"Bearer {state['access_token']}",
            "X-Device-Id": "DEV-CAM-01",
        }

    return app, client, headers, get_tech_headers


def test_unit_normalization_liters_and_mechanical_red_dials():
    assert normalize_volume_to_m3(value=2500.0, unit=VolumeInputUnit.LITERS) == 2.5
    dials = MechanicalDialInput(
        main_register_m3=12,
        dial_x0_1=0,
        dial_x0_01=0,
        dial_x0_001=4,
        dial_x0_0001=2,
    )
    assert normalize_volume_to_m3(mechanical_dials=dials) == 12.0042


def test_consecutive_camera_captures_compute_delta_flow_loading_backwash_rul_and_alerts():
    clock = MutableClock(datetime(2026, 4, 10, 8, 0, 0, tzinfo=timezone.utc))
    _, client, admin_headers, get_tech_headers = _bootstrap_technician(clock)

    # Configure a Filter Media Unit with 200 m³ rated capacity, 60 m³ backwash threshold,
    # 0.5 m³ bed volume, nominal 2.0 m³/h flow rate, max 1.0 NTU turbidity
    unit_resp = client.post(
        "/admin/assets/RO-PLANT-01/filter-units",
        headers=admin_headers,
        json={
            "unit_id": "FU-MULTIMEDIA-01",
            "unit_name": "Multimedia Sand Filter",
            "media_type": "Silica/Anthracite",
            "rated_capacity_m3": 200.0,
            "backwash_volume_threshold_m3": 60.0,
            "bed_volume_m3": 0.5,
            "nominal_flow_rate_m3h": 2.0,
            "max_turbidity_ntu": 1.0,
        },
    )
    assert unit_resp.status_code == 200

    # Capture 1 (Baseline): 100.0000 m³ via mechanical dials at T=0
    c1 = client.post(
        "/assets/RO-PLANT-01/volume-captures",
        headers=get_tech_headers(),
        json={
            "idempotency_key": "vol-cap-001",
            "filter_unit_id": "FU-MULTIMEDIA-01",
            "meter_type": "Mechanical_Register_m3",
            "meter_serial_or_label": "MTR-RO-01",
            "photo_uri": "content://purveyor/meters/cap1.jpg",
            "photo_sha256": "abc111",
            "ocr_suggested_volume_m3": 100.0,
            "ocr_confidence": 0.94,
            "mechanical_dials": {
                "main_register_m3": 100,
                "dial_x0_1": 0,
                "dial_x0_01": 0,
                "dial_x0_001": 0,
                "dial_x0_0001": 0,
            },
            "captured_at_device": clock.now().isoformat(),
            "monotonic_elapsed_ms": 100_000,
        },
    )
    assert c1.status_code == 200
    r1 = c1.json()["reading"]
    assert r1["confirmed_volume_m3"] == 100.0
    assert r1["delta_volume_m3"] is None
    assert r1["verification_flag"] == "Verified"

    # Advance 48 hours (cross-day) -> Capture 2: 172.0 m³ (ΔV = 72 m³, Δt = 48 h -> Q_avg = 1.5 m³/h)
    # Nominal Q = 2.0 -> Q_loss = (2.0 - 1.5)/2.0 = 25% -> triggers BOTH Backwash (>=60m³ & >=25% loss) and Flow Loss (>=20%)!
    # Also send turbidity = 1.4 NTU (> 1.0) and influent solids/organics/iron/TDS
    clock.advance(hours=48)
    tech_headers_day2 = get_tech_headers(refresh=True)
    c2 = client.post(
        "/assets/RO-PLANT-01/volume-captures",
        headers=tech_headers_day2,
        json={
            "idempotency_key": "vol-cap-002",
            "filter_unit_id": "FU-MULTIMEDIA-01",
            "meter_type": "Digital_Totalizer_m3",
            "photo_uri": "content://purveyor/meters/cap2.jpg",
            "photo_sha256": "abc222",
            "confirmed_volume_m3": 172_000.0,
            "input_unit": "L",  # 172,000 L == 172.0 m³
            "captured_at_device": clock.now().isoformat(),
            "monotonic_elapsed_ms": 100_000 + 48 * 3_600_000,
            "turbidity_ntu": 1.4,
            "influent_tss_mg_l": 25.0,
            "influent_toc_mg_l": 10.0,
            "influent_iron_mg_l": 2.0,
            "influent_tds_ppm": 500.0,
            "effluent_tds_ppm": 100.0,
        },
    )
    assert c2.status_code == 200
    body2 = c2.json()
    r2 = body2["reading"]
    assert r2["confirmed_volume_m3"] == 172.0
    assert r2["delta_volume_m3"] == 72.0
    assert r2["elapsed_hours_since_prev"] == 48.0
    assert r2["derived_flow_rate_m3h"] == 1.5
    assert r2["verification_flag"] == "Verified"

    unit = body2["updated_filter_units"][0]
    assert unit["cumulative_volume_m3"] == 72.0
    assert unit["bed_volumes_treated"] == 144.0  # 72 / 0.5
    assert unit["solids_loading_kg"] == 1.8  # 72 * 25 / 1000
    assert unit["adsorption_loading_kg"] == 0.72  # 72 * 10 / 1000
    assert unit["iron_loading_kg"] == 0.144  # 72 * 2 / 1000
    assert unit["contaminant_removed_kg"] == 28.8  # 72 * 400 / 1000
    assert unit["flow_loss_pct"] == 25.0
    assert unit["backwash_required"] is True
    assert unit["rul_remaining_m3"] == 128.0  # 200 - 72
    # Daily throughput = (72 / 48) * 24 = 36.0 m³/day -> RUL days = 128 / 36 = 3.56 days (Critical <= 7 days!)
    assert unit["daily_throughput_m3_day"] == 36.0
    assert unit["rul_estimated_days"] == 3.56
    assert unit["lifecycle_status"] == "Critical_Replace"

    alert_types = {a["alert_type"] for a in body2["alerts_triggered"]}
    assert {"BACKWASH_TRIGGER", "HYDRAULIC_FLOW_LOSS", "TURBIDITY_EXCEEDANCE", "RUL_CRITICAL"}.issubset(alert_types)

    # Idempotent replay returns same reading without double-counting volume
    replay = client.post(
        "/assets/RO-PLANT-01/volume-captures",
        headers=tech_headers_day2,
        json={
            "idempotency_key": "vol-cap-002",
            "filter_unit_id": "FU-MULTIMEDIA-01",
            "photo_uri": "content://purveyor/meters/cap2.jpg",
            "confirmed_volume_m3": 172.0,
            "captured_at_device": clock.now().isoformat(),
            "monotonic_elapsed_ms": 100_000 + 48 * 3_600_000,
        },
    )
    assert replay.status_code == 200
    assert replay.json()["idempotent_replay"] is True
    assert replay.json()["updated_filter_units"][0]["cumulative_volume_m3"] == 72.0

    # Recording backwash clears volume_since_backwash_m3 and backwash_required
    bw = client.post("/assets/RO-PLANT-01/filter-units/FU-MULTIMEDIA-01/backwash", headers=tech_headers_day2)
    assert bw.status_code == 200
    assert bw.json()["filter_unit"]["volume_since_backwash_m3"] == 0.0
    assert bw.json()["filter_unit"]["backwash_required"] is False


def test_negative_delta_rollover_and_clock_skew_preserve_valid_submissions():
    clock = MutableClock(datetime(2026, 4, 12, 10, 0, 0, tzinfo=timezone.utc))
    _, client, admin_headers, get_tech_headers = _bootstrap_technician(clock)

    client.post(
        "/admin/assets/RO-PLANT-02/filter-units",
        headers=admin_headers,
        json={
            "unit_id": "FU-CARB-02",
            "unit_name": "Activated Carbon Vessel",
            "media_type": "GAC",
            "rated_capacity_m3": 500.0,
            "backwash_volume_threshold_m3": 200.0,
            "bed_volume_m3": 0.25,
            "nominal_flow_rate_m3h": 3.0,
        },
    )

    # Baseline capture: 50.0 m³
    r1 = client.post(
        "/assets/RO-PLANT-02/volume-captures",
        headers=get_tech_headers(),
        json={
            "idempotency_key": "neg-001",
            "filter_unit_id": "FU-CARB-02",
            "photo_uri": "content://purveyor/m1.jpg",
            "confirmed_volume_m3": 50.0,
            "captured_at_device": clock.now().isoformat(),
            "monotonic_elapsed_ms": 50_000,
        },
    )
    assert r1.status_code == 200

    # Negative delta WITHOUT rollover flag -> saved as Needs_Review, cumulative volume NOT corrupted
    clock.advance(hours=5)
    r_neg = client.post(
        "/assets/RO-PLANT-02/volume-captures",
        headers=get_tech_headers(refresh=True),
        json={
            "idempotency_key": "neg-002",
            "filter_unit_id": "FU-CARB-02",
            "photo_uri": "content://purveyor/m2.jpg",
            "confirmed_volume_m3": 42.0,
            "is_meter_rollover_or_reset": False,
            "captured_at_device": clock.now().isoformat(),
            "monotonic_elapsed_ms": 50_000 + 5 * 3_600_000,
        },
    )
    assert r_neg.status_code == 200
    neg_body = r_neg.json()
    assert neg_body["reading"]["verification_flag"] == "Needs_Review"
    assert "NEGATIVE_DELTA_REVIEW" in neg_body["reading"]["anomaly_flags"]
    assert neg_body["updated_filter_units"][0]["cumulative_volume_m3"] == 0.0

    # Meter replaced / rolled over -> explicit rollover flag + 12-minute clock skew ->
    # Still ACCEPTED & Verified with CLOCK_SKEW_FLAGGED audit, using monotonic Δt (10 hours) cleanly!
    clock.advance(hours=5)
    skewed_device_time = clock.now() - timedelta(minutes=12)
    refreshed_headers = get_tech_headers(refresh=True)
    r_roll = client.post(
        "/assets/RO-PLANT-02/volume-captures",
        headers=refreshed_headers,
        json={
            "idempotency_key": "roll-003",
            "filter_unit_id": "FU-CARB-02",
            "photo_uri": "content://purveyor/m3.jpg",
            "confirmed_volume_m3": 15.0,
            "is_meter_rollover_or_reset": True,
            "is_offline_queued": False,
            "captured_at_device": skewed_device_time.isoformat(),
            "monotonic_elapsed_ms": 50_000 + 10 * 3_600_000,
        },
    )
    assert r_roll.status_code == 200
    roll_body = r_roll.json()
    assert roll_body["reading"]["verification_flag"] == "Verified"
    assert roll_body["reading"]["clock_skew_flagged"] is True
    assert "CLOCK_SKEW_FLAGGED" in roll_body["reading"]["anomaly_flags"]
    assert roll_body["reading"]["delta_volume_m3"] == 15.0
    assert roll_body["reading"]["elapsed_hours_since_prev"] == 10.0  # reconstructed via monotonic clock!
    assert roll_body["reading"]["derived_flow_rate_m3h"] == 1.5
    assert roll_body["updated_filter_units"][0]["cumulative_volume_m3"] == 15.0

    # Lifecycle summary endpoint returns unit, captures & alerts
    summary = client.get("/assets/RO-PLANT-02/filter-lifecycle", headers=refreshed_headers)
    assert summary.status_code == 200
    assert len(summary.json()["recent_volume_captures"]) == 3
    assert len(summary.json()["alerts"]) >= 1
