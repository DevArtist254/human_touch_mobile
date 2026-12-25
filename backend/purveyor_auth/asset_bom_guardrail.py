from __future__ import annotations

import re
from typing import Any, Optional

from .job_cards import get_erpnext_consumable_price_map


def _norm_code(value: Optional[str]) -> str:
    return (value or "").strip().upper()


def _norm_text(value: Optional[str]) -> str:
    return re.sub(r"[^a-z0-9]+", " ", (value or "").strip().lower()).strip()


def _derive_templates_for_component(
    component: dict[str, Any],
    idx: int,
) -> list[dict[str, Any]]:
    code = str(component.get("erpnext_item_code") or "").strip()
    name = str(component.get("item_name") or code or "Component").strip()
    tech = str(component.get("technology_type") or "").strip().lower()
    is_consumable = bool(component.get("is_filter_consumable"))
    unit_id = component.get("spawned_filter_unit_id")
    qty = max(1.0, float(component.get("qty") or 1.0))
    haystack = f"{code} {name} {tech}".lower()

    templates: list[dict[str, Any]] = []

    if any(k in haystack for k in ("membrane", "4040", "8040", "ro_mem", "ro-mem")):
        templates.append(
            {
                "template_id": f"tpl-cip-{idx}-{_norm_code(code) or idx}",
                "title": f"RO Membrane CIP / Chemical Flush ({name})",
                "category": "Membrane Service",
                "service_item_code": "SVC-RO-CIP",
                "linked_component_code": code,
                "linked_component_name": name,
                "linked_filter_unit_id": unit_id,
                "default_qty": 1.0,
                "suggested_rate_kes": 8500.0,
                "is_bom_matched": True,
            }
        )
        templates.append(
            {
                "template_id": f"tpl-repl-{idx}-{_norm_code(code) or idx}",
                "title": f"Replace {name}",
                "category": "Filter Replacement",
                "service_item_code": "SVC-MEM-REPL",
                "linked_component_code": code,
                "linked_component_name": name,
                "linked_filter_unit_id": unit_id,
                "default_qty": qty,
                "suggested_rate_kes": 6500.0,
                "is_bom_matched": True,
            }
        )
    elif any(k in haystack for k in ("multimedia", "silica", "sand", "carbon vessel", "activated_carbon", "frp")):
        templates.append(
            {
                "template_id": f"tpl-bw-{idx}-{_norm_code(code) or idx}",
                "title": f"Backwash, Rinse & Head Check — {name}",
                "category": "Vessel Backwash",
                "service_item_code": "SVC-BACKWASH",
                "linked_component_code": code,
                "linked_component_name": name,
                "linked_filter_unit_id": unit_id,
                "default_qty": 1.0,
                "suggested_rate_kes": 4500.0,
                "is_bom_matched": True,
            }
        )
        templates.append(
            {
                "template_id": f"tpl-media-{idx}-{_norm_code(code) or idx}",
                "title": f"Replace Media Bed — {name}",
                "category": "Media Replacement",
                "service_item_code": "SVC-MEDIA-REPL",
                "linked_component_code": code,
                "linked_component_name": name,
                "linked_filter_unit_id": unit_id,
                "default_qty": qty,
                "suggested_rate_kes": 9500.0,
                "is_bom_matched": True,
            }
        )
    elif any(k in haystack for k in ("softener", "resin", "brine")):
        templates.append(
            {
                "template_id": f"tpl-regen-{idx}-{_norm_code(code) or idx}",
                "title": f"Brine Regeneration & Hardness Check — {name}",
                "category": "Softener Service",
                "service_item_code": "SVC-SOFTENER-REGEN",
                "linked_component_code": code,
                "linked_component_name": name,
                "linked_filter_unit_id": unit_id,
                "default_qty": 1.0,
                "suggested_rate_kes": 5000.0,
                "is_bom_matched": True,
            }
        )
        templates.append(
            {
                "template_id": f"tpl-resin-{idx}-{_norm_code(code) or idx}",
                "title": f"Replace Softener Resin — {name}",
                "category": "Media Replacement",
                "service_item_code": "SVC-RESIN-REPL",
                "linked_component_code": code,
                "linked_component_name": name,
                "linked_filter_unit_id": unit_id,
                "default_qty": qty,
                "suggested_rate_kes": 8000.0,
                "is_bom_matched": True,
            }
        )
    elif any(k in haystack for k in ("uv", "sterilizer", "quartz", "lamp")):
        templates.append(
            {
                "template_id": f"tpl-uv-{idx}-{_norm_code(code) or idx}",
                "title": f"Replace UV Lamp & Clean Quartz Sleeve ({name})",
                "category": "UV Disinfection",
                "service_item_code": "SVC-UV-SERVICE",
                "linked_component_code": code,
                "linked_component_name": name,
                "linked_filter_unit_id": unit_id,
                "default_qty": qty,
                "suggested_rate_kes": 4500.0,
                "is_bom_matched": True,
            }
        )
    elif any(k in haystack for k in ("cartridge", "pp-5m", "pp ", "sediment", "gac", "micron", "filter")) or is_consumable:
        templates.append(
            {
                "template_id": f"tpl-cart-{idx}-{_norm_code(code) or idx}",
                "title": f"Replace {name}",
                "category": "Filter Replacement",
                "service_item_code": "SVC-FILTER-REPL",
                "linked_component_code": code,
                "linked_component_name": name,
                "linked_filter_unit_id": unit_id,
                "default_qty": qty,
                "suggested_rate_kes": 3500.0,
                "is_bom_matched": True,
            }
        )
    elif any(k in haystack for k in ("dosing", "antiscal", "chlorine", "chemical")):
        templates.append(
            {
                "template_id": f"tpl-chem-{idx}-{_norm_code(code) or idx}",
                "title": f"Calibrate Dosing & Replenish {name}",
                "category": "Chemical Dosing",
                "service_item_code": "SVC-DOSING-CAL",
                "linked_component_code": code,
                "linked_component_name": name,
                "linked_filter_unit_id": unit_id,
                "default_qty": 1.0,
                "suggested_rate_kes": 4000.0,
                "is_bom_matched": True,
            }
        )
    elif any(k in haystack for k in ("pump", "booster", "high pressure", "motor")):
        templates.append(
            {
                "template_id": f"tpl-pump-{idx}-{_norm_code(code) or idx}",
                "title": f"Inspect, Seal & Pressure-Test {name}",
                "category": "Mechanical / Pump",
                "service_item_code": "SVC-PUMP-SERV",
                "linked_component_code": code,
                "linked_component_name": name,
                "linked_filter_unit_id": unit_id,
                "default_qty": 1.0,
                "suggested_rate_kes": 6000.0,
                "is_bom_matched": True,
            }
        )
    else:
        templates.append(
            {
                "template_id": f"tpl-comp-{idx}-{_norm_code(code) or idx}",
                "title": f"Inspect / Service {name}",
                "category": "Component Service",
                "service_item_code": "SVC-COMP-SERV",
                "linked_component_code": code,
                "linked_component_name": name,
                "linked_filter_unit_id": unit_id,
                "default_qty": 1.0,
                "suggested_rate_kes": 4500.0,
                "is_bom_matched": True,
            }
        )

    return templates


def build_asset_bom_guardrail(
    db: Any,
    asset_id: Optional[str],
    *,
    build_record: Optional[dict[str, Any]] = None,
    filter_units: Optional[list[dict[str, Any]]] = None,
) -> dict[str, Any]:
    """Builds the authoritative BOM guardrail contract for an Asset:
    installed components/consumables, spawned filter units, and asset-derived work done templates.
    Standalone jobs (asset_id is None/blank) return `has_bom = False` cleanly.
    """
    aid = (asset_id or "").strip()
    if not aid:
        return {
            "asset_id": None,
            "has_bom": False,
            "asset_name": None,
            "system_type": None,
            "components": [],
            "filter_units": [],
            "work_done_templates": [],
        }

    build = build_record
    if build is None and db is not None and hasattr(db, "get_asset_system_build_by_asset_id"):
        build = db.get_asset_system_build_by_asset_id(aid)

    units = filter_units
    if units is None and db is not None and hasattr(db, "list_filter_units"):
        units = db.list_filter_units(aid)
    units = list(units or [])

    erp_price_map = get_erpnext_consumable_price_map()
    raw_components = list((build or {}).get("components") or [])

    normalized_components: list[dict[str, Any]] = []
    seen_codes: set[str] = set()
    for comp in raw_components:
        code = str(comp.get("erpnext_item_code") or "").strip()
        if not code:
            continue
        code_key = _norm_code(code)
        val_rate = float(comp.get("valuation_rate") or 0.0)
        erp_price = val_rate if val_rate > 0 else float(erp_price_map.get(code, 0.0))
        entry = {
            "erpnext_item_code": code,
            "item_name": str(comp.get("item_name") or code).strip(),
            "qty": max(1.0, float(comp.get("qty") or 1.0)),
            "uom": str(comp.get("uom") or "Nos").strip() or "Nos",
            "valuation_rate": round(val_rate, 2),
            "erp_unit_price": round(erp_price, 2),
            "is_filter_consumable": bool(comp.get("is_filter_consumable", False)),
            "technology_type": comp.get("technology_type"),
            "head_type": comp.get("head_type"),
            "rated_volume_capacity_m3": comp.get("rated_volume_capacity_m3"),
            "spawned_filter_unit_id": comp.get("spawned_filter_unit_id"),
        }
        normalized_components.append(entry)
        seen_codes.add(code_key)

    # Also include replacement_part_item_code from any spawned filter units if not already listed
    normalized_units: list[dict[str, Any]] = []
    for u in units:
        u_code = str(u.get("replacement_part_item_code") or "").strip()
        normalized_units.append(
            {
                "unit_id": str(u.get("unit_id") or ""),
                "unit_name": str(u.get("unit_name") or u.get("unit_id") or "Filter Unit"),
                "technology_type": str(u.get("technology_type") or ""),
                "head_type": str(u.get("head_type") or "MANUAL"),
                "replacement_part_item_code": u_code,
                "rated_capacity_m3": float(u.get("rated_capacity_m3") or 0.0),
                "current_status": str(u.get("current_status") or "Healthy"),
            }
        )
        if u_code and _norm_code(u_code) not in seen_codes and _norm_code(u_code) != "PART-FILTER-MEDIA":
            seen_codes.add(_norm_code(u_code))
            erp_price = float(erp_price_map.get(u_code, 0.0))
            normalized_components.append(
                {
                    "erpnext_item_code": u_code,
                    "item_name": str(u.get("unit_name") or u_code),
                    "qty": 1.0,
                    "uom": "Nos",
                    "valuation_rate": round(erp_price, 2),
                    "erp_unit_price": round(erp_price, 2),
                    "is_filter_consumable": True,
                    "technology_type": u.get("technology_type"),
                    "head_type": u.get("head_type"),
                    "rated_volume_capacity_m3": u.get("rated_capacity_m3"),
                    "spawned_filter_unit_id": u.get("unit_id"),
                }
            )

    # Sort consumables/filter components first so technicians see replacement parts immediately
    normalized_components.sort(
        key=lambda c: (0 if c.get("is_filter_consumable") else 1, str(c.get("item_name") or "").lower())
    )

    templates: list[dict[str, Any]] = []
    seen_titles: set[str] = set()
    for idx, comp in enumerate(normalized_components):
        for tpl in _derive_templates_for_component(comp, idx):
            t_key = tpl["title"].strip().lower()
            if t_key not in seen_titles:
                seen_titles.add(t_key)
                templates.append(tpl)

    # Always include an asset-level preventive inspection & telemetry verification template when BOM exists
    asset_name = str((build or {}).get("asset_name") or aid)
    system_type = str((build or {}).get("system_type") or "")
    has_bom = bool(normalized_components or normalized_units)
    if has_bom:
        templates.append(
            {
                "template_id": f"tpl-prev-{_norm_code(aid)}",
                "title": f"Preventive System Inspection & Telemetry Check ({asset_name})",
                "category": "Preventive",
                "service_item_code": "SVC-PREV-INSP",
                "linked_component_code": None,
                "linked_component_name": asset_name,
                "linked_filter_unit_id": None,
                "default_qty": 1.0,
                "suggested_rate_kes": 4500.0,
                "is_bom_matched": True,
            }
        )

    return {
        "asset_id": aid,
        "has_bom": has_bom,
        "asset_name": asset_name,
        "system_type": system_type or None,
        "components": normalized_components,
        "filter_units": normalized_units,
        "work_done_templates": templates,
    }


def validate_part_against_asset_bom(
    db: Any,
    asset_id: Optional[str],
    erpnext_item_code: str,
    *,
    item_name: str = "",
    qty: float = 1.0,
    guardrail: Optional[dict[str, Any]] = None,
) -> dict[str, Any]:
    """Validates a part/consumable against the Asset's assigned BOM components."""
    g = guardrail if guardrail is not None else build_asset_bom_guardrail(db, asset_id)
    if not g.get("has_bom"):
        return {
            "has_bom": False,
            "is_on_asset_bom": True,
            "bom_installed_qty": None,
            "exceeds_bom_qty": False,
            "matched_component": None,
            "warning": None,
        }

    target_code = _norm_code(erpnext_item_code)
    matched: Optional[dict[str, Any]] = None
    total_bom_qty = 0.0
    for comp in g.get("components") or []:
        if _norm_code(comp.get("erpnext_item_code")) == target_code and target_code:
            if matched is None:
                matched = comp
            total_bom_qty += float(comp.get("qty") or 1.0)

    if matched is not None:
        exceeds = float(qty) > total_bom_qty + 1e-6
        warning = (
            f"Requested qty ({qty:g}) exceeds installed Asset BOM qty ({total_bom_qty:g}) for {matched['item_name']}."
            if exceeds
            else None
        )
        return {
            "has_bom": True,
            "is_on_asset_bom": True,
            "bom_installed_qty": round(total_bom_qty, 3),
            "exceeds_bom_qty": exceeds,
            "matched_component": matched,
            "warning": warning,
        }

    label = item_name.strip() or erpnext_item_code.strip()
    comp_count = len(g.get("components") or [])
    return {
        "has_bom": True,
        "is_on_asset_bom": False,
        "bom_installed_qty": 0.0,
        "exceeds_bom_qty": False,
        "matched_component": None,
        "warning": (
            f"OUT OF ASSET BOM: '{label}' ({erpnext_item_code.strip()}) is not assigned to "
            f"Asset {g.get('asset_id')} ({comp_count} BOM component(s) registered)."
        ),
    }


def validate_work_done_against_asset_bom(
    db: Any,
    asset_id: Optional[str],
    title: str,
    *,
    description: str = "",
    linked_component_code: Optional[str] = None,
    linked_filter_unit_id: Optional[str] = None,
    guardrail: Optional[dict[str, Any]] = None,
) -> dict[str, Any]:
    """Checks whether a Work Done item maps to an installed component, filter unit, or preventive template on the Asset."""
    g = guardrail if guardrail is not None else build_asset_bom_guardrail(db, asset_id)
    if not g.get("has_bom"):
        return {
            "has_bom": False,
            "is_bom_matched": True,
            "matched_component_code": linked_component_code,
            "matched_component_name": None,
            "matched_filter_unit_id": linked_filter_unit_id,
            "warning": None,
        }

    components = list(g.get("components") or [])
    units = list(g.get("filter_units") or [])

    # 1. Explicit linked component code check
    if linked_component_code and linked_component_code.strip():
        target = _norm_code(linked_component_code)
        for comp in components:
            if _norm_code(comp.get("erpnext_item_code")) == target:
                return {
                    "has_bom": True,
                    "is_bom_matched": True,
                    "matched_component_code": comp["erpnext_item_code"],
                    "matched_component_name": comp["item_name"],
                    "matched_filter_unit_id": comp.get("spawned_filter_unit_id") or linked_filter_unit_id,
                    "warning": None,
                }
        return {
            "has_bom": True,
            "is_bom_matched": False,
            "matched_component_code": None,
            "matched_component_name": None,
            "matched_filter_unit_id": None,
            "warning": (
                f"OUT OF ASSET BOM: Work order references component '{linked_component_code}' "
                f"which is not assigned to Asset {g.get('asset_id')}."
            ),
        }

    # 2. Explicit linked filter unit check
    if linked_filter_unit_id and linked_filter_unit_id.strip():
        target_uid = linked_filter_unit_id.strip()
        for u in units:
            if str(u.get("unit_id") or "").strip() == target_uid:
                return {
                    "has_bom": True,
                    "is_bom_matched": True,
                    "matched_component_code": u.get("replacement_part_item_code") or None,
                    "matched_component_name": u.get("unit_name"),
                    "matched_filter_unit_id": u.get("unit_id"),
                    "warning": None,
                }
        return {
            "has_bom": True,
            "is_bom_matched": False,
            "matched_component_code": None,
            "matched_component_name": None,
            "matched_filter_unit_id": None,
            "warning": (
                f"OUT OF ASSET BOM: Work order references filter unit '{target_uid}' "
                f"which does not belong to Asset {g.get('asset_id')}."
            ),
        }

    # 3. Heuristic match against installed BOM component codes/names, filter units, or preventive inspection
    combined = _norm_text(f"{title} {description}")
    for comp in components:
        c_code = _norm_text(comp.get("erpnext_item_code"))
        c_name = _norm_text(comp.get("item_name"))
        if c_code and len(c_code) >= 4 and c_code in combined:
            return {
                "has_bom": True,
                "is_bom_matched": True,
                "matched_component_code": comp["erpnext_item_code"],
                "matched_component_name": comp["item_name"],
                "matched_filter_unit_id": comp.get("spawned_filter_unit_id"),
                "warning": None,
            }
        # Token overlap check on meaningful component words (>=4 chars)
        comp_tokens = [tok for tok in c_name.split() if len(tok) >= 4 and tok not in {"unit", "with", "head", "tank", "size", "inch", "item", "part"}]
        if comp_tokens and sum(1 for tok in comp_tokens if tok in combined) >= min(2, len(comp_tokens)):
            return {
                "has_bom": True,
                "is_bom_matched": True,
                "matched_component_code": comp["erpnext_item_code"],
                "matched_component_name": comp["item_name"],
                "matched_filter_unit_id": comp.get("spawned_filter_unit_id"),
                "warning": None,
            }

    for u in units:
        u_id = _norm_text(u.get("unit_id"))
        u_name = _norm_text(u.get("unit_name"))
        if (u_id and u_id in combined) or (u_name and len(u_name) >= 5 and u_name in combined):
            return {
                "has_bom": True,
                "is_bom_matched": True,
                "matched_component_code": u.get("replacement_part_item_code") or None,
                "matched_component_name": u.get("unit_name"),
                "matched_filter_unit_id": u.get("unit_id"),
                "warning": None,
            }

    # Asset-level preventive / telemetry / commissioning tasks always apply to the asset as a whole
    if any(
        kw in combined
        for kw in (
            "preventive",
            "telemetry",
            "inspection",
            "commissioning",
            "calibration",
            "sampling",
            "water quality",
            "backwash",
            "general service",
        )
    ):
        return {
            "has_bom": True,
            "is_bom_matched": True,
            "matched_component_code": None,
            "matched_component_name": g.get("asset_name"),
            "matched_filter_unit_id": None,
            "warning": None,
        }

    return {
        "has_bom": True,
        "is_bom_matched": False,
        "matched_component_code": None,
        "matched_component_name": None,
        "matched_filter_unit_id": None,
        "warning": (
            f"OUT OF ASSET BOM: '{title.strip()}' does not match any assigned component or filter unit "
            f"on Asset {g.get('asset_id')}. Verify scope before approving."
        ),
    }


def annotate_part_items_with_bom(
    part_items: list[dict[str, Any]],
    guardrail: dict[str, Any],
) -> list[dict[str, Any]]:
    annotated: list[dict[str, Any]] = []
    for item in part_items:
        v = validate_part_against_asset_bom(
            None,
            guardrail.get("asset_id"),
            str(item.get("erpnext_item_code") or ""),
            item_name=str(item.get("item_name") or ""),
            qty=float(item.get("qty") or 0.0),
            guardrail=guardrail,
        )
        annotated.append(
            {
                **item,
                "is_on_asset_bom": v["is_on_asset_bom"],
                "bom_installed_qty": v["bom_installed_qty"],
                "exceeds_bom_qty": v["exceeds_bom_qty"],
                "bom_warning": v["warning"],
            }
        )
    return annotated


def annotate_work_done_items_with_bom(
    work_items: list[dict[str, Any]],
    guardrail: dict[str, Any],
) -> list[dict[str, Any]]:
    annotated: list[dict[str, Any]] = []
    for item in work_items:
        v = validate_work_done_against_asset_bom(
            None,
            guardrail.get("asset_id"),
            str(item.get("title") or item.get("description") or ""),
            description=str(item.get("description") or ""),
            linked_component_code=item.get("linked_component_code"),
            linked_filter_unit_id=item.get("linked_filter_unit_id"),
            guardrail=guardrail,
        )
        annotated.append(
            {
                **item,
                "is_bom_matched": v["is_bom_matched"],
                "matched_component_code": v["matched_component_code"],
                "matched_component_name": v["matched_component_name"],
                "bom_warning": v["warning"],
            }
        )
    return annotated
