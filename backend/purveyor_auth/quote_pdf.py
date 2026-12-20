"""Client Job Card Quote PDF generator (KES) — zero external dependencies.

Generates clean, valid multi-page A4 PDF 1.4 quotations in two printing modes:
1. `ITEMIZED` (Standard Itemized): Full 5-column breakdown (Category, Description, Qty/Hrs,
   Unit Rate, Amount) plus category subtotals, optional Discount & VAT, 4-column Client Approval
   (including LPO Number), Notes & Terms, and Purveyor BM Ltd Bank & Lipa na M-PESA details.
2. `PRICE_SENSITIVE_CLIENTS` (Price-Sensitive Clients): Bundled lump-sum layout grouped by
   Job Type (`Job Type | DESCRIPTION | AMOUNT (KES)`) hiding individual unit rates, qty/hrs
   columns, and per-line prices; shows Subtotal / Tax / Discount / Total Quote, followed by
   4-column Client Approval (with LPO Number), Notes & Terms, and Bank & Lipa na M-PESA details.
"""

from __future__ import annotations

from datetime import datetime, timedelta, timezone
from enum import Enum
import re
from typing import Any, Optional

from pydantic import BaseModel, Field, model_validator

DEFAULT_QUOTE_LABOR_RATE_KES = 3500.0
DEFAULT_QUOTE_TRANSPORT_KES = 3000.0
DEFAULT_QUOTE_LABOR_HOURS = 1.0
DEFAULT_QUOTE_VALID_DAYS = 14

DEFAULT_BANK_ACCOUNT_NAME = "PURVEYOR BM LTD"
DEFAULT_BANK_ACCOUNT_NUMBER = "01192945451300"
DEFAULT_BANK_NAME = "COOPERATIVE BANK"
DEFAULT_BANK_BRANCH = "DONHOLM BRANCH"
DEFAULT_MPESA_PAYBILL_LABEL = "UWS PAYBILL"
DEFAULT_MPESA_PAYBILL_NUMBER = "523000"
DEFAULT_MPESA_ACCOUNT_NUMBER = "445577#"


class QuotePrintingMode(str, Enum):
    ITEMIZED = "ITEMIZED"
    PRICE_SENSITIVE_CLIENTS = "PRICE_SENSITIVE_CLIENTS"


class QuoteReplacementComponentPayload(BaseModel):
    item_code: str = ""
    item_name: str = Field(..., min_length=1)
    uom: str = Field(default="Nos", min_length=1)
    qty: float = Field(default=1.0, gt=0.0)
    unit_price_kes: float = Field(default=0.0, ge=0.0)
    notes: str = ""


class QuoteWorkItemPayload(BaseModel):
    description: str = Field(..., min_length=1)
    qty: float = Field(default=1.0, gt=0.0)
    unit_rate_kes: float = Field(default=0.0, ge=0.0)


class JobCardQuotePdfRequest(BaseModel):
    quote_number: Optional[str] = None
    job_card_id: Optional[str] = None
    job_card_no: Optional[str] = None
    customer_name: str = Field(default="", max_length=200)
    client_name: Optional[str] = Field(default=None, max_length=200)
    erpnext_customer_id: Optional[str] = None
    asset_id: Optional[str] = None
    asset_name: str = Field(default="", max_length=200)
    site_name: Optional[str] = None
    site_location: Optional[str] = None
    job_type: str = Field(default="Preventive Service & Component Replacement")
    printing_mode: QuotePrintingMode = Field(default=QuotePrintingMode.ITEMIZED)
    currency: str = Field(default="KES", min_length=3, max_length=8)
    on_site_labor_rate_kes: float = Field(default=DEFAULT_QUOTE_LABOR_RATE_KES, ge=0.0)
    estimated_labor_hours: float = Field(default=DEFAULT_QUOTE_LABOR_HOURS, ge=0.0)
    technician_count: int = Field(default=1, ge=1, le=50)
    technician_multiplier: float = Field(default=1.0, gt=0.0, le=10.0)
    billed_transport_kes: float = Field(default=DEFAULT_QUOTE_TRANSPORT_KES, ge=0.0)
    transport_zone_ref: str = Field(default="Standard Service Zone")
    replacement_components: list[QuoteReplacementComponentPayload] = Field(default_factory=list)
    work_items: list[QuoteWorkItemPayload] = Field(default_factory=list)
    vat_rate_pct: float = Field(default=0.0, ge=0.0, le=100.0)
    discount_kes: float = Field(default=0.0, ge=0.0)
    valid_days: int = Field(default=DEFAULT_QUOTE_VALID_DAYS, ge=1, le=365)
    lpo_number: Optional[str] = Field(default=None, max_length=120)
    notes: str = ""
    prepared_by: str = Field(default="Purveyor Operations")
    show_payment_details: bool = True
    bank_account_name: str = Field(default=DEFAULT_BANK_ACCOUNT_NAME, max_length=120)
    bank_account_number: str = Field(default=DEFAULT_BANK_ACCOUNT_NUMBER, max_length=64)
    bank_name: str = Field(default=DEFAULT_BANK_NAME, max_length=120)
    bank_branch: str = Field(default=DEFAULT_BANK_BRANCH, max_length=120)
    mpesa_paybill_label: str = Field(default=DEFAULT_MPESA_PAYBILL_LABEL, max_length=64)
    mpesa_paybill_number: str = Field(default=DEFAULT_MPESA_PAYBILL_NUMBER, max_length=64)
    mpesa_account_number: str = Field(default=DEFAULT_MPESA_ACCOUNT_NUMBER, max_length=64)

    @model_validator(mode="after")
    def _normalize_names(self) -> "JobCardQuotePdfRequest":
        if not self.customer_name.strip() and self.client_name and self.client_name.strip():
            self.customer_name = self.client_name.strip()
        else:
            self.customer_name = self.customer_name.strip()
        self.asset_name = self.asset_name.strip()
        if self.lpo_number is not None:
            cleaned = self.lpo_number.strip()
            self.lpo_number = cleaned or None
        return self


def build_quote_request_from_job_card(
    job_card: dict[str, Any],
    *,
    printing_mode: QuotePrintingMode = QuotePrintingMode.ITEMIZED,
    discount_kes: float = 0.0,
) -> JobCardQuotePdfRequest:
    """Build a quote request pre-populated from a persisted Job Card record (including approved
    additional part orders, delivery timer fees, and approved additional work-done orders)."""
    billing_cfg = job_card.get("billing_config") or {}
    breakdown = job_card.get("cost_breakdown") or {}
    assigned_list = job_card.get("assigned_technicians") or []

    labor_rate = float(billing_cfg.get("hourly_labor_rate", DEFAULT_QUOTE_LABOR_RATE_KES))
    if labor_rate <= 0:
        labor_rate = DEFAULT_QUOTE_LABOR_RATE_KES

    raw_transport = billing_cfg.get("transport_billed_amount")
    if raw_transport is None:
        raw_transport = billing_cfg.get("zone_flat_rate")
    if raw_transport is None:
        raw_transport = breakdown.get("transport_total")
    transport_kes = float(raw_transport) if raw_transport is not None else DEFAULT_QUOTE_TRANSPORT_KES
    if transport_kes <= 0 and raw_transport is None:
        transport_kes = DEFAULT_QUOTE_TRANSPORT_KES

    active_hours = float(breakdown.get("billable_hours") or breakdown.get("active_hours") or 0.0)
    if active_hours <= 0:
        active_hours = DEFAULT_QUOTE_LABOR_HOURS

    tech_count = int(billing_cfg.get("technician_count") or len(assigned_list) or 1)
    tech_multiplier = float(billing_cfg.get("technician_multiplier") or 1.0)

    components: list[QuoteReplacementComponentPayload] = []
    seen_part_keys: set[tuple[str, str]] = set()
    for part in job_card.get("parts_used") or []:
        if not isinstance(part, dict):
            continue
        is_billable = bool(part.get("is_billable", True))
        coverage = str(part.get("coverage_reason", "Billable"))
        unit_price = float(
            part.get("dashboard_unit_price")
            if part.get("dashboard_unit_price") is not None
            else part.get("unit_rate", part.get("erp_unit_price", 0.0))
        )
        if not is_billable or coverage != "Billable":
            unit_price = 0.0
        qty = max(0.01, float(part.get("qty") or 1.0))
        code = str(part.get("erpnext_item_code") or "").strip()
        name = str(part.get("item_name") or "Replacement Component").strip()
        components.append(
            QuoteReplacementComponentPayload(
                item_code=code,
                item_name=name,
                uom=str(part.get("uom") or "Nos"),
                qty=qty,
                unit_price_kes=unit_price,
                notes="" if coverage == "Billable" else f"Covered ({coverage})",
            )
        )
        seen_part_keys.add((code.lower(), name.lower()))

    # Include approved ADDITIONAL_REQUESTED part orders not already in parts_used
    part_order_summary = job_card.get("part_order_summary") or {}
    for po in part_order_summary.get("items") or []:
        if not isinstance(po, dict):
            continue
        if po.get("origin_type") != "ADDITIONAL_REQUESTED":
            continue
        if po.get("approval_status") != "APPROVED":
            continue
        code = str(po.get("erpnext_item_code") or "").strip()
        name = str(po.get("item_name") or "Additional Replacement Part").strip()
        if (code.lower(), name.lower()) in seen_part_keys:
            continue
        is_billable = bool(po.get("is_billable", True))
        coverage = str(po.get("coverage_type") or "Billable")
        unit_price = float(po.get("dashboard_unit_price") or po.get("erp_unit_price") or 0.0)
        if not is_billable or coverage != "Billable":
            unit_price = 0.0
        qty = max(0.01, float(po.get("qty") or 1.0))
        components.append(
            QuoteReplacementComponentPayload(
                item_code=code,
                item_name=name,
                uom=str(po.get("uom") or "Nos"),
                qty=qty,
                unit_price_kes=unit_price,
                notes="Additional Approved" if coverage == "Billable" else f"Additional ({coverage})",
            )
        )
        seen_part_keys.add((code.lower(), name.lower()))

    work_items: list[QuoteWorkItemPayload] = []
    seen_work_desc: set[str] = set()
    for item in job_card.get("work_done_items") or []:
        if not isinstance(item, dict):
            continue
        is_billable = bool(item.get("is_billable", True))
        coverage = str(item.get("coverage_reason", "Billable"))
        rate = float(
            item.get("work_item_rate")
            if item.get("work_item_rate") is not None
            else item.get("unit_rate", 0.0)
        )
        if not is_billable or coverage != "Billable":
            continue
        if rate <= 0:
            continue
        desc = str(item.get("description") or "Service Task").strip()
        work_items.append(
            QuoteWorkItemPayload(
                description=desc,
                qty=max(0.01, float(item.get("qty") or 1.0)),
                unit_rate_kes=rate,
            )
        )
        seen_work_desc.add(desc.lower())

    # Include approved additional work-done orders
    work_done_summary = job_card.get("work_done_summary") or {}
    for wo in work_done_summary.get("work_done_items") or []:
        if not isinstance(wo, dict):
            continue
        if wo.get("origin_type") != "ADDITIONAL_WORK_ORDER":
            continue
        if wo.get("approval_status") != "APPROVED":
            continue
        is_billable = bool(wo.get("is_billable", True))
        coverage = str(wo.get("coverage_type") or "Billable")
        rate = float(wo.get("unit_rate") or 0.0)
        if not is_billable or coverage != "Billable" or rate <= 0:
            continue
        desc = str(wo.get("title") or wo.get("description") or "Additional Service Task").strip()
        if desc.lower() in seen_work_desc:
            continue
        work_items.append(
            QuoteWorkItemPayload(
                description=desc,
                qty=max(0.01, float(wo.get("qty") or 1.0)),
                unit_rate_kes=rate,
            )
        )
        seen_work_desc.add(desc.lower())

    # Include arrived additional part delivery fees when present
    delivery_total = round(
        sum(
            float(t.get("delivery_billable_amount") or 0.0)
            for t in (part_order_summary.get("delivery_timers") or [])
            if isinstance(t, dict) and t.get("timer_status") == "ARRIVED_AT_SITE"
        ),
        2,
    )
    if delivery_total > 0:
        work_items.append(
            QuoteWorkItemPayload(
                description="Additional Parts Express Delivery",
                qty=1.0,
                unit_rate_kes=delivery_total,
            )
        )

    asset_id = str(job_card.get("asset_id") or "").strip() or None
    asset_name = str(job_card.get("asset_name") or "").strip() or (asset_id or "Standalone Field Equipment")

    return JobCardQuotePdfRequest(
        job_card_id=str(job_card.get("id") or ""),
        job_card_no=str(job_card.get("job_card_no") or ""),
        customer_name=str(job_card.get("client_name") or "Valued Client"),
        erpnext_customer_id=str(job_card.get("erpnext_customer_id") or "") or None,
        asset_id=asset_id,
        asset_name=asset_name,
        site_name=str(job_card.get("site_name") or "") or None,
        site_location=str(job_card.get("site_location") or "") or None,
        job_type=str(job_card.get("job_type") or "Preventive Service & Component Replacement"),
        printing_mode=printing_mode,
        currency="KES",
        on_site_labor_rate_kes=labor_rate,
        estimated_labor_hours=active_hours,
        technician_count=max(1, tech_count),
        technician_multiplier=max(0.1, tech_multiplier),
        billed_transport_kes=transport_kes,
        transport_zone_ref=str(billing_cfg.get("transport_zone_ref") or "Standard Service Zone"),
        replacement_components=components,
        work_items=work_items,
        discount_kes=max(0.0, float(discount_kes or 0.0)),
    )


def compute_quote_totals(req: JobCardQuotePdfRequest, now: Optional[datetime] = None) -> dict[str, Any]:
    """Compute authoritative KES totals for a Client Job Card Quote."""
    issued_at = now or datetime.now(timezone.utc)
    valid_until = issued_at + timedelta(days=req.valid_days)

    quote_number = (req.quote_number or "").strip()
    if not quote_number:
        ref = (req.job_card_no or "JC").strip().replace(" ", "-")
        quote_number = f"QT-{ref}-{issued_at.strftime('%Y%m%d')}"

    labor_total = round(
        req.on_site_labor_rate_kes
        * req.estimated_labor_hours
        * req.technician_count
        * req.technician_multiplier,
        2,
    )
    transport_total = round(req.billed_transport_kes, 2)

    component_rows = []
    components_total = 0.0
    for c in req.replacement_components:
        line_total = round(c.qty * c.unit_price_kes, 2)
        components_total = round(components_total + line_total, 2)
        component_rows.append(
            {
                "item_code": c.item_code.strip(),
                "item_name": c.item_name.strip(),
                "uom": c.uom.strip() or "Nos",
                "qty": c.qty,
                "unit_price_kes": round(c.unit_price_kes, 2),
                "line_total": line_total,
                "notes": c.notes.strip(),
            }
        )

    work_rows = []
    work_items_total = 0.0
    for w in req.work_items:
        line_total = round(w.qty * w.unit_rate_kes, 2)
        work_items_total = round(work_items_total + line_total, 2)
        work_rows.append(
            {
                "description": w.description.strip(),
                "qty": w.qty,
                "unit_rate_kes": round(w.unit_rate_kes, 2),
                "line_total": line_total,
            }
        )

    subtotal = round(labor_total + transport_total + components_total + work_items_total, 2)
    discount_kes = round(min(max(0.0, req.discount_kes), subtotal), 2)
    taxable_base = round(max(0.0, subtotal - discount_kes), 2)
    vat_amount = round(taxable_base * (req.vat_rate_pct / 100.0), 2)
    grand_total = round(taxable_base + vat_amount, 2)

    return {
        "quote_number": quote_number,
        "printing_mode": req.printing_mode.value,
        "issued_at": issued_at,
        "valid_until": valid_until,
        "currency": "KES",
        "labor_total": labor_total,
        "transport_total": transport_total,
        "components_total": components_total,
        "work_items_total": work_items_total,
        "subtotal": subtotal,
        "discount_kes": discount_kes,
        "taxable_base": taxable_base,
        "vat_rate_pct": round(req.vat_rate_pct, 2),
        "vat_amount": vat_amount,
        "grand_total": grand_total,
        "lpo_number": req.lpo_number or "",
        "component_rows": component_rows,
        "work_rows": work_rows,
    }


def build_quote_filename(req: JobCardQuotePdfRequest, quote_number: str) -> str:
    def _slug(val: str, fallback: str) -> str:
        cleaned = re.sub(r"[^A-Za-z0-9]+", "-", (val or "").strip()).strip("-")
        return (cleaned[:32] or fallback)

    q_part = _slug(quote_number, "Quote")
    c_part = _slug(req.customer_name, "Client")
    a_part = _slug(req.asset_name or req.asset_id or "", "Asset")
    return f"{q_part}_{c_part}_{a_part}.pdf"


# ---------------------------------------------------------------------------
# Pure-Python A4 PDF 1.4 Layout Engine (Helvetica / Helvetica-Bold)
# ---------------------------------------------------------------------------

PAGE_W = 595.0
PAGE_H = 842.0
MARGIN_L = 42.0
MARGIN_R = 42.0
CONTENT_W = PAGE_W - MARGIN_L - MARGIN_R

# Approximate Helvetica character width factors (in 1/1000 em) for clean wrapping & right alignment
_NARROW_CHARS = set("ilIjtfr1.,:;!'|()[] ")
_WIDE_CHARS = set("MWmw@%#&")
_MEDIUM_UPPER = set("ABCDEFGHKLNOPQRSTUVXYZ023456789")


def _sanitize_pdf_text(text: Any) -> str:
    s = str(text if text is not None else "")
    replacements = {
        "\u2014": "-",
        "\u2013": "-",
        "\u2018": "'",
        "\u2019": "'",
        "\u201c": '"',
        "\u201d": '"',
        "\u2022": "*",
        "\u00b7": "-",
        "\u2192": "->",
        "\u00a0": " ",
        "\u00b3": "3",
        "\u2026": "...",
        "\u00d7": "x",
    }
    for src, dst in replacements.items():
        s = s.replace(src, dst)
    return s.encode("ascii", "replace").decode("ascii")


def _escape_pdf_str(text: str) -> str:
    safe = _sanitize_pdf_text(text)
    return safe.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")


def _estimate_text_width(text: str, font_size: float, bold: bool = False) -> float:
    safe = _sanitize_pdf_text(text)
    total = 0.0
    for ch in safe:
        if ch in _NARROW_CHARS:
            w = 0.28
        elif ch in _WIDE_CHARS:
            w = 0.82
        elif ch in _MEDIUM_UPPER:
            w = 0.62
        else:
            w = 0.53
        total += w
    scale = 1.05 if bold else 1.0
    return total * font_size * scale


def _wrap_text(text: str, max_width: float, font_size: float, bold: bool = False) -> list[str]:
    safe = _sanitize_pdf_text(text).strip()
    if not safe:
        return [""]
    lines: list[str] = []
    for paragraph in safe.splitlines():
        words = paragraph.split()
        if not words:
            lines.append("")
            continue
        current = words[0]
        for word in words[1:]:
            candidate = f"{current} {word}"
            if _estimate_text_width(candidate, font_size, bold=bold) <= max_width:
                current = candidate
            else:
                lines.append(current)
                current = word
        lines.append(current)
    return lines or [""]


def _fmt_kes(amount: float) -> str:
    return f"KES {amount:,.2f}"


def _fmt_qty(value: float) -> str:
    if abs(value - round(value)) < 1e-6:
        return str(int(round(value)))
    return f"{value:.2f}".rstrip("0").rstrip(".")


class _PdfCanvas:
    """Simple multi-page PDF 1.4 canvas using top-down coordinates (y=0 at top)."""

    def __init__(self) -> None:
        self.pages: list[list[str]] = []
        self._ops: list[str] = []
        self.new_page()

    def new_page(self) -> None:
        self._ops = []
        self.pages.append(self._ops)

    def _y(self, y_top: float) -> float:
        return PAGE_H - y_top

    def fill_rect(self, x: float, y_top: float, w: float, h: float, rgb: tuple[float, float, float]) -> None:
        r, g, b = rgb
        y_bottom = PAGE_H - (y_top + h)
        self._ops.append(f"q {r:.3f} {g:.3f} {b:.3f} rg {x:.2f} {y_bottom:.2f} {w:.2f} {h:.2f} re f Q")

    def stroke_rect(
        self,
        x: float,
        y_top: float,
        w: float,
        h: float,
        rgb: tuple[float, float, float],
        line_width: float = 0.75,
    ) -> None:
        r, g, b = rgb
        y_bottom = PAGE_H - (y_top + h)
        self._ops.append(
            f"q {line_width:.2f} w {r:.3f} {g:.3f} {b:.3f} RG {x:.2f} {y_bottom:.2f} {w:.2f} {h:.2f} re S Q"
        )

    def line(
        self,
        x1: float,
        y1_top: float,
        x2: float,
        y2_top: float,
        rgb: tuple[float, float, float],
        line_width: float = 0.75,
    ) -> None:
        r, g, b = rgb
        self._ops.append(
            f"q {line_width:.2f} w {r:.3f} {g:.3f} {b:.3f} RG "
            f"{x1:.2f} {self._y(y1_top):.2f} m {x2:.2f} {self._y(y2_top):.2f} l S Q"
        )

    def text(
        self,
        x: float,
        y_top: float,
        text: str,
        size: float = 10.0,
        bold: bool = False,
        rgb: tuple[float, float, float] = (0.09, 0.13, 0.20),
        align: str = "left",
    ) -> None:
        font = "F2" if bold else "F1"
        r, g, b = rgb
        draw_x = x
        if align == "right":
            draw_x = x - _estimate_text_width(text, size, bold=bold)
        elif align == "center":
            draw_x = x - _estimate_text_width(text, size, bold=bold) / 2.0
        escaped = _escape_pdf_str(text)
        y_pdf = self._y(y_top + size * 0.78)
        self._ops.append(
            f"BT /{font} {size:.2f} Tf {r:.3f} {g:.3f} {b:.3f} rg 1 0 0 1 {draw_x:.2f} {y_pdf:.2f} Tm ({escaped}) Tj ET"
        )

    def build_bytes(self) -> bytes:
        objects: list[bytes] = []

        num_pages = len(self.pages)
        page_obj_ids = [5 + i * 2 for i in range(num_pages)]
        kids_str = " ".join(f"{pid} 0 R" for pid in page_obj_ids)

        objects.append(b"<< /Type /Catalog /Pages 2 0 R >>")
        objects.append(f"<< /Type /Pages /Kids [{kids_str}] /Count {num_pages} >>".encode("ascii"))
        objects.append(b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")
        objects.append(b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold >>")

        for idx, ops in enumerate(self.pages):
            page_id = 5 + idx * 2
            content_id = page_id + 1
            stream_bytes = ("\n".join(ops) + "\n").encode("ascii")
            page_dict = (
                f"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 {PAGE_W:.0f} {PAGE_H:.0f}] "
                f"/Resources << /Font << /F1 3 0 R /F2 4 0 R >> >> "
                f"/Contents {content_id} 0 R >>"
            ).encode("ascii")
            content_obj = (
                f"<< /Length {len(stream_bytes)} >>\nstream\n".encode("ascii")
                + stream_bytes
                + b"endstream"
            )
            objects.append(page_dict)
            objects.append(content_obj)

        out = bytearray(b"%PDF-1.4\n%\xe2\xe3\xcf\xd3\n")
        offsets: list[int] = [0]
        for obj_num, obj_body in enumerate(objects, start=1):
            offsets.append(len(out))
            out.extend(f"{obj_num} 0 obj\n".encode("ascii"))
            out.extend(obj_body)
            out.extend(b"\nendobj\n")

        xref_offset = len(out)
        out.extend(f"xref\n0 {len(objects) + 1}\n".encode("ascii"))
        out.extend(b"0000000000 65535 f \n")
        for off in offsets[1:]:
            out.extend(f"{off:010d} 00000 n \n".encode("ascii"))

        out.extend(
            (
                f"trailer\n<< /Size {len(objects) + 1} /Root 1 0 R >>\n"
                f"startxref\n{xref_offset}\n%%EOF\n"
            ).encode("ascii")
        )
        return bytes(out)


# Palette (matches Purveyor Navy + Cyan Operations theme + M-PESA brand accents)
_NAVY = (0.059, 0.090, 0.165)         # #0F172A
_SLATE_DARK = (0.118, 0.161, 0.231)   # #1E293B
_SLATE_MUTED = (0.392, 0.455, 0.545)  # #64748B
_TEXT_DARK = (0.059, 0.090, 0.165)
_CYAN = (0.024, 0.714, 0.831)         # #06B6D4
_BG_LIGHT = (0.973, 0.980, 0.988)     # #F8FAFC
_BORDER = (0.796, 0.835, 0.882)       # #CBD5E1
_WHITE = (1.0, 1.0, 1.0)
_CYAN_LIGHT = (0.878, 0.969, 0.988)
_MPESA_GREEN = (0.133, 0.655, 0.271)  # #22A745
_MPESA_RED = (0.863, 0.149, 0.149)    # #DC2626
_BLACK = (0.04, 0.04, 0.04)


def render_job_card_quote_pdf(
    req: JobCardQuotePdfRequest,
    now: Optional[datetime] = None,
) -> tuple[bytes, dict[str, Any]]:
    """Render a client-facing Job Card Quote PDF and return (pdf_bytes, summary_dict)."""
    summary = compute_quote_totals(req, now=now)
    issued_str = summary["issued_at"].strftime("%d %b %Y")
    valid_str = summary["valid_until"].strftime("%d %b %Y")
    is_price_sensitive = req.printing_mode == QuotePrintingMode.PRICE_SENSITIVE_CLIENTS

    customer_display = req.customer_name.strip() or "Valued Client"
    asset_display = req.asset_name.strip() or (req.asset_id.strip() if req.asset_id else "General Service Equipment")

    canvas = _PdfCanvas()

    def draw_header_banner(continued: bool = False) -> float:
        banner_h = 84.0 if not continued else 48.0
        canvas.fill_rect(0, 0, PAGE_W, banner_h, _NAVY)
        canvas.fill_rect(0, banner_h, PAGE_W, 3.5, _CYAN)

        if not continued:
            canvas.text(MARGIN_L, 20, "PURVEYOR OPERATIONS", size=17, bold=True, rgb=_WHITE)
            canvas.text(
                MARGIN_L,
                42,
                "Water Treatment, RO Plants & Field Service Engineering",
                size=9,
                bold=False,
                rgb=(0.78, 0.85, 0.92),
            )
            canvas.text(
                MARGIN_L,
                56,
                "All prices quoted in Kenyan Shillings (KES)",
                size=8.5,
                bold=False,
                rgb=(0.58, 0.78, 0.86),
            )

            canvas.text(PAGE_W - MARGIN_R, 18, "JOB CARD QUOTATION", size=14, bold=True, rgb=_CYAN, align="right")
            canvas.text(
                PAGE_W - MARGIN_R,
                38,
                f"Quote No: {summary['quote_number']}",
                size=9,
                bold=True,
                rgb=_WHITE,
                align="right",
            )
            canvas.text(
                PAGE_W - MARGIN_R,
                52,
                f"Date: {issued_str}  |  Valid Until: {valid_str}",
                size=8.5,
                bold=False,
                rgb=(0.78, 0.85, 0.92),
                align="right",
            )
        else:
            canvas.text(MARGIN_L, 16, "PURVEYOR OPERATIONS - JOB CARD QUOTATION (CONT.)", size=12, bold=True, rgb=_WHITE)
            canvas.text(
                PAGE_W - MARGIN_R,
                18,
                f"Quote No: {summary['quote_number']}",
                size=9,
                bold=True,
                rgb=_CYAN,
                align="right",
            )
        return banner_h + 18.0

    def draw_approval_strip(y: float) -> float:
        sig_box_h = 66.0
        if y + sig_box_h > PAGE_H - 46.0:
            canvas.new_page()
            y = draw_header_banner(continued=True) + 10.0

        canvas.fill_rect(MARGIN_L, y, CONTENT_W, sig_box_h, _CYAN_LIGHT)
        canvas.stroke_rect(MARGIN_L, y, CONTENT_W, sig_box_h, _BORDER, line_width=0.75)
        canvas.text(MARGIN_L + 12, y + 8, f"CLIENT APPROVAL - {customer_display.upper()}", size=8.5, bold=True, rgb=_NAVY)

        # 4 columns: Authorized Name & Title | Client Signature / Stamp | Date | LPO number
        col_widths = [148.0, 148.0, 82.0, 89.0]
        gap = 10.0
        line_y = y + 42.0
        sx = MARGIN_L + 12.0
        labels = ["Authorized Name & Title", "Client Signature / Stamp", "Date", "LPO number"]
        for idx, sig_label in enumerate(labels):
            cw = col_widths[idx]
            if idx == 3 and req.lpo_number:
                canvas.text(sx, line_y - 13, req.lpo_number[:22], size=8.5, bold=True, rgb=_TEXT_DARK)
            canvas.line(sx, line_y, sx + cw, line_y, _SLATE_MUTED, line_width=0.7)
            canvas.text(sx, line_y + 5, sig_label, size=7.5, rgb=_SLATE_MUTED)
            sx += cw + gap
        return y + sig_box_h

    def draw_payment_details_block(y: float) -> float:
        if not req.show_payment_details:
            return y
        needed_h = 62.0
        if y + needed_h > PAGE_H - 42.0:
            canvas.new_page()
            y = draw_header_banner(continued=True) + 10.0

        # Heading: Bank Details: (underlined)
        canvas.text(MARGIN_L, y, "Bank Details:", size=9.5, bold=True, rgb=_BLACK)
        canvas.line(MARGIN_L, y + 11.5, MARGIN_L + 62.0, y + 11.5, _BLACK, line_width=0.8)
        y += 16.0

        # Bank line: PURVEYOR BM LTD | A/C NO. 01192945451300 | COOPERATIVE BANK | DONHOLM BRANCH
        bank_segments = [
            req.bank_account_name.strip() or DEFAULT_BANK_ACCOUNT_NAME,
            f"A/C NO. {req.bank_account_number.strip() or DEFAULT_BANK_ACCOUNT_NUMBER}",
            req.bank_name.strip() or DEFAULT_BANK_NAME,
            req.bank_branch.strip() or DEFAULT_BANK_BRANCH,
        ]
        bx = MARGIN_L
        for s_idx, seg in enumerate(bank_segments):
            if s_idx > 0:
                canvas.text(bx + 3.0, y, "|", size=9.5, bold=True, rgb=_MPESA_RED)
                bx += 11.0
            canvas.text(bx, y, seg, size=9.5, bold=True, rgb=_BLACK)
            bx += _estimate_text_width(seg, 9.5, bold=True) + 3.0
        y += 20.0

        # LIPA NA M-PESA vector lockup + UWS PAYBILL + ACCOUNT NUMBER
        mx = MARGIN_L
        canvas.text(mx, y + 1.5, "LIPA NA", size=8.5, bold=True, rgb=_MPESA_GREEN)
        mx += _estimate_text_width("LIPA NA", 8.5, bold=True) + 4.0
        canvas.text(mx, y - 0.5, "m", size=12.5, bold=True, rgb=_MPESA_GREEN)
        mx += _estimate_text_width("m", 12.5, bold=True) + 1.5
        # Compact red M-PESA mobile accent glyph
        canvas.fill_rect(mx, y + 2.5, 8.5, 6.0, _MPESA_RED)
        canvas.fill_rect(mx + 1.5, y + 4.0, 5.5, 2.5, _WHITE)
        mx += 10.5
        canvas.text(mx, y - 0.5, "pesa", size=12.5, bold=True, rgb=_MPESA_GREEN)
        mx += _estimate_text_width("pesa", 12.5, bold=True) + 9.0

        paybill_lbl = (req.mpesa_paybill_label.strip() or DEFAULT_MPESA_PAYBILL_LABEL).upper()
        paybill_num = req.mpesa_paybill_number.strip() or DEFAULT_MPESA_PAYBILL_NUMBER
        acct_num = req.mpesa_account_number.strip() or DEFAULT_MPESA_ACCOUNT_NUMBER

        canvas.text(mx, y + 1.0, paybill_lbl, size=10.0, bold=True, rgb=_MPESA_GREEN)
        mx += _estimate_text_width(paybill_lbl, 10.0, bold=True) + 6.0
        canvas.text(mx, y + 1.0, paybill_num, size=10.5, bold=True, rgb=_BLACK)
        mx += _estimate_text_width(paybill_num, 10.5, bold=True) + 14.0

        canvas.text(mx, y + 1.0, "ACCOUNT NUMBER", size=10.0, bold=True, rgb=_MPESA_GREEN)
        mx += _estimate_text_width("ACCOUNT NUMBER", 10.0, bold=True) + 6.0
        canvas.text(mx, y + 1.0, acct_num, size=10.5, bold=True, rgb=_BLACK)

        return y + 18.0

    # --- Page 1 Header ---
    y = draw_header_banner(continued=False)

    # --- Customer Name & Asset Name Identity Card ---
    card_h = 92.0
    half_w = (CONTENT_W - 12.0) / 2.0
    right_x = MARGIN_L + half_w + 12.0

    # Left card: Customer
    canvas.fill_rect(MARGIN_L, y, half_w, card_h, _BG_LIGHT)
    canvas.stroke_rect(MARGIN_L, y, half_w, card_h, _BORDER, line_width=0.75)
    canvas.fill_rect(MARGIN_L, y, 3.5, card_h, _CYAN)
    canvas.text(MARGIN_L + 12, y + 10, "CLIENT / CUSTOMER", size=8, bold=True, rgb=_SLATE_MUTED)
    cust_lines = _wrap_text(customer_display, half_w - 22, 11.5, bold=True)[:2]
    cy = y + 24
    for cl in cust_lines:
        canvas.text(MARGIN_L + 12, cy, cl, size=11.5, bold=True, rgb=_TEXT_DARK)
        cy += 14
    site_line = " - ".join(
        p for p in [(req.site_name or "").strip(), (req.site_location or "").strip()]
        if p
    )
    if req.site_name and req.site_location and req.site_name.strip() == req.site_location.strip():
        site_line = req.site_name.strip()
    if site_line:
        for sl in _wrap_text(f"Site: {site_line}", half_w - 22, 8.5)[:2]:
            canvas.text(MARGIN_L + 12, cy + 2, sl, size=8.5, rgb=_SLATE_MUTED)
            cy += 11
    if req.erpnext_customer_id:
        canvas.text(MARGIN_L + 12, y + card_h - 15, f"Customer Ref: {req.erpnext_customer_id}", size=8, rgb=_SLATE_MUTED)

    # Right card: Asset & Job Card
    canvas.fill_rect(right_x, y, half_w, card_h, _BG_LIGHT)
    canvas.stroke_rect(right_x, y, half_w, card_h, _BORDER, line_width=0.75)
    canvas.fill_rect(right_x, y, 3.5, card_h, _NAVY)
    canvas.text(right_x + 12, y + 10, "ASSET & JOB DETAILS", size=8, bold=True, rgb=_SLATE_MUTED)
    asset_lines = _wrap_text(asset_display, half_w - 22, 11.5, bold=True)[:2]
    ay = y + 24
    for al in asset_lines:
        canvas.text(right_x + 12, ay, al, size=11.5, bold=True, rgb=_TEXT_DARK)
        ay += 14
    if req.asset_id and req.asset_id.strip() and req.asset_id.strip() != asset_display:
        canvas.text(right_x + 12, ay + 2, f"Asset ID: {req.asset_id.strip()}", size=8.5, rgb=_SLATE_MUTED)
        ay += 11
    if is_price_sensitive:
        # Job Type is displayed in Column 1 of the bundled breakdown table
        if req.job_card_no and req.job_card_no.strip():
            canvas.text(right_x + 12, ay + 2, f"Job Card: {req.job_card_no.strip()}", size=8.5, rgb=_SLATE_MUTED)
    else:
        job_meta = req.job_type.strip() or "Field Service"
        if req.job_card_no and req.job_card_no.strip():
            job_meta = f"Job Card: {req.job_card_no.strip()} | {job_meta}"
        for jl in _wrap_text(job_meta, half_w - 22, 8.5)[:2]:
            canvas.text(right_x + 12, ay + 2, jl, size=8.5, rgb=_SLATE_MUTED)
            ay += 11

    y += card_h + 18.0

    # --- Section Title ---
    canvas.text(MARGIN_L, y, "QUOTATION BREAKDOWN (KES)", size=10.5, bold=True, rgb=_TEXT_DARK)
    y += 16.0

    # Build shared scope rows
    table_rows: list[dict[str, str]] = []

    labor_desc = "On-Site Field Engineering & Technical Labor"
    if not is_price_sensitive and (req.technician_count > 1 or abs(req.technician_multiplier - 1.0) > 1e-6):
        labor_desc += f" ({req.technician_count} tech(s), {req.technician_multiplier:g}x)"
    qty_labor_str = f"{_fmt_qty(req.estimated_labor_hours)} hr(s)"
    if req.technician_count > 1:
        qty_labor_str += f" x{req.technician_count}"
    table_rows.append(
        {
            "category": "On-Site Labor",
            "description": labor_desc,
            "qty": qty_labor_str,
            "rate": _fmt_kes(req.on_site_labor_rate_kes),
            "amount": _fmt_kes(summary["labor_total"]),
        }
    )

    zone_note = req.transport_zone_ref.strip()
    transport_desc = f"Billed Transport & Mobilization ({zone_note})" if zone_note else "Billed Transport & Mobilization"
    table_rows.append(
        {
            "category": "Billed Transport",
            "description": transport_desc,
            "qty": "1 Trip",
            "rate": _fmt_kes(req.billed_transport_kes),
            "amount": _fmt_kes(summary["transport_total"]),
        }
    )

    for comp in summary["component_rows"]:
        desc = comp["item_name"]
        if comp["item_code"]:
            desc = f"{desc} [{comp['item_code']}]"
        if is_price_sensitive and comp["qty"] != 1.0:
            desc = f"{desc} (x{_fmt_qty(comp['qty'])} {comp['uom']})"
        if comp["notes"]:
            desc = f"{desc} - {comp['notes']}"
        table_rows.append(
            {
                "category": "Replacement Part",
                "description": desc,
                "qty": f"{_fmt_qty(comp['qty'])} {comp['uom']}",
                "rate": _fmt_kes(comp["unit_price_kes"]),
                "amount": _fmt_kes(comp["line_total"]),
            }
        )

    for work in summary["work_rows"]:
        desc = work["description"]
        if is_price_sensitive and work["qty"] != 1.0:
            desc = f"{desc} (x{_fmt_qty(work['qty'])})"
        table_rows.append(
            {
                "category": "Service Task",
                "description": desc,
                "qty": _fmt_qty(work["qty"]),
                "rate": _fmt_kes(work["unit_rate_kes"]),
                "amount": _fmt_kes(work["line_total"]),
            }
        )

    page_bottom_limit = PAGE_H - 90.0

    if is_price_sensitive:
        # =====================================================================
        # PRICE-SENSITIVE CLIENTS MODE: Bundled 3-Column Lump-Sum Layout
        # Columns: Job Type | DESCRIPTION (Category + Item) | AMOUNT (KES)
        # =====================================================================
        col_job_x = MARGIN_L + 8.0
        col_job_w = 114.0
        col_ps_cat_x = MARGIN_L + 132.0
        col_ps_desc_x = MARGIN_L + 216.0
        col_ps_desc_w = 198.0
        col_ps_amt_x = MARGIN_L + 422.0
        col_ps_amt_r = MARGIN_L + CONTENT_W - 8.0

        def draw_ps_table_header(hy: float) -> float:
            row_h = 24.0
            canvas.fill_rect(MARGIN_L, hy, CONTENT_W, row_h, _SLATE_DARK)
            canvas.text(col_job_x, hy + 7, "Job Type", size=8.5, bold=True, rgb=_WHITE)
            canvas.text(col_ps_cat_x, hy + 7, "DESCRIPTION", size=8.5, bold=True, rgb=_WHITE)
            canvas.text(col_ps_amt_r, hy + 7, "AMOUNT (KES)", size=8.5, bold=True, rgb=_WHITE, align="right")
            return hy + row_h

        y = draw_ps_table_header(y)
        group_start_y = y
        group_start_page_idx = len(canvas.pages) - 1
        job_type_lines = _wrap_text(req.job_type.strip() or "Field Service", col_job_w, 8.5)

        for idx, row in enumerate(table_rows):
            desc_lines = _wrap_text(row["description"], col_ps_desc_w, 9.0)
            row_h = max(24.0, 10.0 + len(desc_lines) * 12.0)

            if y + row_h > page_bottom_limit:
                canvas.new_page()
                y = draw_header_banner(continued=True)
                y = draw_ps_table_header(y)

            if idx % 2 == 1:
                canvas.fill_rect(col_ps_cat_x - 6.0, y, col_ps_amt_x - (col_ps_cat_x - 6.0) - 4.0, row_h, _BG_LIGHT)

            canvas.text(col_ps_cat_x, y + 7, row["category"], size=8.5, bold=True, rgb=_SLATE_DARK)
            dy = y + 7
            for dl in desc_lines:
                canvas.text(col_ps_desc_x, dy, dl, size=9.0, rgb=_TEXT_DARK)
                dy += 12.0

            y += row_h
            canvas.line(col_ps_cat_x - 6.0, y, col_ps_amt_x - 4.0, y, _BORDER, line_width=0.5)

        # Draw grouped Job Type on left and vertically centered bundled package total on right
        # on the first page of the table block so it unambiguously spans the entire scope.
        saved_ops = canvas._ops
        canvas._ops = canvas.pages[group_start_page_idx]
        group_end_y = y if group_start_page_idx == len(canvas.pages) - 1 else page_bottom_limit
        group_h = max(24.0, group_end_y - group_start_y)

        # Job Type label at top-left of grouped block
        jy = group_start_y + 7.0
        for jtl in job_type_lines[:4]:
            canvas.text(col_job_x, jy, jtl, size=8.5, rgb=_SLATE_MUTED)
            jy += 11.5

        # Vertically centered bundled lump-sum amount in the right column
        amt_center_y = group_start_y + max(7.0, (group_h - 14.0) / 2.0)
        canvas.text(
            col_ps_amt_r,
            amt_center_y,
            _fmt_kes(summary["subtotal"]),
            size=9.5,
            bold=True,
            rgb=_TEXT_DARK,
            align="right",
        )
        canvas._ops = saved_ops

        # Bottom divider line across the full table
        canvas.line(MARGIN_L, y, PAGE_W - MARGIN_R, y, _BORDER, line_width=0.6)

        # --- Right-aligned Compact Totals Box (Subtotal / Tax / Discount / Total Quote) ---
        totals_w = 294.0
        totals_x = PAGE_W - MARGIN_R - totals_w
        tax_label = f"Tax (VAT {summary['vat_rate_pct']:g}%)" if summary["vat_rate_pct"] > 0 else "Tax"
        discount_val_str = f"-{_fmt_kes(summary['discount_kes'])}" if summary["discount_kes"] > 0 else _fmt_kes(0.0)
        ps_summary_lines = [
            ("Subtotal", _fmt_kes(summary["subtotal"])),
            (tax_label, _fmt_kes(summary["vat_amount"])),
            ("Discount", discount_val_str),
        ]
        box_body_h = len(ps_summary_lines) * 20.0 + 14.0
        total_bar_h = 32.0
        if y + box_body_h + total_bar_h + 16.0 > PAGE_H - 46.0:
            canvas.new_page()
            y = draw_header_banner(continued=True)

        y += 8.0
        canvas.fill_rect(totals_x, y, totals_w, box_body_h, _BG_LIGHT)
        canvas.stroke_rect(totals_x, y, totals_w, box_body_h + total_bar_h, _BORDER, line_width=0.75)

        sy = y + 10.0
        for label, val in ps_summary_lines:
            canvas.text(totals_x + 14, sy, label, size=9.5, bold=(label == "Subtotal"), rgb=_SLATE_DARK)
            canvas.text(totals_x + totals_w - 14, sy, val, size=9.5, bold=(label == "Subtotal"), rgb=_TEXT_DARK, align="right")
            sy += 20.0

        bar_y = y + box_body_h
        canvas.fill_rect(totals_x, bar_y, totals_w, total_bar_h, _NAVY)
        canvas.text(totals_x + 14, bar_y + 10, "TOTAL QUOTE (KES)", size=10.0, bold=True, rgb=_CYAN)
        canvas.text(
            totals_x + totals_w - 14,
            bar_y + 9.5,
            _fmt_kes(summary["grand_total"]),
            size=11.0,
            bold=True,
            rgb=_WHITE,
            align="right",
        )
        y = bar_y + total_bar_h + 18.0

        # --- Client Approval Strip (4 columns including LPO number) ---
        y = draw_approval_strip(y) + 20.0

        # --- Full-Width Quotation Notes & Terms (below Client Approval) ---
        default_terms = [
            f"1. Quotation valid for {req.valid_days} days (until {valid_str}).",
            "2. On-site labor is billed per actual verified technical hours.",
            "3. Replacement components carry standard manufacturer warranty.",
            "4. Work commences upon client approval / LPO confirmation.",
        ]
        notes_needed_h = 74.0 + (26.0 if req.notes.strip() else 0.0)
        if y + notes_needed_h > PAGE_H - 46.0:
            canvas.new_page()
            y = draw_header_banner(continued=True) + 8.0

        canvas.text(MARGIN_L, y, "QUOTATION NOTES & TERMS", size=9.5, bold=True, rgb=_BLACK)
        y += 15.0
        if req.notes.strip():
            for nl in _wrap_text(req.notes.strip(), CONTENT_W, 8.5)[:6]:
                canvas.text(MARGIN_L, y, nl, size=8.5, rgb=_TEXT_DARK)
                y += 12.0
            y += 4.0
        for term in default_terms:
            for tl in _wrap_text(term, CONTENT_W, 8.5):
                canvas.text(MARGIN_L, y, tl, size=8.5, rgb=_TEXT_DARK)
                y += 12.5

        y += 12.0
        # --- Bank Details & LIPA NA M-PESA ---
        y = draw_payment_details_block(y)

    else:
        # =====================================================================
        # STANDARD ITEMIZED MODE: Full 5-Column Breakdown
        # =====================================================================
        col_cat_x = MARGIN_L + 8
        col_desc_x = MARGIN_L + 104
        col_desc_w = 198.0
        col_qty_r = MARGIN_L + 356
        col_rate_r = MARGIN_L + 432
        col_amt_r = MARGIN_L + CONTENT_W - 8

        def draw_table_header(hy: float) -> float:
            row_h = 24.0
            canvas.fill_rect(MARGIN_L, hy, CONTENT_W, row_h, _SLATE_DARK)
            canvas.text(col_cat_x, hy + 7, "CATEGORY", size=8.5, bold=True, rgb=_WHITE)
            canvas.text(col_desc_x, hy + 7, "DESCRIPTION", size=8.5, bold=True, rgb=_WHITE)
            canvas.text(col_qty_r, hy + 7, "QTY / HRS", size=8.5, bold=True, rgb=_WHITE, align="right")
            canvas.text(col_rate_r, hy + 7, "UNIT RATE", size=8.5, bold=True, rgb=_WHITE, align="right")
            canvas.text(col_amt_r, hy + 7, "AMOUNT (KES)", size=8.5, bold=True, rgb=_WHITE, align="right")
            return hy + row_h

        y = draw_table_header(y)

        for idx, row in enumerate(table_rows):
            desc_lines = _wrap_text(row["description"], col_desc_w, 9.0)
            row_h = max(24.0, 10.0 + len(desc_lines) * 12.0)

            if y + row_h > page_bottom_limit:
                canvas.new_page()
                y = draw_header_banner(continued=True)
                y = draw_table_header(y)

            if idx % 2 == 1:
                canvas.fill_rect(MARGIN_L, y, CONTENT_W, row_h, _BG_LIGHT)

            canvas.text(col_cat_x, y + 7, row["category"], size=8.5, bold=True, rgb=_SLATE_DARK)
            dy = y + 7
            for dl in desc_lines:
                canvas.text(col_desc_x, dy, dl, size=9.0, rgb=_TEXT_DARK)
                dy += 12.0
            canvas.text(col_qty_r, y + 7, row["qty"], size=8.5, rgb=_TEXT_DARK, align="right")
            canvas.text(col_rate_r, y + 7, row["rate"], size=8.5, rgb=_TEXT_DARK, align="right")
            canvas.text(col_amt_r, y + 7, row["amount"], size=9.0, bold=True, rgb=_TEXT_DARK, align="right")

            y += row_h
            canvas.line(MARGIN_L, y, PAGE_W - MARGIN_R, y, _BORDER, line_width=0.5)

        summary_needed_h = 215.0 + (20.0 if summary["vat_rate_pct"] > 0 else 0.0) + (20.0 if summary["discount_kes"] > 0 else 0.0)
        if y + summary_needed_h > PAGE_H - 50.0:
            canvas.new_page()
            y = draw_header_banner(continued=True)

        y += 16.0

        totals_w = 240.0
        totals_x = PAGE_W - MARGIN_R - totals_w
        notes_w = CONTENT_W - totals_w - 18.0

        ny = y
        canvas.text(MARGIN_L, ny, "QUOTATION NOTES & TERMS", size=9.0, bold=True, rgb=_SLATE_DARK)
        ny += 14.0
        default_terms = [
            f"1. Quotation valid for {req.valid_days} days (until {valid_str}).",
            "2. On-site labor is billed per actual verified technical hours.",
            "3. Replacement components carry standard manufacturer warranty.",
            "4. Work commences upon client approval / LPO confirmation.",
        ]
        if req.notes.strip():
            note_lines = _wrap_text(req.notes.strip(), notes_w, 8.5)
            for nl in note_lines[:6]:
                canvas.text(MARGIN_L, ny, nl, size=8.5, rgb=_TEXT_DARK)
                ny += 11.5
            ny += 4.0
        for term in default_terms:
            for tl in _wrap_text(term, notes_w, 8.0):
                canvas.text(MARGIN_L, ny, tl, size=8.0, rgb=_SLATE_MUTED)
                ny += 11.0

        summary_lines: list[tuple[str, str]] = [
            ("On-Site Labor", _fmt_kes(summary["labor_total"])),
            ("Billed Transport", _fmt_kes(summary["transport_total"])),
            ("Replacement Components", _fmt_kes(summary["components_total"])),
        ]
        if summary["work_items_total"] > 0:
            summary_lines.append(("Service / Work Items", _fmt_kes(summary["work_items_total"])))
        summary_lines.append(("Subtotal", _fmt_kes(summary["subtotal"])))
        if summary["discount_kes"] > 0:
            summary_lines.append(("Discount", f"-{_fmt_kes(summary['discount_kes'])}"))
        if summary["vat_rate_pct"] > 0:
            summary_lines.append((f"VAT ({summary['vat_rate_pct']:g}%)", _fmt_kes(summary["vat_amount"])))

        box_body_h = len(summary_lines) * 18.0 + 14.0
        total_bar_h = 30.0
        canvas.fill_rect(totals_x, y, totals_w, box_body_h, _BG_LIGHT)
        canvas.stroke_rect(totals_x, y, totals_w, box_body_h + total_bar_h, _BORDER, line_width=0.75)

        sy = y + 9.0
        for label, val in summary_lines:
            is_sub = label == "Subtotal"
            if is_sub:
                canvas.line(totals_x + 10, sy - 3, totals_x + totals_w - 10, sy - 3, _BORDER, line_width=0.6)
                sy += 2.0
            canvas.text(totals_x + 12, sy, label, size=9.0, bold=is_sub, rgb=_SLATE_DARK)
            canvas.text(totals_x + totals_w - 12, sy, val, size=9.0, bold=is_sub, rgb=_TEXT_DARK, align="right")
            sy += 18.0

        bar_y = y + box_body_h
        canvas.fill_rect(totals_x, bar_y, totals_w, total_bar_h, _NAVY)
        canvas.text(totals_x + 12, bar_y + 9, "TOTAL QUOTE (KES)", size=10.0, bold=True, rgb=_CYAN)
        canvas.text(
            totals_x + totals_w - 12,
            bar_y + 8.5,
            _fmt_kes(summary["grand_total"]),
            size=11.0,
            bold=True,
            rgb=_WHITE,
            align="right",
        )

        y = max(ny, bar_y + total_bar_h) + 20.0
        y = draw_approval_strip(y) + 16.0
        y = draw_payment_details_block(y)

    # --- Page Footers on every page ---
    total_pages = len(canvas.pages)
    for page_idx in range(total_pages):
        canvas._ops = canvas.pages[page_idx]
        footer_y = PAGE_H - 30.0
        canvas.line(MARGIN_L, footer_y - 6, PAGE_W - MARGIN_R, footer_y - 6, _BORDER, line_width=0.5)
        canvas.text(
            MARGIN_L,
            footer_y,
            f"Prepared by {req.prepared_by} | Customer: {customer_display} | Asset: {asset_display}",
            size=7.5,
            rgb=_SLATE_MUTED,
        )
        canvas.text(
            PAGE_W - MARGIN_R,
            footer_y,
            f"Page {page_idx + 1} of {total_pages}",
            size=7.5,
            bold=True,
            rgb=_SLATE_MUTED,
            align="right",
        )

    return canvas.build_bytes(), summary
