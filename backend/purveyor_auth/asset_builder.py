"""Value-Based Asset System Builder (Frappe/ERPNext BOM Valuation + Filter/Backwash + Mobile Sync).

Modeled after Frappe Manufacturing (BOM & Assembly Valuation):
1. Authoritative server-side roll-up:
   line_value = qty * valuation_rate
   components_total_value = sum(line_value)
   assembly_and_commissioning_cost = sum(assembly_cost_lines)
   total_asset_build_value = components_total_value + assembly_and_commissioning_cost
2. Transactional `on_commission_asset_build`:
   - Persists the Asset System Build, Component BOM items, Technical Data Sheet, and Operator Checklist
   - Pushes ERPNext BOM, Stock Entry (Manufacture / Material Issue), and Asset records (KES)
   - Spawns FilterMediaUnit records for every `is_filter_consumable` row with AUTOMATIC vs. MANUAL backwash schedules
   - Optionally records the commissioning baseline camera meter reading (`m³`)
   - Binds AssetQrAccess to the site geofence (`site_lat`, `site_lng`, `geofence_radius_m`)
   - Creates `#asset-<asset_id>` chat channel and posts `ASSET_COMMISSIONED_CARD` from `ENGINE_PROGRAM`
3. Exposes the machine-specific Operator Checklist (including Chemical Tank Level thresholds) to QR-scoped Operators
   without ever leaking internal BOM valuation or ERPNext build costs.
"""

from __future__ import annotations

from datetime import datetime
from enum import Enum
import re
from typing import Any, Optional
import uuid

from pydantic import BaseModel, Field

from frappe.frappe_sync import FrappeSyncAdapter
from .chat_service import ChatMessageKind
from .database import PurveyorDatabase
from .models import SubjectType
from .security import generate_opaque_token, normalize_email, normalize_phone
from .service import AuthServiceError, PurveyorAuthService
from .time_authority import ensure_utc


class AssetSystemType(str, Enum):
    RO_PLANT = "RO_Plant"
    UF_SYSTEM = "UF_System"
    MILK_ATM = "Milk_ATM"
    BOREHOLE_PURIFIER = "Borehole_Purifier"
    IRON_MANGANESE_PLANT = "Iron_Manganese_Plant"
    SOFTENER_PLANT = "Softener_Plant"
    CUSTOM = "Custom"


class FilterTechnologyType(str, Enum):
    SAND_MULTIMEDIA = "Sand_Multimedia"
    ACTIVATED_CARBON = "Activated_Carbon"
    SEDIMENT_CARTRIDGE = "Sediment_Cartridge"
    RO_MEMBRANE = "RO_Membrane"
    IRON_MANGANESE = "Iron_Manganese"
    WATER_SOFTENER = "Water_Softener"


class FilterHeadType(str, Enum):
    AUTOMATIC = "AUTOMATIC"
    MANUAL = "MANUAL"


class AutoScheduleMode(str, Enum):
    DAILY = "DAILY"
    EVERY_N_DAYS = "EVERY_N_DAYS"


class OperatorCheckCadence(str, Enum):
    WEEKLY = "WEEKLY"
    BI_WEEKLY = "BI_WEEKLY"


class OperatorChecklistType(str, Enum):
    CHEMICAL_TANK_LEVEL = "CHEMICAL_TANK_LEVEL"
    CAMERA_METER_CAPTURE = "CAMERA_METER_CAPTURE"
    AUTO_HEAD_VERIFICATION = "AUTO_HEAD_VERIFICATION"
    VISUAL_PRESSURE = "VISUAL_PRESSURE"
    GENERAL = "GENERAL"


class AssetBuildComponentItemPayload(BaseModel):
    line_id: Optional[str] = None
    erpnext_item_code: str = Field(..., min_length=1)
    item_name: str = Field(..., min_length=1)
    qty: float = Field(..., gt=0.0)
    uom: str = Field(default="Nos", min_length=1)
    valuation_rate: float = Field(default=0.0, ge=0.0)
    line_value: Optional[float] = None
    is_filter_consumable: bool = False
    technology_type: Optional[FilterTechnologyType] = None
    rated_volume_capacity_m3: Optional[float] = Field(default=None, gt=0.0)
    rated_contaminant_load: Optional[float] = Field(default=None, ge=0.0)
    head_type: Optional[FilterHeadType] = None
    auto_schedule_mode: Optional[AutoScheduleMode] = None
    auto_interval_days: Optional[int] = Field(default=None, ge=1, le=90)
    auto_cycles_per_interval: Optional[int] = Field(default=None, ge=1, le=24)
    operator_check_cadence: Optional[OperatorCheckCadence] = None
    backwash_volume_threshold_m3: Optional[float] = Field(default=None, gt=0.0)


class AssemblyCostLinePayload(BaseModel):
    cost_id: Optional[str] = None
    label: str = Field(..., min_length=1)
    category: str = Field(default="Assembly_Labor")
    amount: float = Field(default=0.0, ge=0.0)
    notes: str = ""


class AssetTechnicalDataSheetPayload(BaseModel):
    design_flow_m3h: Optional[float] = Field(default=None, ge=0.0)
    recovery_rate_pct: Optional[float] = Field(default=None, ge=0.0, le=100.0)
    operating_pressure_bar: Optional[float] = Field(default=None, ge=0.0)
    target_tds_ppm: Optional[float] = Field(default=None, ge=0.0)
    pump_spec: str = ""
    power_spec: str = ""
    spec_sheet_url: Optional[str] = None
    custom_specs: dict[str, str] = Field(default_factory=dict)


class AssetOperatorChecklistItemPayload(BaseModel):
    item_id: Optional[str] = None
    check_type: OperatorChecklistType = OperatorChecklistType.GENERAL
    title: str = Field(..., min_length=1)
    instructions: str = ""
    required: bool = True
    chemical_name: Optional[str] = None
    tank_capacity_liters: Optional[float] = Field(default=None, gt=0.0)
    low_level_alert_pct: Optional[float] = Field(default=None, ge=0.0, le=100.0)
    cadence: str = Field(default="DAILY")
    target_min: Optional[float] = None
    target_max: Optional[float] = None
    unit_label: Optional[str] = None


class AssetAllowedContactPayload(BaseModel):
    contact: str = Field(..., min_length=3)
    name: str = Field(..., min_length=1)
    role: str = Field(default="Operator")


class AssetSystemBuildRequest(BaseModel):
    build_id: Optional[str] = None
    build_code: Optional[str] = None
    asset_id: str = Field(..., min_length=2, max_length=64)
    asset_name: str = Field(..., min_length=2, max_length=128)
    system_type: AssetSystemType = AssetSystemType.RO_PLANT
    client_name: str = Field(..., min_length=2)
    erpnext_customer_id: str = Field(..., min_length=2)
    site_name: str = Field(..., min_length=2)
    site_location: str = ""
    site_lat: float = Field(..., ge=-90.0, le=90.0)
    site_lng: float = Field(..., ge=-180.0, le=180.0)
    geofence_radius_m: float = Field(default=200.0, ge=25.0, le=5000.0)
    baseline_meter_reading_m3: float = Field(default=0.0, ge=0.0)
    baseline_meter_photo_uri: Optional[str] = None
    site_image_url: Optional[str] = None
    currency: str = Field(default="KES", min_length=3, max_length=8)
    components: list[AssetBuildComponentItemPayload] = Field(default_factory=list)
    assembly_cost_lines: list[AssemblyCostLinePayload] = Field(default_factory=list)
    data_sheet: AssetTechnicalDataSheetPayload = Field(default_factory=AssetTechnicalDataSheetPayload)
    operator_checklist: list[AssetOperatorChecklistItemPayload] = Field(default_factory=list)
    allowed_contacts: list[AssetAllowedContactPayload] = Field(default_factory=list)


class CommissionAssetBuildOptions(BaseModel):
    create_erpnext_bom: bool = True
    create_erpnext_stock_entry: bool = True
    create_erpnext_asset: bool = True
    source_warehouse: str = "Main Depot - PURV"
    commissioned_by: str = "admin"


class SaveAssetBuildTemplateRequest(BaseModel):
    template_name: str = Field(..., min_length=2, max_length=120)
    system_type: AssetSystemType = AssetSystemType.RO_PLANT
    description: str = ""
    components: list[AssetBuildComponentItemPayload] = Field(default_factory=list)
    assembly_cost_lines: list[AssemblyCostLinePayload] = Field(default_factory=list)
    data_sheet: AssetTechnicalDataSheetPayload = Field(default_factory=AssetTechnicalDataSheetPayload)
    operator_checklist: list[AssetOperatorChecklistItemPayload] = Field(default_factory=list)


class OperatorChecklistResponseItem(BaseModel):
    item_id: str
    checked: bool = True
    numeric_value: Optional[float] = None
    tank_level_pct: Optional[float] = None
    notes: str = ""
    photo_uri: Optional[str] = None


class OperatorChecklistSubmissionRequest(BaseModel):
    idempotency_key: str = Field(..., min_length=4, max_length=128)
    responses: list[OperatorChecklistResponseItem] = Field(default_factory=list)
    device_timestamp: Optional[datetime] = None


def compute_asset_build_valuation(
    components: list[AssetBuildComponentItemPayload],
    assembly_cost_lines: list[AssemblyCostLinePayload],
) -> tuple[list[dict[str, Any]], list[dict[str, Any]], float, float, float]:
    """Authoritative Frappe-style BOM & Assembly valuation roll-up."""
    normalized_components: list[dict[str, Any]] = []
    components_total = 0.0
    for idx, comp in enumerate(components):
        line_val = round(float(comp.qty) * float(comp.valuation_rate), 2)
        components_total += line_val
        dumped = comp.model_dump(mode="json")
        dumped["line_id"] = comp.line_id or f"comp-{idx + 1}-{uuid.uuid4().hex[:8]}"
        dumped["line_value"] = line_val
        if comp.is_filter_consumable:
            if not dumped.get("technology_type"):
                dumped["technology_type"] = FilterTechnologyType.SAND_MULTIMEDIA.value
            if not dumped.get("head_type"):
                dumped["head_type"] = FilterHeadType.MANUAL.value
            if not dumped.get("rated_volume_capacity_m3"):
                dumped["rated_volume_capacity_m3"] = 1000.0
            if dumped["head_type"] == FilterHeadType.AUTOMATIC.value:
                dumped["auto_schedule_mode"] = dumped.get("auto_schedule_mode") or AutoScheduleMode.DAILY.value
                dumped["auto_interval_days"] = (
                    1
                    if dumped["auto_schedule_mode"] == AutoScheduleMode.DAILY.value
                    else int(dumped.get("auto_interval_days") or 3)
                )
                dumped["auto_cycles_per_interval"] = int(dumped.get("auto_cycles_per_interval") or 1)
                dumped["operator_check_cadence"] = (
                    dumped.get("operator_check_cadence") or OperatorCheckCadence.WEEKLY.value
                )
            else:
                dumped["auto_schedule_mode"] = None
                dumped["auto_interval_days"] = None
                dumped["auto_cycles_per_interval"] = None
                dumped["operator_check_cadence"] = None
        normalized_components.append(dumped)

    normalized_costs: list[dict[str, Any]] = []
    assembly_total = 0.0
    for idx, line in enumerate(assembly_cost_lines):
        amt = round(float(line.amount), 2)
        assembly_total += amt
        dumped_cost = line.model_dump(mode="json")
        dumped_cost["cost_id"] = line.cost_id or f"cost-{idx + 1}-{uuid.uuid4().hex[:8]}"
        dumped_cost["amount"] = amt
        normalized_costs.append(dumped_cost)

    components_total = round(components_total, 2)
    assembly_total = round(assembly_total, 2)
    grand_total = round(components_total + assembly_total, 2)
    return normalized_components, normalized_costs, components_total, assembly_total, grand_total


def _format_auto_schedule(
    mode: Optional[str],
    interval_days: Optional[int],
    cycles_per_interval: Optional[int],
) -> Optional[str]:
    if not mode:
        return None
    cycles = int(cycles_per_interval or 1)
    if mode == AutoScheduleMode.DAILY.value:
        return f"DAILY ({cycles}x/day)"
    days = int(interval_days or 3)
    return f"EVERY_{days}_DAYS ({cycles}x/{days}d)"


def _sanitize_slug(raw: str) -> str:
    cleaned = re.sub(r"[^A-Za-z0-9_-]+", "-", raw.strip()).strip("-")
    return cleaned.upper() or f"UNIT-{uuid.uuid4().hex[:6].upper()}"


def _scope_build_item_id(
    build_id: str,
    raw_id: Optional[str],
    fallback_prefix: str,
    idx: int,
    seen: set[str],
) -> str:
    """Scope component line_id / checklist item_id uniquely to build_id to avoid PK collisions across template-derived builds."""
    base = (raw_id or f"{fallback_prefix}-{idx + 1}").strip()
    prefix = f"{build_id}-"
    scoped = base if base.startswith(prefix) else f"{prefix}{base}"
    candidate = scoped
    suffix = 2
    while candidate in seen:
        candidate = f"{scoped}-{suffix}"
        suffix += 1
    seen.add(candidate)
    return candidate


class AssetBuilderService:
    """Orchestrates Value-Based Asset System Builds, Templates, Commissioning & Scoped Operator Checklists."""

    def __init__(
        self,
        auth_service: PurveyorAuthService,
        db: PurveyorDatabase,
        frappe_sync: Optional[FrappeSyncAdapter] = None,
        chat_service: Optional[Any] = None,
        plant_health_service: Optional[Any] = None,
    ) -> None:
        self.auth = auth_service
        self.db = db
        self.frappe_sync = frappe_sync or FrappeSyncAdapter()
        self.chat_service = chat_service
        self.plant_health_service = plant_health_service

    def _scope_components(
        self,
        components: list[dict[str, Any]],
        build_id: str,
    ) -> list[dict[str, Any]]:
        seen: set[str] = set()
        scoped: list[dict[str, Any]] = []
        for idx, comp in enumerate(components):
            d = dict(comp)
            d["line_id"] = _scope_build_item_id(build_id, d.get("line_id"), "comp", idx, seen)
            scoped.append(d)
        return scoped

    def _normalize_checklist(
        self,
        items: list[AssetOperatorChecklistItemPayload],
        asset_id: str,
        build_id: Optional[str] = None,
    ) -> list[dict[str, Any]]:
        out: list[dict[str, Any]] = []
        seen: set[str] = set()
        slug = _sanitize_slug(asset_id)
        for idx, item in enumerate(items):
            d = item.model_dump(mode="json")
            if build_id:
                d["item_id"] = _scope_build_item_id(build_id, item.item_id, f"chk-{slug}", idx, seen)
            else:
                d["item_id"] = item.item_id or f"chk-{slug}-{idx + 1}"
            out.append(d)
        return out

    def save_draft_build(self, req: AssetSystemBuildRequest) -> dict[str, Any]:
        now = ensure_utc(self.auth.now())
        existing = (
            self.db.get_asset_system_build(req.build_id)
            if req.build_id
            else self.db.get_asset_system_build_by_asset_id(req.asset_id)
        )
        if existing and existing["status"] == "Commissioned":
            raise AuthServiceError(
                409,
                "BUILD_ALREADY_COMMISSIONED",
                f"Asset build {existing['build_id']} for {req.asset_id} is already commissioned",
            )

        build_id = existing["build_id"] if existing else (req.build_id or f"bld-{uuid.uuid4().hex[:10]}")
        build_code = (
            req.build_code
            or (existing["build_code"] if existing else f"BLD-{_sanitize_slug(req.asset_id)}")
        )
        (
            norm_components,
            norm_costs,
            components_total,
            assembly_total,
            grand_total,
        ) = compute_asset_build_valuation(req.components, req.assembly_cost_lines)
        norm_components = self._scope_components(norm_components, build_id)
        norm_checklist = self._normalize_checklist(req.operator_checklist, req.asset_id, build_id=build_id)

        build_record = {
            "build_id": build_id,
            "build_code": build_code,
            "asset_id": req.asset_id.strip(),
            "asset_name": req.asset_name.strip(),
            "system_type": req.system_type.value,
            "client_name": req.client_name.strip(),
            "erpnext_customer_id": req.erpnext_customer_id.strip(),
            "site_name": req.site_name.strip(),
            "site_location": req.site_location.strip(),
            "site_lat": req.site_lat,
            "site_lng": req.site_lng,
            "geofence_radius_m": req.geofence_radius_m,
            "baseline_meter_reading_m3": req.baseline_meter_reading_m3,
            "baseline_meter_photo_uri": req.baseline_meter_photo_uri,
            "site_image_url": (
                req.site_image_url
                if req.site_image_url is not None
                else (existing.get("site_image_url") if existing else None)
            ),
            "currency": (req.currency or "KES").upper(),
            "components_total_value": components_total,
            "assembly_and_commissioning_cost": assembly_total,
            "total_asset_build_value": grand_total,
            "assembly_cost_lines": norm_costs,
            "data_sheet": req.data_sheet.model_dump(mode="json"),
            "allowed_contacts": [c.model_dump(mode="json") for c in req.allowed_contacts],
            "status": "Draft",
            "created_at": existing["created_at"] if existing else now,
            "updated_at": now,
        }
        return self.db.save_asset_system_build(build_record, norm_components, norm_checklist)

    def on_commission_asset_build(
        self,
        build_id: str,
        options: Optional[CommissionAssetBuildOptions] = None,
    ) -> dict[str, Any]:
        """Authoritative commissioning transaction executed when the Dashboard commissions an Asset System Build."""
        opts = options or CommissionAssetBuildOptions()
        build = self.db.get_asset_system_build(build_id)
        if not build:
            raise AuthServiceError(404, "ASSET_BUILD_NOT_FOUND", f"Asset system build {build_id} not found")

        now = ensure_utc(self.auth.now())
        asset_id = build["asset_id"]
        currency = str(build.get("currency") or "KES")

        # Recompute valuation authoritatively from persisted BOM & assembly cost lines
        comp_models = [AssetBuildComponentItemPayload(**{k: v for k, v in c.items() if k in AssetBuildComponentItemPayload.model_fields}) for c in build["components"]]
        cost_models = [AssemblyCostLinePayload(**{k: v for k, v in l.items() if k in AssemblyCostLinePayload.model_fields}) for l in build["assembly_cost_lines"]]
        (
            norm_components,
            norm_costs,
            components_total,
            assembly_total,
            grand_total,
        ) = compute_asset_build_valuation(comp_models, cost_models)
        norm_components = self._scope_components(norm_components, build_id)

        # 1. ERPNext BOM, Stock Entry & Asset hooks (KES)
        erpnext_hooks: dict[str, Any] = {}
        erpnext_bom_id = build.get("erpnext_bom_id")
        erpnext_stock_entry_id = build.get("erpnext_stock_entry_id")
        erpnext_asset_id = build.get("erpnext_asset_id")

        if opts.create_erpnext_bom:
            erpnext_bom_id = erpnext_bom_id or f"BOM-{_sanitize_slug(asset_id)}-001"
            bom_payload = {
                "doctype": "BOM",
                "name": erpnext_bom_id,
                "item": asset_id,
                "item_name": build["asset_name"],
                "currency": currency,
                "quantity": 1,
                "operating_cost": assembly_total,
                "raw_material_cost": components_total,
                "total_cost": grand_total,
                "items": [
                    {
                        "item_code": c["erpnext_item_code"],
                        "item_name": c["item_name"],
                        "qty": c["qty"],
                        "uom": c["uom"],
                        "rate": c["valuation_rate"],
                        "amount": c["line_value"],
                    }
                    for c in norm_components
                ],
            }
            self.frappe_sync.push_doctype("BOM", bom_payload)
            erpnext_hooks["bom"] = bom_payload

        if opts.create_erpnext_stock_entry and norm_components:
            erpnext_stock_entry_id = erpnext_stock_entry_id or f"MAT-STE-BLD-{uuid.uuid4().hex[:8].upper()}"
            se_payload = {
                "doctype": "Stock Entry",
                "name": erpnext_stock_entry_id,
                "stock_entry_type": "Manufacture",
                "bom_no": erpnext_bom_id,
                "currency": currency,
                "from_warehouse": opts.source_warehouse,
                "posting_date": now.strftime("%Y-%m-%d"),
                "custom_asset_id": asset_id,
                "items": [
                    {
                        "item_code": c["erpnext_item_code"],
                        "item_name": c["item_name"],
                        "qty": c["qty"],
                        "uom": c["uom"],
                        "s_warehouse": opts.source_warehouse,
                        "basic_rate": c["valuation_rate"],
                        "amount": c["line_value"],
                    }
                    for c in norm_components
                ],
                "total_outgoing_value": components_total,
            }
            self.frappe_sync.push_doctype("Stock Entry", se_payload)
            erpnext_hooks["stock_entry"] = se_payload

        if opts.create_erpnext_asset:
            erpnext_asset_id = erpnext_asset_id or f"ERP-AST-{_sanitize_slug(asset_id)}"
            asset_payload = {
                "doctype": "Asset",
                "name": erpnext_asset_id,
                "asset_name": build["asset_name"],
                "item_code": asset_id,
                "customer": build["erpnext_customer_id"],
                "location": build["site_name"],
                "currency": currency,
                "gross_purchase_amount": grand_total,
                "purchase_date": now.strftime("%Y-%m-%d"),
                "custom_system_type": build["system_type"],
                "custom_site_lat": build["site_lat"],
                "custom_site_lng": build["site_lng"],
                "custom_geofence_radius_m": build["geofence_radius_m"],
            }
            self.frappe_sync.push_doctype("Asset", asset_payload)
            erpnext_hooks["asset"] = asset_payload

        # 2. Spawn FilterMediaUnit records for every `is_filter_consumable` BOM component
        spawned_filter_units: list[dict[str, Any]] = []
        design_flow = float((build.get("data_sheet") or {}).get("design_flow_m3h") or 2.0)
        if design_flow <= 0:
            design_flow = 2.0

        for idx, comp in enumerate(norm_components):
            if not comp.get("is_filter_consumable"):
                continue
            unit_id = comp.get("spawned_filter_unit_id") or f"FU-{_sanitize_slug(asset_id)}-{idx + 1:02d}"
            tech = str(comp.get("technology_type") or FilterTechnologyType.SAND_MULTIMEDIA.value)
            head_type = str(comp.get("head_type") or FilterHeadType.MANUAL.value)
            rated_cap = float(comp.get("rated_volume_capacity_m3") or 1000.0)
            bw_threshold = float(comp.get("backwash_volume_threshold_m3") or max(20.0, round(rated_cap * 0.12, 2)))
            auto_mode = comp.get("auto_schedule_mode")
            auto_interval = comp.get("auto_interval_days")
            auto_cycles = comp.get("auto_cycles_per_interval")
            check_cadence = comp.get("operator_check_cadence")

            if head_type == FilterHeadType.AUTOMATIC.value:
                schedule_str = _format_auto_schedule(auto_mode, auto_interval, auto_cycles)
                check_interval_days = 7 if check_cadence == OperatorCheckCadence.WEEKLY.value else 14
            else:
                schedule_str = None
                check_interval_days = 14

            fu = self.db.upsert_filter_unit(
                unit_id=unit_id,
                asset_id=asset_id,
                unit_name=comp["item_name"],
                media_type=tech.replace("_", " "),
                service_interval_days=90,
                cycles_since_reset=0,
                rated_capacity_m3=rated_cap,
                backwash_volume_threshold_m3=bw_threshold,
                bed_volume_m3=0.25,
                nominal_flow_rate_m3h=design_flow,
                max_turbidity_ntu=1.0,
                technology_type=tech,
                head_type=head_type,
                auto_head_recommended_schedule=schedule_str,
                auto_head_configured_schedule=schedule_str,
                auto_head_last_checked_at=now if head_type == FilterHeadType.AUTOMATIC.value else None,
                auto_head_check_interval_days=check_interval_days,
                max_delta_p_bar=1.5,
                replacement_part_item_code=comp["erpnext_item_code"],
                rated_contaminant_load=comp.get("rated_contaminant_load"),
                auto_schedule_mode=auto_mode,
                auto_interval_days=auto_interval,
                auto_cycles_per_interval=auto_cycles,
                operator_check_cadence=check_cadence,
            )
            comp["spawned_filter_unit_id"] = unit_id
            spawned_filter_units.append(fu)

        # 3. Record commissioning baseline volume capture (m³) if baseline photo or non-zero meter reading provided
        baseline_reading = None
        baseline_val = float(build.get("baseline_meter_reading_m3") or 0.0)
        baseline_photo = build.get("baseline_meter_photo_uri")
        if baseline_val > 0.0 or baseline_photo:
            baseline_idem = f"commission-baseline-{build['build_id']}"
            existing_baseline = self.db.get_volume_reading_by_idempotency_key(baseline_idem)
            if existing_baseline:
                baseline_reading = existing_baseline
            else:
                baseline_reading = self.db.save_volume_capture_reading(
                    {
                        "reading_id": f"vol-base-{uuid.uuid4().hex[:10]}",
                        "idempotency_key": baseline_idem,
                        "asset_id": asset_id,
                        "filter_unit_id": spawned_filter_units[0]["unit_id"] if spawned_filter_units else None,
                        "meter_type": "Mechanical_Register_m3",
                        "meter_serial_or_label": f"COMMISSION-BASELINE-{asset_id}",
                        "photo_uri": baseline_photo or f"content://purveyor/commission/{asset_id}_baseline.jpg",
                        "photo_remote_url": baseline_photo,
                        "confirmed_volume_m3": baseline_val,
                        "captured_at_device": now,
                        "monotonic_elapsed_ms": 0,
                        "server_received_at": now,
                        "clock_skew_seconds": 0.0,
                        "clock_skew_flagged": False,
                        "verification_flag": "Verified",
                        "recorded_by_subject_id": opts.commissioned_by,
                        "recorded_by_role": "Admin",
                    }
                )

        # 4. Bind AssetQrAccess to the site geofence (and sync updated coordinates if QR already exists)
        existing_qr = self.db.get_asset_qr_by_asset_id(asset_id)
        if existing_qr:
            synced = self.db.update_asset_geofence_by_asset_id(
                asset_id=asset_id,
                site_lat=float(build["site_lat"]),
                site_lng=float(build["site_lng"]),
                geofence_radius_m=float(build.get("geofence_radius_m") or 200.0),
                site_name=str(build.get("site_name") or existing_qr.get("site_name") or asset_id),
            )
            qr_record = synced.get("qr_access") or existing_qr
            qr_token_id = qr_record["qr_token_id"]
        else:
            qr_token_id = generate_opaque_token("qr")
            normalized_qr_contacts: list[dict[str, Any]] = []
            seen_contact_keys: set[str] = set()
            for raw_contact in build.get("allowed_contacts") or []:
                raw_phone = str(raw_contact.get("phone") or "").strip()
                raw_email = str(raw_contact.get("email") or "").strip()
                raw_generic = str(raw_contact.get("contact") or "").strip()
                if not raw_phone and raw_generic and "@" not in raw_generic:
                    raw_phone = raw_generic
                if not raw_email and raw_generic and "@" in raw_generic:
                    raw_email = raw_generic

                norm_phone = normalize_phone(raw_phone) if raw_phone else None
                norm_email = normalize_email(raw_email) if raw_email else None
                primary_contact = norm_phone or norm_email
                if not primary_contact:
                    continue

                entry_keys = {k for k in (norm_phone, norm_email) if k}
                if entry_keys & seen_contact_keys:
                    continue
                seen_contact_keys.update(entry_keys)

                raw_role = str(raw_contact.get("role") or "Operator").strip().lower()
                canonical_role = (
                    "Client_Signer"
                    if raw_role in ("client_signer", "client", "client signer")
                    else "Operator"
                )
                contact_name = str(
                    raw_contact.get("contact_name") or raw_contact.get("name") or primary_contact
                ).strip()
                normalized_qr_contacts.append(
                    {
                        "contact": primary_contact,
                        "phone": norm_phone,
                        "email": norm_email,
                        "name": contact_name,
                        "contact_name": contact_name,
                        "role": canonical_role,
                    }
                )
            qr_record = self.db.create_asset_qr_access(
                qr_token_id=qr_token_id,
                asset_id=asset_id,
                site_name=build["site_name"],
                site_lat=float(build["site_lat"]),
                site_lng=float(build["site_lng"]),
                geofence_radius_m=float(build["geofence_radius_m"]),
                allowed_contacts=normalized_qr_contacts,
                is_active=True,
                expires_at=None,
                created_at=now,
            )

        # 5. Create `#asset-<asset_id>` chat channel & emit `ASSET_COMMISSIONED_CARD` from ENGINE_PROGRAM
        chat_channel: Optional[dict[str, Any]] = None
        commissioned_card: Optional[dict[str, Any]] = None
        chat_channel_id: Optional[str] = None
        if self.chat_service is not None:
            chat_channel = self.chat_service.ensure_channel_for_asset(
                asset_id=asset_id,
                site_name=build["site_name"],
                system_type=build["system_type"],
            )
            chat_channel_id = chat_channel["channel_id"]
            auto_count = sum(1 for u in spawned_filter_units if u.get("head_type") == "AUTOMATIC")
            manual_count = sum(1 for u in spawned_filter_units if u.get("head_type") == "MANUAL")
            chem_checks = [
                c for c in build["operator_checklist"] if c.get("check_type") == OperatorChecklistType.CHEMICAL_TANK_LEVEL.value
            ]
            body_text = (
                f"Asset Commissioned: {build['asset_name']} ({asset_id}) at {build['site_name']} "
                f"• {len(spawned_filter_units)} filter unit(s) ({auto_count} Auto / {manual_count} Manual) "
                f"• {len(build['operator_checklist'])} operator checklist item(s) ({len(chem_checks)} chemical tank monitor(s)) "
                f"• Baseline: {baseline_val:.2f} m³ "
                f"• Build Value: {currency} {grand_total:,.2f}"
            )
            commissioned_card = self.chat_service.emit_engine_chat_card(
                asset_id=asset_id,
                message_kind=ChatMessageKind.ASSET_COMMISSIONED_CARD,
                body_text=body_text,
                occurred_at=now,
                idempotency_key=f"eng-commissioned-{build['build_id']}",
                site_name=build["site_name"],
                system_type=build["system_type"],
                structured_payload={
                    "card_title": f"Asset Commissioned: {build['asset_name']}",
                    "build_id": build["build_id"],
                    "build_code": build["build_code"],
                    "asset_id": asset_id,
                    "asset_name": build["asset_name"],
                    "system_type": build["system_type"],
                    "client_name": build["client_name"],
                    "site_name": build["site_name"],
                    "site_lat": build["site_lat"],
                    "site_lng": build["site_lng"],
                    "geofence_radius_m": build["geofence_radius_m"],
                    "baseline_meter_reading_m3": baseline_val,
                    "qr_token_id": qr_token_id,
                    "filter_units_spawned": [
                        {
                            "unit_id": u["unit_id"],
                            "unit_name": u["unit_name"],
                            "technology_type": u["technology_type"],
                            "head_type": u["head_type"],
                            "auto_head_configured_schedule": u.get("auto_head_configured_schedule"),
                            "operator_check_cadence": u.get("operator_check_cadence"),
                        }
                        for u in spawned_filter_units
                    ],
                    "operator_checklist_count": len(build["operator_checklist"]),
                    "currency": currency,
                    "components_total_value": components_total,
                    "assembly_and_commissioning_cost": assembly_total,
                    "total_asset_build_value": grand_total,
                    "erpnext_bom_id": erpnext_bom_id,
                    "erpnext_stock_entry_id": erpnext_stock_entry_id,
                    "erpnext_asset_id": erpnext_asset_id,
                    "quick_action": "OPEN_OPERATOR_CHECKLIST",
                    "quick_action_label": "Open Machine Checklist",
                },
            )

        # 6. Persist commissioned build state and spawned filter unit references
        updated_build = self.db.save_asset_system_build(
            {
                **build,
                "currency": currency,
                "components_total_value": components_total,
                "assembly_and_commissioning_cost": assembly_total,
                "total_asset_build_value": grand_total,
                "assembly_cost_lines": norm_costs,
                "status": "Commissioned",
                "erpnext_bom_id": erpnext_bom_id,
                "erpnext_stock_entry_id": erpnext_stock_entry_id,
                "erpnext_asset_id": erpnext_asset_id,
                "qr_token_id": qr_token_id,
                "chat_channel_id": chat_channel_id,
                "commissioned_by": opts.commissioned_by,
                "commissioned_at": now,
                "updated_at": now,
            },
            norm_components,
            build["operator_checklist"],
        )

        return {
            "build": updated_build,
            "valuation": {
                "currency": currency,
                "components_total_value": components_total,
                "assembly_and_commissioning_cost": assembly_total,
                "total_asset_build_value": grand_total,
            },
            "filter_units": spawned_filter_units,
            "baseline_reading": baseline_reading,
            "asset_qr_access": qr_record,
            "chat_channel": chat_channel,
            "commissioned_card": commissioned_card,
            "erpnext": erpnext_hooks,
            "server_time_utc": now.isoformat(),
        }

    def create_and_commission_build(
        self,
        req: AssetSystemBuildRequest,
        options: Optional[CommissionAssetBuildOptions] = None,
    ) -> dict[str, Any]:
        draft = self.save_draft_build(req)
        return self.on_commission_asset_build(draft["build_id"], options)

    def save_template(self, req: SaveAssetBuildTemplateRequest, created_by: str = "admin") -> dict[str, Any]:
        now = ensure_utc(self.auth.now())
        (
            norm_components,
            norm_costs,
            components_total,
            assembly_total,
            grand_total,
        ) = compute_asset_build_valuation(req.components, req.assembly_cost_lines)
        template_payload = {
            "currency": "KES",
            "components": norm_components,
            "assembly_cost_lines": norm_costs,
            "components_total_value": components_total,
            "assembly_and_commissioning_cost": assembly_total,
            "total_asset_build_value": grand_total,
            "data_sheet": req.data_sheet.model_dump(mode="json"),
            "operator_checklist": [c.model_dump(mode="json") for c in req.operator_checklist],
        }
        return self.db.save_asset_build_template(
            {
                "template_id": f"tpl-{uuid.uuid4().hex[:10]}",
                "template_name": req.template_name.strip(),
                "system_type": req.system_type.value,
                "description": req.description.strip(),
                "template_payload": template_payload,
                "created_by": created_by,
                "created_at": now,
                "updated_at": now,
            }
        )

    def get_operator_checklist_for_asset(
        self,
        asset_id: str,
        session: Optional[dict[str, Any]] = None,
        is_admin: bool = False,
    ) -> dict[str, Any]:
        """Returns the asset-scoped operator checklist & technical data sheet (zero internal valuation/BOM fields)."""
        if not is_admin:
            if not session:
                raise AuthServiceError(401, "UNAUTHORIZED", "Authentication required")
            self.auth.enforce_roles(
                session,
                {SubjectType.OPERATOR, SubjectType.CLIENT_SIGNER, SubjectType.TECHNICIAN},
            )
            self.auth.enforce_asset_scope(session, asset_id)

        build = self.db.get_asset_system_build_by_asset_id(asset_id)
        checklist = self.db.list_asset_operator_checklist_by_asset(asset_id)
        filter_units = self.db.list_filter_units(asset_id)
        public_base = (getattr(self.auth.config, "public_base_url", "") or "").strip().rstrip("/")
        raw_sheets = self.db.list_asset_datasheets(asset_id=asset_id)
        datasheets = [
            {
                **s,
                "content_path": f"/api/ops/datasheets/{s['datasheet_id']}/content",
                "content_url": (
                    f"{public_base}/api/ops/datasheets/{s['datasheet_id']}/content"
                    if public_base
                    else f"/api/ops/datasheets/{s['datasheet_id']}/content"
                ),
            }
            for s in raw_sheets
        ]
        data_sheet = dict(build["data_sheet"]) if build and build.get("data_sheet") else {}
        if datasheets and not data_sheet.get("spec_sheet_url"):
            data_sheet["spec_sheet_url"] = datasheets[0]["content_url"]

        # Strip all internal valuation / ERPNext BOM fields strictly from operator-facing payload
        return {
            "asset_id": asset_id,
            "asset_name": build["asset_name"] if build else asset_id,
            "system_type": build["system_type"] if build else "RO_Plant",
            "site_name": build["site_name"] if build else "",
            "site_location": build["site_location"] if build else "",
            "baseline_meter_reading_m3": build["baseline_meter_reading_m3"] if build else 0.0,
            "data_sheet": data_sheet,
            "datasheets": datasheets,
            "operator_checklist": checklist,
            "filter_units": [
                {
                    "unit_id": u["unit_id"],
                    "unit_name": u["unit_name"],
                    "technology_type": u["technology_type"],
                    "head_type": u["head_type"],
                    "auto_schedule_mode": u.get("auto_schedule_mode"),
                    "auto_interval_days": u.get("auto_interval_days"),
                    "auto_cycles_per_interval": u.get("auto_cycles_per_interval"),
                    "auto_head_configured_schedule": u.get("auto_head_configured_schedule"),
                    "operator_check_cadence": u.get("operator_check_cadence"),
                    "rated_capacity_m3": u["rated_capacity_m3"],
                    "lifecycle_status": u["lifecycle_status"],
                }
                for u in filter_units
            ],
            "server_time_utc": ensure_utc(self.auth.now()).isoformat(),
        }

    def submit_operator_checklist(
        self,
        asset_id: str,
        req: OperatorChecklistSubmissionRequest,
        session: Optional[dict[str, Any]] = None,
        is_admin: bool = False,
    ) -> dict[str, Any]:
        if not is_admin:
            if not session:
                raise AuthServiceError(401, "UNAUTHORIZED", "Authentication required")
            self.auth.enforce_roles(
                session,
                {SubjectType.OPERATOR, SubjectType.CLIENT_SIGNER, SubjectType.TECHNICIAN},
            )
            self.auth.enforce_asset_scope(session, asset_id)

        now = ensure_utc(self.auth.now())
        checklist_items = {
            item["item_id"]: item for item in self.db.list_asset_operator_checklist_by_asset(asset_id)
        }

        low_chemical_alerts: list[dict[str, Any]] = []
        for resp in req.responses:
            definition = checklist_items.get(resp.item_id)
            if (
                definition
                and definition.get("check_type") == OperatorChecklistType.CHEMICAL_TANK_LEVEL.value
                and resp.tank_level_pct is not None
                and definition.get("low_level_alert_pct") is not None
                and float(resp.tank_level_pct) <= float(definition["low_level_alert_pct"])
            ):
                low_chemical_alerts.append(
                    {
                        "item_id": resp.item_id,
                        "title": definition["title"],
                        "chemical_name": definition.get("chemical_name") or definition["title"],
                        "tank_capacity_liters": definition.get("tank_capacity_liters"),
                        "tank_level_pct": float(resp.tank_level_pct),
                        "low_level_alert_pct": float(definition["low_level_alert_pct"]),
                    }
                )

        submitted_by_id = "admin" if is_admin else str(session["subject_id"])  # type: ignore[index]
        submitted_by_role = "Admin" if is_admin else str(session["role"])  # type: ignore[index]

        saved, deduplicated = self.db.save_operator_checklist_submission_idempotent(
            {
                "submission_id": f"chksub-{uuid.uuid4().hex[:10]}",
                "idempotency_key": req.idempotency_key,
                "asset_id": asset_id,
                "submitted_by_id": submitted_by_id,
                "submitted_by_role": submitted_by_role,
                "responses": [r.model_dump(mode="json") for r in req.responses],
                "low_chemical_alerts": low_chemical_alerts,
                "device_timestamp": ensure_utc(req.device_timestamp) if req.device_timestamp else now,
                "server_received_at": now,
            }
        )

        # Emit automated chemical low-level alert to #asset-<asset_id> when threshold breached
        if not deduplicated and low_chemical_alerts and self.chat_service is not None:
            for alert in low_chemical_alerts:
                self.chat_service.emit_engine_chat_card(
                    asset_id=asset_id,
                    message_kind=ChatMessageKind.FILTER_CHANGE_ALERT,
                    body_text=(
                        f"[WARNING] Low Chemical Tank Level: {alert['chemical_name']} at "
                        f"{alert['tank_level_pct']:.0f}% (alert threshold ≤ {alert['low_level_alert_pct']:.0f}%)"
                    ),
                    occurred_at=now,
                    idempotency_key=f"eng-chem-{req.idempotency_key}-{alert['item_id']}",
                    structured_payload={
                        "card_title": f"Low Chemical Alert: {alert['chemical_name']}",
                        "alert_type": "LOW_CHEMICAL_TANK",
                        "chemical_name": alert["chemical_name"],
                        "tank_capacity_liters": alert["tank_capacity_liters"],
                        "tank_level_pct": alert["tank_level_pct"],
                        "low_level_alert_pct": alert["low_level_alert_pct"],
                        "quick_action": "CREATE_INVENTORY_REQUEST",
                        "quick_action_label": "Request Chemical Refill",
                    },
                )

        ro_sync_summary: Optional[dict[str, Any]] = None
        if not deduplicated and self.plant_health_service is not None:
            try:
                ro_sync_summary = self.plant_health_service.apply_operator_checklist_submission(
                    asset_id=asset_id,
                    checklist_items=checklist_items,
                    responses=[r.model_dump(mode="json") for r in req.responses],
                    actor=submitted_by_id,
                    submission_id=saved["submission_id"],
                )
            except Exception:
                ro_sync_summary = None

        return {
            "submission": saved,
            "deduplicated": deduplicated,
            "low_chemical_alerts": low_chemical_alerts,
            "ro_plant_health_synced": ro_sync_summary is not None,
            "ro_pm_codes_updated": (ro_sync_summary or {}).get("pm_codes_updated", []),
            "ro_alerts_emitted": (ro_sync_summary or {}).get("alerts_emitted", []),
            "server_time_utc": now.isoformat(),
        }
