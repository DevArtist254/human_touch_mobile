"""Purveyor Company Policy: Technician Internal Pricing Redaction (Transport Exempt).

Company policy:
- Technicians MUST NOT see Purveyor's internal commercial pricing anywhere in the app
  (labor rates, ERP/dashboard part prices, work-done rates, part delivery fees,
  billable/covered totals, invoice totals, asset build valuations, or Draft Sales Invoices).
- TRANSPORT EXEMPTION: Technicians MUST continue seeing Transport fields:
  transport receipts, receipt amounts, total transport spend, approved
  [transport_min_amount, transport_max_amount] range, range status, and
  TRANSPORT_COST_UPDATE chat cards.
- ADMIN / DASHBOARD: Unredacted access to all KES pricing, invoices, and analytics.
- OPERATOR / CLIENT_SIGNER: Stricter redaction (zero pricing, including transport).
"""

from __future__ import annotations

import copy
import re
from typing import Any

# Non-transport commercial / pricing keys strictly removed for Technician viewers.
# Notice transport fields (transport_min_amount, transport_max_amount, transport_billed_amount,
# transport_total, transport_range_status, total_receipts_amount, actual_receipt_cost, receipts)
# are intentionally EXCLUDED here so technicians keep full transport visibility.
TECHNICIAN_REDACTED_PRICING_KEYS = frozenset({
    "billable_total",
    "grand_total",
    "hourly_labor_rate",
    "technician_multiplier",
    "unit_rate",
    "unit_rate_hint",
    "line_total",
    "line_subtotal",
    "time_on_site_total",
    "work_done_billable_total",
    "work_done_covered_total",
    "parts_billable_total",
    "parts_covered_total",
    "additional_parts_billable_total",
    "additional_parts_covered_total",
    "delivery_billable_amount",
    "delivery_rate",
    "delivery_base_fee",
    "erp_unit_price",
    "dashboard_unit_price",
    "upward_adjustment_amount",
    "consumables_erp_base_total",
    "consumables_upward_adjustment_total",
    "approved_unit_rate",
    "work_item_rate",
    "erpnext_sales_invoice",
    "erpnext_sales_invoice_id",
    "erpnext_invoice_total",
    "internal_rate",
    "internal_cost",
    "margin",
    "components_total_value",
    "assembly_and_commissioning_cost",
    "total_asset_build_value",
    "valuation_rate",
    "suggested_rate_kes",
    "suggested_rate",
    "basic_rate",
    "rate",
    "amount",
    "total_billed_kes",
    "sales_invoice",
})

# Keys preserved on cost_breakdown for Technician (verified hours + transport exemption only).
_TECH_ALLOWED_COST_BREAKDOWN_KEYS = frozenset({
    "currency",
    "active_hours",
    "break_hours",
    "billable_hours",
    "technician_count",
    "transport_mode",
    "transport_min_amount",
    "transport_max_amount",
    "transport_override_applied",
    "transport_total",
})

# Keys preserved on billing_config for Technician (operational & transport range only).
_TECH_ALLOWED_BILLING_CONFIG_KEYS = frozenset({
    "currency",
    "technician_count",
    "include_break_in_billing",
    "transport_mode",
    "distance_km",
    "actual_receipt_cost",
    "transport_min_amount",
    "transport_max_amount",
    "transport_billed_amount",
    "transport_zone_ref",
    "transport_admin_override",
    "transport_override_reason",
    "shared_trip_note",
    "source_warehouse",
    "pre_departure_parts_locked",
})

# Message kinds whose body_text may contain internal KES pricing snippets that must be scrubbed
# for Technician viewers. TRANSPORT_COST_UPDATE is intentionally NOT in this list.
_TECH_SCRUB_BODY_MESSAGE_KINDS = frozenset({
    "JOB_CARD_EVENT",
    "ASSET_COMMISSIONED_CARD",
    "PART_ORDER_LOCKED",
    "ADDITIONAL_PART_REQUESTED",
    "ADDITIONAL_PART_APPROVED",
    "ADDITIONAL_PART_REJECTED",
    "ADDITIONAL_PART_ARRIVED",
    "WORK_DONE_LOCKED",
    "WORK_DONE_ORDER_REQUESTED",
    "WORK_DONE_ORDER_APPROVED",
    "WORK_DONE_ORDER_REJECTED",
    "WORK_DONE_PHOTO_COMPLETED",
    "INVENTORY_REQUEST_CARD",
})


def scrub_non_transport_pricing_text(body: str) -> str:
    """Removes inline non-transport KES/invoice/valuation segments from chat card body_text."""
    if not body:
        return body
    cleaned = re.sub(
        r"\s*[•|]\s*(Total|Billable|Build Value|Invoice|ERPNext Invoice|ERPNext BOM|Delivery Fee|Delivery Charge|Approved Rate|Dashboard Rate|Unit Rate|Rate|Line Total|KES)[^•|\n]*",
        "",
        body,
        flags=re.IGNORECASE,
    )
    cleaned = re.sub(
        r"\s*@\s*KES\s*[0-9][0-9,]*(?:\.[0-9]+)?(?:\s*/\s*\w+)?",
        "",
        cleaned,
        flags=re.IGNORECASE,
    )
    cleaned = re.sub(
        r"\s*\(\s*(?:Line Total\s*)?KES\s*[0-9][0-9,]*(?:\.[0-9]+)?\s*\)",
        "",
        cleaned,
        flags=re.IGNORECASE,
    )
    cleaned = re.sub(
        r"\bKES\s*[0-9][0-9,]*(?:\.[0-9]+)?",
        "[Redacted]",
        cleaned,
        flags=re.IGNORECASE,
    )
    cleaned = re.sub(r"\s{2,}", " ", cleaned).strip()
    return cleaned


def scrub_all_pricing_text(body: str) -> str:
    """Strictly removes ALL pricing — commercial, valuation, invoice, delivery, AND transport
    amounts/ranges/fees — from chat card body_text for Operator & Client_Signer viewers."""
    if not body:
        return body
    cleaned = re.sub(
        r"\s*[•|]\s*(Total|Billable|Build Value|Invoice|ERPNext Invoice|ERPNext BOM|Delivery Fee|Delivery Charge|Approved Rate|Dashboard Rate|Unit Rate|Rate|Line Total|Range|Transport|KES|KSh|USD)[^•|\n]*",
        "",
        body,
        flags=re.IGNORECASE,
    )
    # Remove sentence/clause mentions such as "Transport fee (KES 2,500.00) attached to Job Card."
    cleaned = re.sub(
        r"\s*(?:Transport|Delivery|Service|Labou?r)\s+(?:fee|cost|charge|rate|allowance|range)\s*(?:\([^)]*\)|\[[^\]]*\]|:?\s*(?:KES|KSh|USD)?\s*[0-9][0-9,]*(?:\.[0-9]+)?(?:\s*[-–]\s*(?:KES|KSh|USD)?\s*[0-9][0-9,]*(?:\.[0-9]+)?)?)?(?:\s+attached to Job Card\.?)?",
        "",
        cleaned,
        flags=re.IGNORECASE,
    )
    # Remove inline bracketed ranges e.g. "[Approved KES 2,000–5,000]" or "[KES 1,500 - KES 3,000]"
    cleaned = re.sub(
        r"\s*\[\s*(?:Approved\s+)?(?:KES|KSh|USD)\s*[^\]]*\]",
        "",
        cleaned,
        flags=re.IGNORECASE,
    )
    cleaned = re.sub(
        r"\s*@\s*(?:KES|KSh|USD)\s*[0-9][0-9,]*(?:\.[0-9]+)?(?:\s*/\s*\w+)?",
        "",
        cleaned,
        flags=re.IGNORECASE,
    )
    cleaned = re.sub(
        r"\s*\(\s*(?:Line Total\s*)?(?:KES|KSh|USD)\s*[0-9][0-9,]*(?:\.[0-9]+)?\s*\)",
        "",
        cleaned,
        flags=re.IGNORECASE,
    )
    cleaned = re.sub(
        r"\b(?:KES|KSh|USD)\s*[0-9][0-9,]*(?:\.[0-9]+)?(?:\s*[-–]\s*(?:(?:KES|KSh|USD)\s*)?[0-9][0-9,]*(?:\.[0-9]+)?)?",
        "[Redacted]",
        cleaned,
        flags=re.IGNORECASE,
    )
    cleaned = re.sub(r"\s*[•|]\s*$", "", cleaned)
    cleaned = re.sub(r"\s{2,}", " ", cleaned).strip()
    return cleaned


def strip_non_transport_pricing_fields(obj: Any, *, preserve_transport_amounts: bool = False) -> Any:
    """Recursively removes internal non-transport pricing keys from arbitrary dicts/lists.

    When `preserve_transport_amounts=True` (used for TRANSPORT_COST_UPDATE cards and travel
    receipt payloads), receipt `amount` fields inside `receipts` lists are preserved.
    """
    if isinstance(obj, dict):
        cleaned: dict[str, Any] = {}
        for k, v in obj.items():
            key_str = str(k)
            key_lower = key_str.lower()
            if preserve_transport_amounts and key_lower in {
                "receipts",
                "total_receipts_amount",
                "transport_min_amount",
                "transport_max_amount",
                "transport_billed_amount",
                "transport_total",
                "transport_range_status",
                "actual_receipt_cost",
                "amount",
            }:
                cleaned[k] = copy.deepcopy(v)
                continue
            if key_lower in TECHNICIAN_REDACTED_PRICING_KEYS:
                continue
            if any(
                token in key_lower
                for token in (
                    "labor_rate",
                    "unit_rate",
                    "unit_price",
                    "sales_invoice",
                    "delivery_billable",
                    "delivery_rate",
                    "delivery_base_fee",
                    "build_value",
                    "valuation_rate",
                    "grand_total",
                    "billable_total",
                    "covered_total",
                )
            ):
                continue
            cleaned[k] = strip_non_transport_pricing_fields(
                v,
                preserve_transport_amounts=preserve_transport_amounts,
            )
        return cleaned
    if isinstance(obj, list):
        return [
            strip_non_transport_pricing_fields(
                item,
                preserve_transport_amounts=preserve_transport_amounts,
            )
            for item in obj
        ]
    return obj


def redact_cost_breakdown_for_technician(cb: Any) -> Any:
    if not isinstance(cb, dict):
        return cb
    return {
        k: copy.deepcopy(v)
        for k, v in cb.items()
        if str(k) in _TECH_ALLOWED_COST_BREAKDOWN_KEYS
    }


def redact_billing_config_for_technician(bc: Any) -> Any:
    if not isinstance(bc, dict):
        return bc
    return {
        k: copy.deepcopy(v)
        for k, v in bc.items()
        if str(k) in _TECH_ALLOWED_BILLING_CONFIG_KEYS
    }


def redact_part_order_item_for_technician(item: Any) -> Any:
    if not isinstance(item, dict):
        return item
    return strip_non_transport_pricing_fields(item)


def redact_delivery_timer_for_technician(timer: Any) -> Any:
    if not isinstance(timer, dict):
        return timer
    return strip_non_transport_pricing_fields(timer)


def redact_work_done_item_for_technician(item: Any) -> Any:
    if not isinstance(item, dict):
        return item
    return strip_non_transport_pricing_fields(item)


def redact_part_order_summary_for_technician(summary: Any) -> Any:
    if not isinstance(summary, dict):
        return summary
    out = dict(summary)
    if "part_order_items" in out and isinstance(out["part_order_items"], list):
        out["part_order_items"] = [
            redact_part_order_item_for_technician(i) for i in out["part_order_items"]
        ]
    if "delivery_timers" in out and isinstance(out["delivery_timers"], list):
        out["delivery_timers"] = [
            redact_delivery_timer_for_technician(t) for t in out["delivery_timers"]
        ]
    if "cost_breakdown" in out:
        out["cost_breakdown"] = redact_cost_breakdown_for_technician(out["cost_breakdown"])
    for key in (
        "additional_parts_billable_total",
        "additional_parts_covered_total",
        "delivery_billable_amount",
        "grand_total",
    ):
        out.pop(key, None)
    return out


def redact_work_done_summary_for_technician(summary: Any) -> Any:
    if not isinstance(summary, dict):
        return summary
    out = dict(summary)
    if "work_done_items" in out and isinstance(out["work_done_items"], list):
        out["work_done_items"] = [
            redact_work_done_item_for_technician(i) for i in out["work_done_items"]
        ]
    if "cost_breakdown" in out:
        out["cost_breakdown"] = redact_cost_breakdown_for_technician(out["cost_breakdown"])
    for key in (
        "work_done_billable_total",
        "work_done_covered_total",
        "grand_total",
    ):
        out.pop(key, None)
    return out


def redact_stock_entry_for_technician(stock_entry: Any) -> Any:
    if not isinstance(stock_entry, dict):
        return stock_entry
    return strip_non_transport_pricing_fields(stock_entry)


def redact_job_card_for_technician(job_card: Any) -> Any:
    """Redacts all non-transport pricing from a Job Card record while preserving
    operational data, verified hours, checklists, telemetry, and transport receipts/range."""
    if not isinstance(job_card, dict):
        return job_card
    out = copy.deepcopy(job_card)
    out.pop("erpnext_sales_invoice_id", None)
    if "billing_config" in out:
        out["billing_config"] = redact_billing_config_for_technician(out["billing_config"])
    if "cost_breakdown" in out:
        out["cost_breakdown"] = redact_cost_breakdown_for_technician(out["cost_breakdown"])
    if isinstance(out.get("work_done_items"), list):
        out["work_done_items"] = [
            strip_non_transport_pricing_fields(w) for w in out["work_done_items"]
        ]
    if isinstance(out.get("parts_used"), list):
        out["parts_used"] = [
            strip_non_transport_pricing_fields(p) for p in out["parts_used"]
        ]
    if isinstance(out.get("asset_bom_guardrail"), dict):
        out["asset_bom_guardrail"] = redact_asset_bom_guardrail_for_technician(out["asset_bom_guardrail"])
    if isinstance(out.get("part_order_summary"), dict):
        out["part_order_summary"] = redact_part_order_summary_for_technician(out["part_order_summary"])
    if isinstance(out.get("work_done_summary"), dict):
        out["work_done_summary"] = redact_work_done_summary_for_technician(out["work_done_summary"])
    return out


def redact_asset_bom_guardrail_for_technician(guardrail: Any) -> Any:
    """Strips internal BOM valuation_rate, erp_unit_price, and suggested_rate_kes from
    asset allowed-items / BOM guardrail payloads for non-Admin callers."""
    if not isinstance(guardrail, dict):
        return guardrail
    out = copy.deepcopy(guardrail)
    if isinstance(out.get("components"), list):
        out["components"] = [strip_non_transport_pricing_fields(c) for c in out["components"]]
    if isinstance(out.get("work_done_templates"), list):
        out["work_done_templates"] = [
            strip_non_transport_pricing_fields(t) for t in out["work_done_templates"]
        ]
    return out


def redact_unified_additional_request_for_technician(req: Any) -> Any:
    """Strips non-transport internal pricing from a single unified additional request record
    (keeping transport fields exempt per Technician policy)."""
    if not isinstance(req, dict):
        return req
    out = copy.deepcopy(req)
    if isinstance(out.get("work_items"), list):
        out["work_items"] = [strip_non_transport_pricing_fields(w) for w in out["work_items"]]
    if isinstance(out.get("part_items"), list):
        out["part_items"] = [strip_non_transport_pricing_fields(p) for p in out["part_items"]]
    return strip_non_transport_pricing_fields(out)


def redact_unified_additional_requests_response_for_technician(resp: Any) -> Any:
    """Redacts unified additional request list/submit/approve response envelopes for Technician callers."""
    if not isinstance(resp, dict):
        return resp
    out = copy.deepcopy(resp)
    if isinstance(out.get("request"), dict):
        out["request"] = redact_unified_additional_request_for_technician(out["request"])
    if isinstance(out.get("requests"), list):
        out["requests"] = [
            redact_unified_additional_request_for_technician(r) for r in out["requests"]
        ]
    if isinstance(out.get("work_done_items"), list):
        out["work_done_items"] = [
            redact_work_done_item_for_technician(w) for w in out["work_done_items"]
        ]
    if isinstance(out.get("part_order_items"), list):
        out["part_order_items"] = [
            redact_part_order_item_for_technician(p) for p in out["part_order_items"]
        ]
    if isinstance(out.get("job_card"), dict):
        out["job_card"] = redact_job_card_for_technician(out["job_card"])
    if isinstance(out.get("chat_message"), dict):
        out["chat_message"] = redact_chat_message_for_technician(out["chat_message"])
    if isinstance(out.get("cost_breakdown"), dict):
        out["cost_breakdown"] = redact_cost_breakdown_for_technician(out["cost_breakdown"])
    return out


def redact_chat_message_for_technician(msg: Any) -> Any:
    """Redacts non-transport internal pricing from chat messages for Technician sessions,
    while preserving TRANSPORT_COST_UPDATE cards (receipt amounts, totals, approved range)."""
    if not isinstance(msg, dict):
        return msg
    redacted = copy.deepcopy(msg)
    kind = str(redacted.get("message_kind") or "")
    is_transport_card = kind == "TRANSPORT_COST_UPDATE"
    if isinstance(redacted.get("structured_payload"), dict):
        redacted["structured_payload"] = strip_non_transport_pricing_fields(
            redacted["structured_payload"],
            preserve_transport_amounts=is_transport_card,
        )
    if not is_transport_card and kind in _TECH_SCRUB_BODY_MESSAGE_KINDS:
        redacted["body_text"] = scrub_non_transport_pricing_text(
            str(redacted.get("body_text", ""))
        )
    return redacted


def redact_inventory_request_for_technician(req: Any) -> Any:
    if not isinstance(req, dict):
        return req
    out = copy.deepcopy(req)
    if isinstance(out.get("lines"), list):
        out["lines"] = [strip_non_transport_pricing_fields(l) for l in out["lines"]]
    return out


def redact_part_order_response_for_technician(resp: Any) -> Any:
    """Redacts any part-order / delivery-timer API response envelope for Technician callers."""
    if not isinstance(resp, dict):
        return resp
    out = copy.deepcopy(resp)
    if "item" in out:
        out["item"] = redact_part_order_item_for_technician(out["item"])
    if "items" in out and isinstance(out["items"], list):
        out["items"] = [redact_part_order_item_for_technician(i) for i in out["items"]]
    if "part_order_items" in out and isinstance(out["part_order_items"], list):
        out["part_order_items"] = [
            redact_part_order_item_for_technician(i) for i in out["part_order_items"]
        ]
    if "baseline_items" in out and isinstance(out["baseline_items"], list):
        out["baseline_items"] = [
            redact_part_order_item_for_technician(i) for i in out["baseline_items"]
        ]
    if "part_order_item" in out:
        out["part_order_item"] = redact_part_order_item_for_technician(out["part_order_item"])
    if isinstance(out.get("shortfall_inventory_request"), dict):
        inv_req = out["shortfall_inventory_request"]
        if isinstance(inv_req.get("lines"), list):
            for ln in inv_req["lines"]:
                if isinstance(ln, dict):
                    ln.pop("unit_rate_hint", None)
    if "delivery_timer" in out:
        out["delivery_timer"] = redact_delivery_timer_for_technician(out["delivery_timer"])
    if "delivery_timers" in out and isinstance(out["delivery_timers"], list):
        out["delivery_timers"] = [
            redact_delivery_timer_for_technician(t) for t in out["delivery_timers"]
        ]
    if "summary" in out:
        out["summary"] = redact_part_order_summary_for_technician(out["summary"])
    if "cost_breakdown" in out:
        out["cost_breakdown"] = redact_cost_breakdown_for_technician(out["cost_breakdown"])
    if "job_card" in out:
        out["job_card"] = redact_job_card_for_technician(out["job_card"])
    if "chat_message" in out:
        out["chat_message"] = redact_chat_message_for_technician(out["chat_message"])
    for key in (
        "additional_parts_billable_total",
        "additional_parts_covered_total",
        "delivery_billable_amount",
        "grand_total",
    ):
        out.pop(key, None)
    return out


def redact_work_done_response_for_technician(resp: Any) -> Any:
    """Redacts any work-done API response envelope for Technician callers."""
    if not isinstance(resp, dict):
        return resp
    out = copy.deepcopy(resp)
    if "item" in out:
        out["item"] = redact_work_done_item_for_technician(out["item"])
    if "work_done_item" in out:
        out["work_done_item"] = redact_work_done_item_for_technician(out["work_done_item"])
    if "work_done_items" in out and isinstance(out["work_done_items"], list):
        out["work_done_items"] = [
            redact_work_done_item_for_technician(i) for i in out["work_done_items"]
        ]
    if "summary" in out:
        out["summary"] = redact_work_done_summary_for_technician(out["summary"])
    if "cost_breakdown" in out:
        out["cost_breakdown"] = redact_cost_breakdown_for_technician(out["cost_breakdown"])
    if "job_card" in out:
        out["job_card"] = redact_job_card_for_technician(out["job_card"])
    if "chat_message" in out:
        out["chat_message"] = redact_chat_message_for_technician(out["chat_message"])
    for key in (
        "work_done_billable_total",
        "work_done_covered_total",
        "grand_total",
    ):
        out.pop(key, None)
    return out


def redact_realtime_event_for_technician(event: Any) -> Any:
    """Redacts non-transport pricing inside realtime events pushed/pulled by Technicians."""
    if not isinstance(event, dict):
        return event
    out = copy.deepcopy(event)
    payload = out.get("payload")
    if isinstance(payload, dict):
        clean_payload = dict(payload)
        if isinstance(clean_payload.get("job_card"), dict):
            clean_payload["job_card"] = redact_job_card_for_technician(clean_payload["job_card"])
        if isinstance(clean_payload.get("message"), dict):
            clean_payload["message"] = redact_chat_message_for_technician(clean_payload["message"])
        if isinstance(clean_payload.get("billing_config"), dict):
            clean_payload["billing_config"] = redact_billing_config_for_technician(
                clean_payload["billing_config"]
            )
        if isinstance(clean_payload.get("cost_breakdown"), dict):
            clean_payload["cost_breakdown"] = redact_cost_breakdown_for_technician(
                clean_payload["cost_breakdown"]
            )
        if isinstance(clean_payload.get("work_done_items"), list):
            clean_payload["work_done_items"] = [
                redact_work_done_item_for_technician(w) for w in clean_payload["work_done_items"]
            ]
        if isinstance(clean_payload.get("parts_used"), list):
            clean_payload["parts_used"] = [
                strip_non_transport_pricing_fields(p) for p in clean_payload["parts_used"]
            ]
        if isinstance(clean_payload.get("part_order_item"), dict):
            clean_payload["part_order_item"] = redact_part_order_item_for_technician(
                clean_payload["part_order_item"]
            )
        if isinstance(clean_payload.get("delivery_timer"), dict):
            clean_payload["delivery_timer"] = redact_delivery_timer_for_technician(
                clean_payload["delivery_timer"]
            )
        if isinstance(clean_payload.get("work_done_item"), dict):
            clean_payload["work_done_item"] = redact_work_done_item_for_technician(
                clean_payload["work_done_item"]
            )
        if isinstance(clean_payload.get("part_order_summary"), dict):
            clean_payload["part_order_summary"] = redact_part_order_summary_for_technician(
                clean_payload["part_order_summary"]
            )
        if isinstance(clean_payload.get("work_done_summary"), dict):
            clean_payload["work_done_summary"] = redact_work_done_summary_for_technician(
                clean_payload["work_done_summary"]
            )
        out["payload"] = clean_payload
    return out
