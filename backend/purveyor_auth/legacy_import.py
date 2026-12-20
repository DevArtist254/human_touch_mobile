"""Legacy Firebase/Firestore Client & Service History Import, Audit & Follow-Up Service.

Integrates historical client/machine service records from the previous Purveyor app into
the Dashboard Follow-Up Center while:
- Preserving every client row without auto-merging duplicates (flagging potential duplicate
  groups visually so admins can inspect and delete unwanted copies after review).
- Auto-repairing malformed legacy dates (e.g. `1025-09-10`, `20205-09-08`, `+020205-12-07`)
  and ignoring frozen `daysRemaining` snapshots in favor of live due-date countdowns.
- Parsing dirty phone strings (dual numbers, inline contact names, invalid digit lengths).
- Detecting open faults/recommendations and extracting water-quality/hydraulic telemetry
  embedded in free-text service logs.
- Converting any approved follow-up directly into a live Dispatched Job Card.
"""

from __future__ import annotations

from collections import Counter
from datetime import date, datetime, timedelta, timezone
import hashlib
import re
from typing import Any, Optional
import uuid

from pydantic import BaseModel, Field

from .chat_service import AssetChatService
from .database import PurveyorDatabase
from .job_cards import (
    BillingConfigPayload,
    DashboardDispatchJobCardRequest,
    JobCardService,
    WorkDoneItemPayload,
)
from .service import AuthServiceError, PurveyorAuthService
from .time_authority import ensure_utc


ALLOWED_LEGACY_FOLLOW_UP_STATUSES = {
    "OPEN",
    "FOLLOW_UP_ACTIVE",
    "DEFERRED",
    "DECLINED",
    "JOB_CARD_CREATED",
    "RESOLVED",
}

ALLOWED_LEGACY_FOLLOW_UP_OUTCOMES = {
    "PENDING_CALL",
    "CALLED_NO_ANSWER",
    "CLIENT_DEFERRED",
    "CLIENT_DECLINED_SERVICE",
    "QUOTE_REQUESTED",
    "SERVICE_APPROVED",
    "WRONG_OR_MISSING_CONTACT",
}

_HEALTHY_REPORT_PATTERNS = (
    re.compile(r"^\s*$"),
    re.compile(r"^\s*-?\s*(machine(s)?\s+)?(well|very\s+well|good|ok)\s*\.?\s*$", re.IGNORECASE),
    re.compile(
        r"^\s*-?\s*(in\s+)?(good|well)\s+(working\s+)?(condition|conditions|cinditin)\s*\.?\s*$",
        re.IGNORECASE,
    ),
    re.compile(
        r"^\s*-?\s*(machine(s)?\s*)?(well\s+)?(functioning|function|founctioning|working(\s+well|\s+properly|\s+very\s+well)?|ok)\s*(well|properly)?\s*\.?\s*$",
        re.IGNORECASE,
    ),
    re.compile(r"^\s*status\s+well\s*\.?\s*$", re.IGNORECASE),
    re.compile(r"^\s*machineworking\s+properly\s*\.?\s*$", re.IGNORECASE),
)

_FAULT_KEYWORDS = (
    "leak",
    "leack",
    "lickage",
    "fault",
    "recommend",
    "reccomend",
    "recomend",
    "needed",
    "need to",
    "needs to",
    "replace",
    "require",
    "issue",
    "major service",
    "not functional",
    "not working",
    "broken",
    "capacitor",
    "adaptor",
    "adapter",
    "adopter",
    "uv lamp",
    "uv light",
    "membrane",
    "dosing pump",
    "keypad",
    "ballcock",
    "ball cock",
    "antiscalant",
    "industrial salt",
    "disinfection",
    "regular service",
    "inlet valve",
    "brush",
    "coin acceptor",
    "plc",
    "ddg pump",
    "socket",
)


class LegacyImportRequest(BaseModel):
    payload: Any = Field(..., description="Raw legacy JSON export object or list of client documents")


class LegacyClientUpdateRequest(BaseModel):
    client_name: Optional[str] = None
    contact_name: Optional[str] = None
    primary_phone: Optional[str] = None
    secondary_phone: Optional[str] = None
    site_location: Optional[str] = None
    raw_machine_type: Optional[str] = None
    normalized_system_type: Optional[str] = None
    next_due_date: Optional[str] = None
    open_recommendation_text: Optional[str] = None
    has_open_fault: Optional[bool] = None
    pending_balance_kes: Optional[float] = Field(default=None, ge=0.0)
    follow_up_status: Optional[str] = None
    follow_up_outcome: Optional[str] = None
    client_feedback: Optional[str] = None
    next_reminder_at: Optional[datetime] = None
    clear_next_reminder: bool = False
    assigned_to: str = "Purveyor Support Desk"


class LegacyBulkDeleteRequest(BaseModel):
    legacy_client_ids: list[str] = Field(..., min_length=1)


class CreateJobCardFromLegacyRequest(BaseModel):
    assigned_technician: str = Field(..., min_length=1)
    assigned_technicians: list[str] = Field(default_factory=list)
    client_name: Optional[str] = None
    erpnext_customer_id: str = Field(default="CUST-LEGACY")
    site_name: Optional[str] = None
    site_location: Optional[str] = None
    system_type: Optional[str] = None
    job_type: Optional[str] = None
    urgency: str = Field(default="High")
    scheduled_at: Optional[datetime] = None
    pre_checklist_recommendation: Optional[str] = None
    work_done_description: Optional[str] = None
    source_warehouse: str = Field(default="Main Depot - PURV")
    create_asset_channel: bool = False
    asset_id: Optional[str] = None


def _clean_text(value: Any) -> str:
    if value is None:
        return ""
    return str(value).strip()


def _normalize_key_part(value: str) -> str:
    cleaned = re.sub(r"[^a-z0-9]+", " ", (value or "").lower()).strip()
    return re.sub(r"\s+", "-", cleaned)


def _extract_capacity_lph(raw_machine_type: str) -> Optional[int]:
    if not raw_machine_type:
        return None
    # Fix common OCR/typo mistakes like "RO 5OO LPH" or "RO 1OOO L/H"
    normalized = re.sub(r"(?<=\d)[oO]", "0", raw_machine_type)
    normalized = re.sub(r"(?<=\d)[oO]", "0", normalized)
    m = re.search(
        r"\b(\d{2,5})\s*(?:lph|l/h|l/p|lh|h/ph|/ph|ltrs?|l)\b",
        normalized,
        flags=re.IGNORECASE,
    )
    if m:
        val = int(m.group(1))
        if 50 <= val <= 50000:
            return val
    # Standalone capacity numbers after RO / UF (e.g. "RO 2000", "UF 6000", "domestic RO 100")
    m2 = re.search(r"\b(?:ro|uf|dialysis|dailisis)\s+(\d{3,5})\b", normalized, flags=re.IGNORECASE)
    if m2:
        val = int(m2.group(1))
        if 50 <= val <= 50000:
            return val
    return None


def _normalize_machine_type(raw_machine_type: str) -> tuple[str, str]:
    """Returns (display_system_type, duplicate_family_key)."""
    text = _clean_text(raw_machine_type)
    lower = text.lower()
    if not text or text in {"-", "n/a", "na", "pending"}:
        return "Custom System", "unknown"

    if any(tok in lower for tok in ("dialysis", "dialiysis", "dailisis")):
        return "Dialysis RO Plant", "dialysis-ro"
    if "pasteur" in lower:
        return "Pasteurizer", "pasteurizer"
    if "milk" in lower:
        return "Milk ATM", "milk-atm"
    if "salad" in lower:
        return "Salad ATM", "salad-atm"
    if re.search(r"\bro\b|\br0\b", lower):
        return "RO Plant", "ro-plant"
    if re.search(r"\buf\b", lower):
        return "UF System", "uf-system"
    if any(tok in lower for tok in ("vending", "wallmount", "wall mount", "cabinet", "filling", "tap", "refil")):
        return "Vending & Filling Station", "vending-station"
    if "rinser" in lower:
        return "Bottle Rinser", "bottle-rinser"
    if any(tok in lower for tok in ("fresh water", "rfesh water", "pure water", "purifier", "secondary filtration")):
        return "Water Purifier", "water-purifier"
    return "Custom System", _normalize_key_part(text) or "custom"


def _parse_phone_number(raw_phone: str) -> tuple[str, str, str, list[str]]:
    """Returns (primary_phone, secondary_phone, extracted_contact_name, flags)."""
    text = _clean_text(raw_phone)
    if not text:
        return "", "", "", ["MISSING_PHONE"]

    flags: list[str] = []
    contact_name = ""

    # Extract trailing name in parentheses e.g. "0794986602 (peter)"
    paren_match = re.search(r"\(([^)]+)\)", text)
    if paren_match:
        candidate = paren_match.group(1).strip()
        if any(ch.isalpha() for ch in candidate):
            contact_name = candidate.title()
            text = (text[: paren_match.start()] + text[paren_match.end() :]).strip()

    # Extract trailing "-name" e.g. "0721727177-irene"
    dash_match = re.search(r"[-–]\s*([A-Za-z][A-Za-z\s.]{1,40})$", text)
    if dash_match:
        if not contact_name:
            contact_name = dash_match.group(1).strip().title()
        text = text[: dash_match.start()].strip()

    # Split dual numbers by "/" or ","
    parts = [p.strip() for p in re.split(r"[/,;]+", text) if p.strip()]
    cleaned_numbers: list[str] = []
    for part in parts:
        digits = re.sub(r"[^\d+]", "", part)
        if digits:
            cleaned_numbers.append(digits)

    primary = cleaned_numbers[0] if cleaned_numbers else ""
    secondary = cleaned_numbers[1] if len(cleaned_numbers) > 1 else ""

    if not primary:
        flags.append("MISSING_PHONE")
    else:
        digits_only = re.sub(r"\D", "", primary)
        valid_ke = (
            (len(digits_only) == 10 and digits_only.startswith(("07", "01", "02")))
            or (len(digits_only) == 12 and digits_only.startswith("254"))
        )
        if not valid_ke:
            flags.append("INVALID_PHONE_FORMAT")

    return primary, secondary, contact_name, flags


def _parse_and_repair_date(raw_value: Any) -> tuple[Optional[str], bool, str]:
    """Parses YYYY-MM-DD and repairs obvious legacy year typos (1025 -> 2025, 20205 -> 2025).

    Returns (iso_yyyy_mm_dd_or_none, was_repaired, repair_note).
    """
    text = _clean_text(raw_value)
    if not text:
        return None, False, ""

    stripped = text.lstrip("+").strip()
    m = re.match(r"^(\d{3,6})-(\d{1,2})-(\d{1,2})$", stripped)
    if not m:
        # Try ISO datetime prefix
        iso_m = re.match(r"^(\d{4})-(\d{2})-(\d{2})T", stripped)
        if iso_m:
            try:
                dt = date(int(iso_m.group(1)), int(iso_m.group(2)), int(iso_m.group(3)))
                return dt.isoformat(), False, ""
            except ValueError:
                return None, False, f"Unparseable date '{text}'"
        return None, False, f"Unparseable date '{text}'"

    year_str, month_str, day_str = m.group(1), m.group(2), m.group(3)
    year = int(year_str)
    month = int(month_str)
    day = int(day_str)
    repaired = False
    note = ""

    if year < 2000 or year > 2035:
        repaired = True
        if year_str.startswith("10") and len(year_str) == 4:
            # e.g. 1025 -> 2025
            year = 2000 + int(year_str[2:])
        elif year_str.startswith(("02020", "2020")) and len(year_str) >= 5:
            # e.g. 20205 / 020205 -> 2025
            year = 2020 + int(year_str[-1])
        else:
            year = 2025
        note = f"Auto-repaired legacy date '{text}' -> '{year:04d}-{month:02d}-{day:02d}'"

    month = max(1, min(12, month))
    day = max(1, min(28 if month == 2 else (30 if month in {4, 6, 9, 11} else 31), day))
    try:
        fixed = date(year, month, day).isoformat()
    except ValueError:
        return None, False, f"Invalid calendar date '{text}'"
    return fixed, repaired, note


def _is_actionable_fault_report(machine_report: str) -> bool:
    text = _clean_text(machine_report)
    if not text:
        return False
    for pat in _HEALTHY_REPORT_PATTERNS:
        if pat.match(text):
            return False
    lower = text.lower()
    if any(kw in lower for kw in _FAULT_KEYWORDS):
        return True
    # Telemetry-only notes (e.g. "permeate-4lpm concentrate-2lpm") are not faults by themselves
    if re.search(r"\b(permeate|concentrate|tds|psi|ph|calibration\s+value)\b", lower):
        return False
    return False


def _extract_telemetry(text: str) -> dict[str, Any]:
    if not text:
        return {}
    out: dict[str, Any] = {}
    tds_m = re.search(r"\b(?:tds|conductivity)\s*[-:=]?\s*(\d+(?:\.\d+)?)\s*(?:ppm)?", text, re.IGNORECASE)
    if tds_m:
        out["tds_ppm"] = float(tds_m.group(1))
    ph_m = re.search(r"\bph\s*[-:=]?\s*(\d+(?:\.\d+)?)", text, re.IGNORECASE)
    if ph_m:
        val = float(ph_m.group(1))
        if 0.0 <= val <= 14.0:
            out["ph"] = val
    perm_m = re.search(r"\bpermeate\s*[-:=]?\s*(\d+(?:\.\d+)?)\s*(lpm|lph)?", text, re.IGNORECASE)
    if perm_m:
        out["permeate"] = f"{perm_m.group(1)} {(perm_m.group(2) or 'lpm').lower()}"
    conc_m = re.search(r"\bconcentrate\s*[-:=]?\s*(\d+(?:\.\d+)?)\s*(lpm|lph)?", text, re.IGNORECASE)
    if conc_m:
        out["concentrate"] = f"{conc_m.group(1)} {(conc_m.group(2) or 'lpm').lower()}"
    hp_m = re.search(r"\b(?:high\s*press(?:ure)?|h\s*pressure|hp)\s*[-:=]?\s*(\d+(?:\.\d+)?)\s*(?:psi)?", text, re.IGNORECASE)
    if hp_m:
        out["high_pressure_psi"] = float(hp_m.group(1))
    wp_m = re.search(r"\b(?:working\s*press(?:ure)?|w\s*pressure|wp)\s*[-:=]?\s*(\d+(?:\.\d+)?)\s*(?:psi)?", text, re.IGNORECASE)
    if wp_m:
        out["working_pressure_psi"] = float(wp_m.group(1))
    return out


def _extract_client_documents(payload: Any) -> tuple[Optional[str], list[dict[str, Any]]]:
    if isinstance(payload, list):
        return None, [item for item in payload if isinstance(item, dict)]
    if isinstance(payload, dict):
        exported_at = _clean_text(payload.get("exportedAt")) or None
        collections = payload.get("collections")
        if isinstance(collections, dict) and isinstance(collections.get("clients"), list):
            return exported_at, [item for item in collections["clients"] if isinstance(item, dict)]
        if isinstance(payload.get("clients"), list):
            return exported_at, [item for item in payload["clients"] if isinstance(item, dict)]
    raise AuthServiceError(
        422,
        "INVALID_LEGACY_JSON",
        "Expected a Purveyor JSON export containing `collections.clients` (or a `clients` array).",
    )


def parse_legacy_export_payload(payload: Any) -> dict[str, Any]:
    """Parses and audits a legacy JSON export WITHOUT auto-merging duplicate clients."""
    exported_at, raw_clients = _extract_client_documents(payload)
    if not raw_clients:
        raise AuthServiceError(422, "EMPTY_LEGACY_JSON", "No client documents found in the uploaded JSON.")

    parsed_clients: list[dict[str, Any]] = []
    group_counter: Counter[str] = Counter()

    for idx, doc in enumerate(raw_clients):
        raw_id = _clean_text(doc.get("id"))
        client_name = re.sub(r"\s+", " ", _clean_text(doc.get("clientName"))) or f"Unnamed Client #{idx + 1}"
        raw_location = re.sub(r"\s+", " ", _clean_text(doc.get("location")))
        raw_machine = re.sub(r"\s+", " ", _clean_text(doc.get("machineType")))
        raw_phone = _clean_text(doc.get("phoneNumber"))
        source_user_id = _clean_text(doc.get("userId"))
        source_created_at = _clean_text(doc.get("createdAt")) or None
        source_updated_at = _clean_text(doc.get("updatedAt")) or None

        if not raw_id:
            digest = hashlib.sha1(f"{idx}:{client_name}:{raw_location}:{raw_machine}".encode("utf-8")).hexdigest()[:16]
            legacy_client_id = f"leg-{digest}"
        else:
            legacy_client_id = raw_id

        primary_phone, secondary_phone, contact_name, phone_flags = _parse_phone_number(raw_phone)
        normalized_system_type, machine_family = _normalize_machine_type(raw_machine)
        capacity_lph = _extract_capacity_lph(raw_machine)

        flags: list[str] = list(phone_flags)
        if not raw_location or raw_location.lower() == "pending":
            flags.append("MISSING_LOCATION")
        if not raw_machine or raw_machine in {"-", "n/a", "na"}:
            flags.append("MISSING_MACHINE_TYPE")

        # Duplicate group key for review flagging ONLY (records are NOT merged)
        norm_name = _normalize_key_part(client_name)
        norm_loc = _normalize_key_part(raw_location) if raw_location.lower() != "pending" else "pending"
        duplicate_group_key = f"{norm_name}::{norm_loc}::{machine_family}"
        group_counter[duplicate_group_key] += 1

        raw_services = doc.get("services") if isinstance(doc.get("services"), list) else []
        parsed_services: list[dict[str, Any]] = []
        any_date_repaired = False
        pending_balance_kes = 0.0
        has_payment_conflict = False

        for s_idx, srv in enumerate(raw_services):
            if not isinstance(srv, dict):
                continue
            src_srv_id = _clean_text(srv.get("id")) or f"srv-{s_idx + 1}"
            raw_service_date = _clean_text(srv.get("serviceDate"))
            raw_due_date = _clean_text(srv.get("dueDate"))

            service_date_iso, srv_repaired, srv_note = _parse_and_repair_date(raw_service_date)
            due_date_iso, due_repaired, due_note = _parse_and_repair_date(raw_due_date)
            if not due_date_iso and service_date_iso:
                try:
                    due_date_iso = (date.fromisoformat(service_date_iso) + timedelta(days=90)).isoformat()
                except ValueError:
                    due_date_iso = None

            date_repaired = srv_repaired or due_repaired
            if date_repaired:
                any_date_repaired = True

            components_changed = _clean_text(srv.get("componentsChanged"))
            last_service_done = _clean_text(srv.get("lastServiceDone"))
            machine_report = _clean_text(srv.get("machineReport"))
            telemetry = _extract_telemetry(f"{last_service_done}\n{machine_report}")

            total_amount = float(srv.get("totalAmount") or 0.0)
            amount_paid = float(srv.get("amountPaid") or 0.0)
            amount_due = float(srv.get("amountDue") or 0.0)
            payment_status = _clean_text(srv.get("paymentStatus")) or "Paid"

            if payment_status.lower() != "paid" and amount_due > 0:
                pending_balance_kes += amount_due
            elif payment_status.lower() == "paid" and amount_due > 0:
                has_payment_conflict = True
                pending_balance_kes += amount_due

            record_id = f"{legacy_client_id}::{src_srv_id}::{s_idx}"
            parsed_services.append(
                {
                    "record_id": record_id,
                    "legacy_client_id": legacy_client_id,
                    "source_service_id": src_srv_id,
                    "service_date": service_date_iso,
                    "due_date": due_date_iso,
                    "raw_service_date": raw_service_date,
                    "raw_due_date": raw_due_date,
                    "date_repaired": date_repaired,
                    "date_repair_note": "; ".join(n for n in (srv_note, due_note) if n),
                    "components_changed": components_changed,
                    "last_service_done": last_service_done,
                    "machine_report": machine_report,
                    "extracted_telemetry": telemetry,
                    "total_amount": total_amount,
                    "amount_paid": amount_paid,
                    "amount_due": amount_due,
                    "payment_status": payment_status,
                }
            )

        # Sort services newest-first by valid service_date then source_service_id
        parsed_services.sort(
            key=lambda s: (s.get("service_date") or "0000-00-00", s.get("source_service_id") or ""),
            reverse=True,
        )

        if any_date_repaired:
            flags.append("DATE_AUTO_REPAIRED")
        if pending_balance_kes > 0:
            flags.append("PENDING_BALANCE")
        if has_payment_conflict:
            flags.append("PAYMENT_STATUS_CONFLICT")

        latest_service = parsed_services[0] if parsed_services else None
        latest_service_date = latest_service.get("service_date") if latest_service else None
        # Choose the latest valid due_date across services (or from latest service)
        valid_due_dates = [s["due_date"] for s in parsed_services if s.get("due_date")]
        next_due_date = max(valid_due_dates) if valid_due_dates else None

        latest_service_summary = (latest_service.get("last_service_done") or "") if latest_service else ""
        latest_machine_report = (latest_service.get("machine_report") or "") if latest_service else ""

        # Check latest service first, then any recent service with an actionable recommendation
        open_recommendation_text = ""
        has_open_fault = False
        if latest_service and _is_actionable_fault_report(latest_machine_report):
            has_open_fault = True
            open_recommendation_text = latest_machine_report
        else:
            for srv in parsed_services:
                rep = srv.get("machine_report") or ""
                if _is_actionable_fault_report(rep):
                    # Only treat older fault as still open if no newer service explicitly reported healthy
                    if latest_service and latest_service is not srv:
                        latest_rep = (latest_service.get("machine_report") or "").strip()
                        if latest_rep and any(p.match(latest_rep) for p in _HEALTHY_REPORT_PATTERNS):
                            break
                    has_open_fault = True
                    open_recommendation_text = rep
                    break

        if has_open_fault:
            flags.append("OPEN_FAULT_REPORT")

        parsed_clients.append(
            {
                "legacy_client_id": legacy_client_id,
                "source_exported_at": exported_at,
                "source_user_id": source_user_id,
                "client_name": client_name,
                "contact_name": contact_name,
                "primary_phone": primary_phone,
                "secondary_phone": secondary_phone,
                "raw_phone": raw_phone,
                "site_location": raw_location or "Pending",
                "raw_machine_type": raw_machine,
                "normalized_system_type": normalized_system_type,
                "capacity_lph": capacity_lph,
                "duplicate_group_key": duplicate_group_key,
                "latest_service_date": latest_service_date,
                "next_due_date": next_due_date,
                "latest_service_summary": latest_service_summary,
                "latest_machine_report": latest_machine_report,
                "open_recommendation_text": open_recommendation_text,
                "has_open_fault": has_open_fault,
                "pending_balance_kes": round(pending_balance_kes, 2),
                "service_count": len(parsed_services),
                "data_quality_flags": sorted(set(flags)),
                "source_created_at": source_created_at,
                "source_updated_at": source_updated_at,
                "services": parsed_services,
            }
        )

    # Annotate potential duplicate counts for preview (without removing or merging anything)
    duplicate_groups_summary: list[dict[str, Any]] = []
    seen_groups: set[str] = set()
    for client in parsed_clients:
        gkey = client["duplicate_group_key"]
        gsize = group_counter[gkey]
        client["duplicate_group_size"] = gsize
        client["is_potential_duplicate"] = gsize > 1
        if gsize > 1:
            if "POTENTIAL_DUPLICATE" not in client["data_quality_flags"]:
                client["data_quality_flags"] = sorted(set(client["data_quality_flags"] + ["POTENTIAL_DUPLICATE"]))
            if gkey not in seen_groups:
                seen_groups.add(gkey)
                duplicate_groups_summary.append(
                    {
                        "duplicate_group_key": gkey,
                        "client_name": client["client_name"],
                        "site_location": client["site_location"],
                        "machine_type": client["raw_machine_type"] or client["normalized_system_type"],
                        "count": gsize,
                    }
                )

    duplicate_groups_summary.sort(key=lambda g: g["count"], reverse=True)

    return {
        "exported_at": exported_at,
        "clients": parsed_clients,
        "duplicate_groups": duplicate_groups_summary,
    }


def decorate_legacy_clients(
    records: list[dict[str, Any]],
    *,
    now_utc: datetime,
) -> tuple[list[dict[str, Any]], dict[str, Any]]:
    """Computes live due-date countdowns, active duplicate group sizes, and KPI summary."""
    today_utc = ensure_utc(now_utc).date()
    group_counts: Counter[str] = Counter(r.get("duplicate_group_key") or "" for r in records)

    decorated: list[dict[str, Any]] = []
    for raw in records:
        rec = dict(raw)
        gkey = rec.get("duplicate_group_key") or ""
        gsize = group_counts.get(gkey, 1) if gkey else 1
        is_dup = gsize > 1

        flags = [f for f in (rec.get("data_quality_flags") or []) if f != "POTENTIAL_DUPLICATE"]
        if is_dup:
            flags.append("POTENTIAL_DUPLICATE")
        rec["data_quality_flags"] = sorted(set(flags))
        rec["duplicate_group_size"] = gsize
        rec["is_potential_duplicate"] = is_dup

        next_due_str = rec.get("next_due_date")
        days_until_due: Optional[int] = None
        due_bucket = "NO_DUE_DATE"
        if next_due_str:
            try:
                due_dt = date.fromisoformat(str(next_due_str)[:10])
                days_until_due = (due_dt - today_utc).days
                if days_until_due < 0:
                    due_bucket = "OVERDUE"
                elif days_until_due <= 14:
                    due_bucket = "DUE_SOON"
                else:
                    due_bucket = "UPCOMING"
            except ValueError:
                due_bucket = "NO_DUE_DATE"

        next_rem = rec.get("next_reminder_at")
        is_reminder_due = False
        if next_rem and rec.get("follow_up_status") not in {"RESOLVED", "JOB_CARD_CREATED"}:
            try:
                rem_dt = ensure_utc(datetime.fromisoformat(str(next_rem).replace("Z", "+00:00")))
                is_reminder_due = rem_dt <= ensure_utc(now_utc)
            except ValueError:
                is_reminder_due = False

        rec["days_until_due"] = days_until_due
        rec["due_bucket"] = due_bucket
        rec["is_overdue"] = due_bucket == "OVERDUE"
        rec["is_due_soon"] = due_bucket == "DUE_SOON"
        rec["is_reminder_due"] = is_reminder_due
        decorated.append(rec)

    # Sort priority: Reminders due -> Open faults -> Overdue -> Due soon -> Upcoming -> Dispatched/Resolved
    def _sort_key(item: dict[str, Any]) -> tuple[int, int, str]:
        status = item.get("follow_up_status") or "OPEN"
        if status in {"JOB_CARD_CREATED", "RESOLVED"}:
            return (5, 99999, item.get("client_name") or "")
        if item.get("is_reminder_due"):
            return (0, item.get("days_until_due") if item.get("days_until_due") is not None else 0, item.get("client_name") or "")
        if item.get("has_open_fault"):
            return (1, item.get("days_until_due") if item.get("days_until_due") is not None else 0, item.get("client_name") or "")
        if item.get("is_overdue"):
            return (2, item.get("days_until_due") or -9999, item.get("client_name") or "")
        if item.get("is_due_soon"):
            return (3, item.get("days_until_due") or 0, item.get("client_name") or "")
        return (4, item.get("days_until_due") if item.get("days_until_due") is not None else 99999, item.get("client_name") or "")

    decorated.sort(key=_sort_key)

    active_items = [r for r in decorated if r.get("follow_up_status") not in {"JOB_CARD_CREATED", "RESOLVED"}]
    summary = {
        "total": len(decorated),
        "total_services": sum(int(r.get("service_count") or 0) for r in decorated),
        "overdue_count": sum(1 for r in active_items if r["is_overdue"]),
        "due_soon_count": sum(1 for r in active_items if r["is_due_soon"]),
        "open_fault_count": sum(1 for r in active_items if r.get("has_open_fault")),
        "duplicate_rows_count": sum(1 for r in decorated if r["is_potential_duplicate"]),
        "duplicate_groups_count": sum(1 for k, cnt in group_counts.items() if k and cnt > 1),
        "missing_contact_or_location_count": sum(
            1
            for r in decorated
            if "MISSING_PHONE" in r["data_quality_flags"] or "MISSING_LOCATION" in r["data_quality_flags"]
        ),
        "pending_balance_count": sum(1 for r in decorated if float(r.get("pending_balance_kes") or 0.0) > 0),
        "pending_balance_total_kes": round(sum(float(r.get("pending_balance_kes") or 0.0) for r in decorated), 2),
        "reminders_due_count": sum(1 for r in decorated if r["is_reminder_due"]),
        "dispatched_count": sum(1 for r in decorated if r.get("follow_up_status") == "JOB_CARD_CREATED"),
    }
    return decorated, summary


class LegacyImportService:
    """Coordinates legacy JSON preview, persistence, follow-up updates, deletion, and Job Card dispatch."""

    def __init__(
        self,
        database: PurveyorDatabase,
        auth_service: PurveyorAuthService,
        job_card_service: JobCardService,
        chat_service: Optional[AssetChatService] = None,
    ) -> None:
        self.db = database
        self.auth = auth_service
        self.job_cards = job_card_service
        self.chat = chat_service

    def preview_import(self, payload: Any) -> dict[str, Any]:
        now_utc = ensure_utc(self.auth.now())
        parsed = parse_legacy_export_payload(payload)
        clients = parsed["clients"]
        decorated, summary = decorate_legacy_clients(clients, now_utc=now_utc)

        existing_ids = set(self.db.list_legacy_client_ids())
        already_imported = sum(1 for c in decorated if c["legacy_client_id"] in existing_ids)
        new_records = len(decorated) - already_imported
        repaired_dates_count = sum(
            1
            for c in decorated
            for s in (c.get("services") or [])
            if s.get("date_repaired")
        )

        flagged_samples = [
            {
                "legacy_client_id": c["legacy_client_id"],
                "client_name": c["client_name"],
                "site_location": c["site_location"],
                "raw_machine_type": c["raw_machine_type"],
                "normalized_system_type": c["normalized_system_type"],
                "primary_phone": c["primary_phone"],
                "next_due_date": c["next_due_date"],
                "days_until_due": c["days_until_due"],
                "has_open_fault": c["has_open_fault"],
                "open_recommendation_text": c["open_recommendation_text"],
                "pending_balance_kes": c["pending_balance_kes"],
                "duplicate_group_size": c["duplicate_group_size"],
                "data_quality_flags": c["data_quality_flags"],
            }
            for c in decorated
            if c["data_quality_flags"]
        ][:25]

        return {
            "exported_at": parsed["exported_at"],
            "new_records_count": new_records,
            "existing_records_count": already_imported,
            "repaired_dates_count": repaired_dates_count,
            "summary": summary,
            "duplicate_groups": parsed["duplicate_groups"][:25],
            "flagged_samples": flagged_samples,
            "server_time_utc": now_utc.isoformat(),
        }

    def commit_import(self, payload: Any) -> dict[str, Any]:
        now_utc = ensure_utc(self.auth.now())
        parsed = parse_legacy_export_payload(payload)
        clients = parsed["clients"]
        existing_ids = set(self.db.list_legacy_client_ids())

        inserted = 0
        updated = 0
        total_services = 0
        for client in clients:
            is_existing = client["legacy_client_id"] in existing_ids
            self.db.upsert_legacy_client_with_services(
                client_record=client,
                services=client.get("services") or [],
                now_utc=now_utc,
            )
            if is_existing:
                updated += 1
            else:
                inserted += 1
            total_services += len(client.get("services") or [])

        all_clients = self.db.list_legacy_clients(include_services=True)
        decorated, summary = decorate_legacy_clients(all_clients, now_utc=now_utc)
        return {
            "imported_count": inserted,
            "updated_count": updated,
            "total_services_imported": total_services,
            "summary": summary,
            "clients": decorated,
            "server_time_utc": now_utc.isoformat(),
        }

    def list_clients(
        self,
        *,
        bucket: Optional[str] = None,
        search: Optional[str] = None,
        limit: int = 500,
    ) -> dict[str, Any]:
        now_utc = ensure_utc(self.auth.now())
        raw_all = self.db.list_legacy_clients(include_services=True)
        decorated_all, summary = decorate_legacy_clients(raw_all, now_utc=now_utc)

        filtered = decorated_all
        if bucket and bucket.upper() != "ALL":
            b = bucket.upper()
            if b == "OVERDUE":
                filtered = [r for r in filtered if r["is_overdue"] and r["follow_up_status"] not in {"JOB_CARD_CREATED", "RESOLVED"}]
            elif b == "DUE_SOON":
                filtered = [r for r in filtered if r["is_due_soon"] and r["follow_up_status"] not in {"JOB_CARD_CREATED", "RESOLVED"}]
            elif b == "OPEN_FAULTS":
                filtered = [r for r in filtered if r.get("has_open_fault") and r["follow_up_status"] not in {"JOB_CARD_CREATED", "RESOLVED"}]
            elif b == "DUPLICATES":
                filtered = [r for r in filtered if r["is_potential_duplicate"]]
            elif b == "MISSING_INFO":
                filtered = [
                    r
                    for r in filtered
                    if "MISSING_PHONE" in r["data_quality_flags"] or "MISSING_LOCATION" in r["data_quality_flags"]
                ]
            elif b == "PENDING_BALANCE":
                filtered = [r for r in filtered if float(r.get("pending_balance_kes") or 0.0) > 0]
            elif b == "REMINDERS_DUE":
                filtered = [r for r in filtered if r["is_reminder_due"]]
            elif b == "DISPATCHED":
                filtered = [r for r in filtered if r["follow_up_status"] == "JOB_CARD_CREATED"]

        if search and search.strip():
            q = search.strip().lower()
            filtered = [
                r
                for r in filtered
                if q in (r.get("client_name") or "").lower()
                or q in (r.get("site_location") or "").lower()
                or q in (r.get("primary_phone") or "").lower()
                or q in (r.get("raw_machine_type") or "").lower()
                or q in (r.get("normalized_system_type") or "").lower()
                or q in (r.get("open_recommendation_text") or "").lower()
                or q in (r.get("latest_service_summary") or "").lower()
            ]

        return {
            "clients": filtered[:limit],
            "summary": summary,
            "server_time_utc": now_utc.isoformat(),
        }

    def update_client(self, legacy_client_id: str, req: LegacyClientUpdateRequest) -> dict[str, Any]:
        existing = self.db.get_legacy_client(legacy_client_id, include_services=True)
        if not existing:
            raise AuthServiceError(404, "LEGACY_CLIENT_NOT_FOUND", f"Legacy client {legacy_client_id} not found")

        now_utc = ensure_utc(self.auth.now())
        status_val = req.follow_up_status.strip().upper() if req.follow_up_status else None
        if status_val and status_val not in ALLOWED_LEGACY_FOLLOW_UP_STATUSES:
            raise AuthServiceError(422, "INVALID_FOLLOW_UP_STATUS", f"Unsupported follow-up status: {status_val}")

        outcome_val = req.follow_up_outcome.strip().upper() if req.follow_up_outcome else None
        if outcome_val and outcome_val not in ALLOWED_LEGACY_FOLLOW_UP_OUTCOMES:
            raise AuthServiceError(422, "INVALID_FOLLOW_UP_OUTCOME", f"Unsupported follow-up outcome: {outcome_val}")

        # Recompute editable data quality flags when phone/location/machine/due date are fixed
        new_client_name = _clean_text(req.client_name) if req.client_name is not None else existing["client_name"]
        new_location = _clean_text(req.site_location) if req.site_location is not None else existing["site_location"]
        new_phone = _clean_text(req.primary_phone) if req.primary_phone is not None else existing["primary_phone"]
        new_secondary = _clean_text(req.secondary_phone) if req.secondary_phone is not None else existing["secondary_phone"]
        new_contact = _clean_text(req.contact_name) if req.contact_name is not None else existing["contact_name"]
        new_raw_machine = _clean_text(req.raw_machine_type) if req.raw_machine_type is not None else existing["raw_machine_type"]
        new_norm_type = (
            _clean_text(req.normalized_system_type)
            if req.normalized_system_type is not None
            else existing["normalized_system_type"]
        )
        new_due_date = existing.get("next_due_date")
        if req.next_due_date is not None:
            parsed_due, _, _ = _parse_and_repair_date(req.next_due_date)
            new_due_date = parsed_due

        new_has_fault = existing["has_open_fault"] if req.has_open_fault is None else bool(req.has_open_fault)
        new_rec_text = (
            _clean_text(req.open_recommendation_text)
            if req.open_recommendation_text is not None
            else existing["open_recommendation_text"]
        )
        new_balance = (
            float(req.pending_balance_kes)
            if req.pending_balance_kes is not None
            else float(existing.get("pending_balance_kes") or 0.0)
        )

        flags = set(existing.get("data_quality_flags") or [])
        flags.discard("MISSING_PHONE")
        flags.discard("INVALID_PHONE_FORMAT")
        if not new_phone:
            flags.add("MISSING_PHONE")
        else:
            digits = re.sub(r"\D", "", new_phone)
            if not (
                (len(digits) == 10 and digits.startswith(("07", "01", "02")))
                or (len(digits) == 12 and digits.startswith("254"))
            ):
                flags.add("INVALID_PHONE_FORMAT")

        flags.discard("MISSING_LOCATION")
        if not new_location or new_location.lower() == "pending":
            flags.add("MISSING_LOCATION")

        flags.discard("OPEN_FAULT_REPORT")
        if new_has_fault:
            flags.add("OPEN_FAULT_REPORT")

        flags.discard("PENDING_BALANCE")
        if new_balance > 0:
            flags.add("PENDING_BALANCE")

        _, machine_family = _normalize_machine_type(new_raw_machine or new_norm_type)
        norm_name = _normalize_key_part(new_client_name)
        norm_loc = _normalize_key_part(new_location) if new_location.lower() != "pending" else "pending"
        new_dup_key = f"{norm_name}::{norm_loc}::{machine_family}"

        next_rem = ensure_utc(req.next_reminder_at) if req.next_reminder_at is not None else None
        feedback_text = req.client_feedback.strip() if req.client_feedback is not None else None

        has_follow_up_event = any(
            [
                bool(status_val),
                bool(outcome_val),
                bool(feedback_text),
                next_rem is not None,
            ]
        )
        feedback_entry = (
            {
                "recorded_at": now_utc.isoformat(),
                "status": status_val or existing.get("follow_up_status", "OPEN"),
                "outcome": outcome_val or existing.get("follow_up_outcome", "PENDING_CALL"),
                "client_feedback": feedback_text or "",
                "next_reminder_at": next_rem.isoformat() if next_rem else None,
                "contact_name": new_contact,
                "contact_phone": new_phone,
                "assigned_to": req.assigned_to.strip() or "Purveyor Support Desk",
            }
            if has_follow_up_event
            else None
        )

        self.db.update_legacy_client(
            legacy_client_id=legacy_client_id,
            updated_at=now_utc,
            client_name=new_client_name,
            contact_name=new_contact,
            primary_phone=new_phone,
            secondary_phone=new_secondary,
            site_location=new_location or "Pending",
            raw_machine_type=new_raw_machine,
            normalized_system_type=new_norm_type,
            duplicate_group_key=new_dup_key,
            next_due_date=new_due_date,
            open_recommendation_text=new_rec_text,
            has_open_fault=new_has_fault,
            pending_balance_kes=new_balance,
            data_quality_flags=sorted(flags),
            follow_up_status=status_val,
            follow_up_outcome=outcome_val,
            client_feedback=feedback_text,
            next_reminder_at=next_rem,
            clear_next_reminder=req.clear_next_reminder,
            feedback_entry=feedback_entry,
        )

        all_clients = self.db.list_legacy_clients(include_services=True)
        decorated, summary = decorate_legacy_clients(all_clients, now_utc=now_utc)
        target = next((c for c in decorated if c["legacy_client_id"] == legacy_client_id), None)
        return {
            "client": target,
            "summary": summary,
            "server_time_utc": now_utc.isoformat(),
        }

    def delete_client(self, legacy_client_id: str) -> dict[str, Any]:
        deleted = self.db.delete_legacy_client(legacy_client_id)
        if not deleted:
            raise AuthServiceError(404, "LEGACY_CLIENT_NOT_FOUND", f"Legacy client {legacy_client_id} not found")
        now_utc = ensure_utc(self.auth.now())
        all_clients = self.db.list_legacy_clients(include_services=True)
        _, summary = decorate_legacy_clients(all_clients, now_utc=now_utc)
        return {
            "deleted": True,
            "legacy_client_id": legacy_client_id,
            "summary": summary,
            "server_time_utc": now_utc.isoformat(),
        }

    def bulk_delete_clients(self, legacy_client_ids: list[str]) -> dict[str, Any]:
        deleted_count = self.db.bulk_delete_legacy_clients(legacy_client_ids)
        now_utc = ensure_utc(self.auth.now())
        all_clients = self.db.list_legacy_clients(include_services=True)
        _, summary = decorate_legacy_clients(all_clients, now_utc=now_utc)
        return {
            "deleted_count": deleted_count,
            "summary": summary,
            "server_time_utc": now_utc.isoformat(),
        }

    def create_job_card_from_legacy_client(
        self,
        legacy_client_id: str,
        req: CreateJobCardFromLegacyRequest,
    ) -> dict[str, Any]:
        record = self.db.get_legacy_client(legacy_client_id, include_services=True)
        if not record:
            raise AuthServiceError(404, "LEGACY_CLIENT_NOT_FOUND", f"Legacy client {legacy_client_id} not found")

        now_utc = ensure_utc(self.auth.now())
        client_name = _clean_text(req.client_name) or record["client_name"]
        site_location = _clean_text(req.site_location) or record.get("site_location") or "Kenya Client Site"
        site_name = _clean_text(req.site_name) or f"{client_name} - {site_location}"
        system_type = _clean_text(req.system_type) or record.get("normalized_system_type") or "RO Plant"
        job_type = _clean_text(req.job_type) or (
            "Breakdown & Fault Repair" if record.get("has_open_fault") else "Quarterly Preventive Service"
        )

        # Seed technician pre-site context with legacy fault report + last service notes (NO pricing!)
        recommendation_lines: list[str] = []
        if _clean_text(req.pre_checklist_recommendation):
            recommendation_lines.append(_clean_text(req.pre_checklist_recommendation))
        else:
            if record.get("open_recommendation_text"):
                recommendation_lines.append(f"Prior Fault / Recommendation: {record['open_recommendation_text']}")
            if record.get("latest_service_summary"):
                snippet = str(record["latest_service_summary"]).strip()
                if len(snippet) > 350:
                    snippet = snippet[:347] + "..."
                recommendation_lines.append(
                    f"Last Service ({record.get('latest_service_date') or 'Legacy'}): {snippet}"
                )
            if record.get("raw_machine_type"):
                recommendation_lines.append(f"Legacy Equipment Note: {record['raw_machine_type']}")
            if record.get("primary_phone"):
                contact_suffix = f" ({record['contact_name']})" if record.get("contact_name") else ""
                recommendation_lines.append(f"Site Contact: {record['primary_phone']}{contact_suffix}")
        pre_rec_text = "\n".join(recommendation_lines)

        asset_id: Optional[str] = _clean_text(req.asset_id) or record.get("promoted_asset_id") or None
        if req.create_asset_channel and not asset_id:
            slug = re.sub(r"[^A-Z0-9]+", "-", client_name.upper()).strip("-")[:14] or "LEGACY"
            asset_id = f"LEG-{slug}-{uuid.uuid4().hex[:4].upper()}"
            if self.chat is not None:
                try:
                    self.chat.ensure_channel_for_asset(
                        asset_id=asset_id,
                        site_name=site_name,
                        system_type=system_type,
                    )
                except Exception:
                    pass

        work_done_items: list[WorkDoneItemPayload] = []
        custom_scope = _clean_text(req.work_done_description)
        if custom_scope:
            work_done_items.append(
                WorkDoneItemPayload(
                    service_item_code="SRV-LEGACY-FOLLOWUP",
                    description=custom_scope,
                    qty=1.0,
                    uom="Service",
                    unit_rate=0.0,
                    is_billable=True,
                )
            )

        dispatch_req = DashboardDispatchJobCardRequest(
            asset_id=asset_id,
            client_name=client_name,
            erpnext_customer_id=_clean_text(req.erpnext_customer_id) or "CUST-LEGACY",
            site_name=site_name,
            site_location=site_location,
            system_type=system_type,
            job_type=job_type,
            urgency=_clean_text(req.urgency) or ("High" if record.get("has_open_fault") else "Normal"),
            assigned_technician=req.assigned_technician.strip(),
            assigned_technicians=req.assigned_technicians,
            scheduled_at=req.scheduled_at,
            pre_checklist_recommendation=pre_rec_text,
            work_done_items=work_done_items,
            billing_config=BillingConfigPayload(source_warehouse=req.source_warehouse.strip() or "Main Depot - PURV"),
            idempotency_key=f"legacy-dispatch-{legacy_client_id}-{uuid.uuid4().hex[:8]}",
        )

        dispatched = self.job_cards.dispatch_job_card_from_dashboard(dispatch_req, dispatched_by="admin")
        jc = dispatched.get("job_card") or dispatched
        job_card_id = str(jc.get("id") or "")
        job_card_no = str(jc.get("job_card_no") or "")

        feedback_entry = {
            "recorded_at": now_utc.isoformat(),
            "status": "JOB_CARD_CREATED",
            "outcome": "SERVICE_APPROVED",
            "client_feedback": f"Dispatched {job_card_no} to {req.assigned_technician.strip()} ({job_type}).",
            "next_reminder_at": None,
            "contact_name": record.get("contact_name") or "",
            "contact_phone": record.get("primary_phone") or "",
            "assigned_to": req.assigned_technician.strip(),
        }

        self.db.link_legacy_client_job_card(
            legacy_client_id=legacy_client_id,
            job_card_id=job_card_id,
            job_card_no=job_card_no,
            promoted_asset_id=asset_id,
            updated_at=now_utc,
            feedback_entry=feedback_entry,
        )

        all_clients = self.db.list_legacy_clients(include_services=True)
        decorated, summary = decorate_legacy_clients(all_clients, now_utc=now_utc)
        updated_client = next((c for c in decorated if c["legacy_client_id"] == legacy_client_id), None)

        return {
            "client": updated_client,
            "job_card": jc,
            "summary": summary,
            "server_time_utc": now_utc.isoformat(),
        }
