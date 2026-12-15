"""Technician & Site Handover Delivery Note PDF generator — zero pricing, zero external dependencies.

Per Purveyor company policy, technicians and site recipients must NOT see internal
company pricing, unit rates, or KES billing totals on Delivery Notes. This generator
produces a clean multi-page A4 PDF 1.4 Delivery Note containing:
- Customer Name, Site / Location, and Asset Name prominently displayed
- Dispatch metadata (Delivery Note No, Job Card Ref, Assigned Technician / Driver,
  Dispatched By, Vehicle Reg, Site Recipient)
- Itemized Components & Parts table (Item Code, Description, Qty, UOM, Serial/Condition)
  with ZERO currency/price columns or amounts
- Optional Planned Work / Installation Scope (descriptions & quantities only, zero pricing)
- Dual handover sign-off blocks (Purveyor Technician/Store & Client/Site Receiver)
"""

from __future__ import annotations

from datetime import datetime, timezone
import re
from typing import Any, Optional

from pydantic import BaseModel, Field, model_validator

from .quote_pdf import (
    CONTENT_W,
    MARGIN_L,
    MARGIN_R,
    PAGE_H,
    PAGE_W,
    _BG_LIGHT,
    _BORDER,
    _CYAN,
    _CYAN_LIGHT,
    _NAVY,
    _PdfCanvas,
    _SLATE_DARK,
    _SLATE_MUTED,
    _TEXT_DARK,
    _WHITE,
    _fmt_qty,
    _wrap_text,
)


class DeliveryNoteItemPayload(BaseModel):
    item_code: str = ""
    item_name: str = Field(..., min_length=1)
    uom: str = Field(default="Nos", min_length=1)
    qty: float = Field(default=1.0, gt=0.0)
    serial_or_batch: str = ""
    condition_note: str = ""


class DeliveryNoteWorkScopePayload(BaseModel):
    description: str = Field(..., min_length=1)
    qty: float = Field(default=1.0, gt=0.0)
    uom: str = Field(default="Job")


class JobCardDeliveryNotePdfRequest(BaseModel):
    delivery_note_number: Optional[str] = None
    job_card_id: Optional[str] = None
    job_card_no: Optional[str] = None
    customer_name: str = Field(default="", max_length=200)
    client_name: Optional[str] = Field(default=None, max_length=200)
    erpnext_customer_id: Optional[str] = None
    asset_id: Optional[str] = None
    asset_name: str = Field(default="", max_length=200)
    site_name: Optional[str] = None
    site_location: Optional[str] = None
    job_type: str = Field(default="Equipment & Parts Delivery")
    dispatched_by: str = Field(default="Purveyor Store / Dispatch")
    delivered_by: str = Field(default="")
    vehicle_reg: str = Field(default="")
    recipient_name: str = Field(default="")
    items: list[DeliveryNoteItemPayload] = Field(default_factory=list)
    work_scope_items: list[DeliveryNoteWorkScopePayload] = Field(default_factory=list)
    notes: str = ""

    @model_validator(mode="after")
    def _normalize_names(self) -> "JobCardDeliveryNotePdfRequest":
        if not self.customer_name.strip() and self.client_name and self.client_name.strip():
            self.customer_name = self.client_name.strip()
        else:
            self.customer_name = self.customer_name.strip()
        self.asset_name = self.asset_name.strip()
        return self


def build_delivery_note_request_from_job_card(
    job_card: dict[str, Any],
    technician_names: Optional[list[str]] = None,
) -> JobCardDeliveryNotePdfRequest:
    """Build a strictly zero-pricing Delivery Note request from a persisted Job Card."""
    items: list[DeliveryNoteItemPayload] = []
    seen_keys: set[tuple[str, str]] = set()

    # 1. Include parts staged in part_order_summary (pre-departure baseline + approved additional)
    part_order_summary = job_card.get("part_order_summary") or {}
    for po in part_order_summary.get("items") or []:
        if not isinstance(po, dict):
            continue
        approval = str(po.get("approval_status") or "NOT_REQUIRED").upper()
        if approval == "REJECTED":
            continue
        code = str(po.get("erpnext_item_code") or "").strip()
        name = str(po.get("item_name") or "Replacement Component").strip()
        qty = max(0.01, float(po.get("qty") or 1.0))
        uom = str(po.get("uom") or "Nos").strip() or "Nos"
        origin = str(po.get("origin_type") or "").upper()
        note = "Additional Approved" if origin == "ADDITIONAL_REQUESTED" else "Pre-Departure Kit"
        items.append(
            DeliveryNoteItemPayload(
                item_code=code,
                item_name=name,
                uom=uom,
                qty=qty,
                condition_note=note,
            )
        )
        seen_keys.add((code.lower(), name.lower()))

    # 2. Include parts_used on the Job Card (stripping all prices/rates/totals)
    for part in job_card.get("parts_used") or []:
        if not isinstance(part, dict):
            continue
        code = str(part.get("erpnext_item_code") or "").strip()
        name = str(part.get("item_name") or "Replacement Component").strip()
        if (code.lower(), name.lower()) in seen_keys:
            continue
        qty = max(0.01, float(part.get("qty") or 1.0))
        uom = str(part.get("uom") or "Nos").strip() or "Nos"
        coverage = str(part.get("coverage_reason") or "").strip()
        cond_note = f"{coverage} Supply" if coverage and coverage.lower() != "billable" else "New / Sealed"
        items.append(
            DeliveryNoteItemPayload(
                item_code=code,
                item_name=name,
                uom=uom,
                qty=qty,
                condition_note=cond_note,
            )
        )
        seen_keys.add((code.lower(), name.lower()))

    # 3. Optional planned work scope (descriptions & qty ONLY — zero pricing)
    work_scope: list[DeliveryNoteWorkScopePayload] = []
    seen_work: set[str] = set()
    wd_summary = job_card.get("work_done_summary") or {}
    for w in wd_summary.get("work_done_items") or []:
        if not isinstance(w, dict):
            continue
        if str(w.get("approval_status") or "").upper() == "REJECTED":
            continue
        title = str(w.get("title") or w.get("description") or "").strip()
        if not title or title.lower() in seen_work:
            continue
        work_scope.append(
            DeliveryNoteWorkScopePayload(
                description=title,
                qty=max(0.01, float(w.get("qty") or 1.0)),
                uom=str(w.get("uom") or "Job").strip() or "Job",
            )
        )
        seen_work.add(title.lower())

    for w in job_card.get("work_done_items") or []:
        if not isinstance(w, dict):
            continue
        desc = str(w.get("description") or w.get("title") or "").strip()
        if not desc or desc.lower() in seen_work:
            continue
        work_scope.append(
            DeliveryNoteWorkScopePayload(
                description=desc,
                qty=max(0.01, float(w.get("qty") or 1.0)),
                uom=str(w.get("uom") or "Job").strip() or "Job",
            )
        )
        seen_work.add(desc.lower())

    asset_id = str(job_card.get("asset_id") or "").strip() or None
    asset_name = str(job_card.get("asset_name") or "").strip() or (asset_id or "Standalone Field Equipment")

    assigned_list = technician_names or [
        str(t).strip()
        for t in (job_card.get("assigned_technicians") or [])
        if str(t).strip()
    ]
    if not assigned_list and job_card.get("assigned_technician"):
        assigned_list = [str(job_card["assigned_technician"]).strip()]
    delivered_by = ", ".join(assigned_list)

    return JobCardDeliveryNotePdfRequest(
        job_card_id=str(job_card.get("id") or ""),
        job_card_no=str(job_card.get("job_card_no") or ""),
        customer_name=str(job_card.get("client_name") or "Valued Client"),
        erpnext_customer_id=str(job_card.get("erpnext_customer_id") or "") or None,
        asset_id=asset_id,
        asset_name=asset_name,
        site_name=str(job_card.get("site_name") or "") or None,
        site_location=str(job_card.get("site_location") or "") or None,
        job_type=str(job_card.get("job_type") or "Equipment & Parts Delivery"),
        delivered_by=delivered_by,
        items=items,
        work_scope_items=work_scope,
    )


def build_delivery_note_filename(req: JobCardDeliveryNotePdfRequest, delivery_note_number: str) -> str:
    def _slug(val: str, fallback: str) -> str:
        cleaned = re.sub(r"[^A-Za-z0-9]+", "-", (val or "").strip()).strip("-")
        return (cleaned[:32] or fallback)

    dn_part = _slug(delivery_note_number, "DeliveryNote")
    c_part = _slug(req.customer_name, "Client")
    a_part = _slug(req.asset_name or req.asset_id or "", "Asset")
    return f"{dn_part}_{c_part}_{a_part}.pdf"


def render_job_card_delivery_note_pdf(
    req: JobCardDeliveryNotePdfRequest,
    now: Optional[datetime] = None,
) -> tuple[bytes, dict[str, Any]]:
    """Render a strictly non-priced Technician & Site Delivery Note PDF."""
    issued_at = now or datetime.now(timezone.utc)
    issued_str = issued_at.strftime("%d %b %Y")

    dn_number = (req.delivery_note_number or "").strip()
    if not dn_number:
        ref = (req.job_card_no or "DISPATCH").strip().replace(" ", "-")
        dn_number = f"DN-{ref}-{issued_at.strftime('%Y%m%d')}"

    customer_display = req.customer_name.strip() or "Valued Client"
    asset_display = req.asset_name.strip() or (req.asset_id.strip() if req.asset_id else "General Field Equipment")
    delivered_by_display = req.delivered_by.strip() or "Assigned Field Technician"
    dispatched_by_display = req.dispatched_by.strip() or "Purveyor Store / Dispatch"

    item_rows = [
        {
            "item_code": item.item_code.strip(),
            "item_name": item.item_name.strip(),
            "uom": item.uom.strip() or "Nos",
            "qty": item.qty,
            "serial_or_batch": item.serial_or_batch.strip(),
            "condition_note": item.condition_note.strip(),
        }
        for item in req.items
    ]
    total_qty = round(sum(row["qty"] for row in item_rows), 2)

    scope_rows = [
        {
            "description": s.description.strip(),
            "qty": s.qty,
            "uom": s.uom.strip() or "Job",
        }
        for s in req.work_scope_items
    ]

    summary = {
        "delivery_note_number": dn_number,
        "issued_at": issued_at,
        "item_count": len(item_rows),
        "total_quantity": total_qty,
        "work_scope_count": len(scope_rows),
        "pricing_redacted": True,
    }

    canvas = _PdfCanvas()

    # Column layout for non-priced Delivery Note items table (CONTENT_W = 511)
    col_num_x = MARGIN_L + 8
    col_code_x = MARGIN_L + 30
    col_desc_x = MARGIN_L + 114
    col_desc_w = 210.0
    col_qty_r = MARGIN_L + 362
    col_uom_x = MARGIN_L + 372
    col_cond_x = MARGIN_L + 416
    col_cond_w = (MARGIN_L + CONTENT_W - 8) - col_cond_x

    def draw_header_banner(continued: bool = False) -> float:
        banner_h = 84.0 if not continued else 48.0
        canvas.fill_rect(0, 0, PAGE_W, banner_h, _NAVY)
        canvas.fill_rect(0, banner_h, PAGE_W, 3.5, _CYAN)

        if not continued:
            canvas.text(MARGIN_L, 20, "PURVEYOR OPERATIONS", size=17, bold=True, rgb=_WHITE)
            canvas.text(
                MARGIN_L,
                42,
                "Water Treatment, RO Plants & Field Service Dispatch",
                size=9,
                bold=False,
                rgb=(0.78, 0.85, 0.92),
            )
            canvas.text(
                MARGIN_L,
                56,
                "TECHNICIAN & SITE HANDOVER COPY - NO PRICING DISPLAYED",
                size=8.2,
                bold=True,
                rgb=(0.58, 0.88, 0.95),
            )

            canvas.text(PAGE_W - MARGIN_R, 18, "DELIVERY NOTE", size=15, bold=True, rgb=_CYAN, align="right")
            canvas.text(
                PAGE_W - MARGIN_R,
                38,
                f"Delivery Note No: {dn_number}",
                size=9,
                bold=True,
                rgb=_WHITE,
                align="right",
            )
            meta_right = f"Dispatch Date: {issued_str}"
            if req.job_card_no and req.job_card_no.strip():
                meta_right += f"  |  Job: {req.job_card_no.strip()}"
            canvas.text(
                PAGE_W - MARGIN_R,
                52,
                meta_right,
                size=8.5,
                bold=False,
                rgb=(0.78, 0.85, 0.92),
                align="right",
            )
        else:
            canvas.text(
                MARGIN_L,
                16,
                "PURVEYOR OPERATIONS - DELIVERY NOTE (CONT.)",
                size=12,
                bold=True,
                rgb=_WHITE,
            )
            canvas.text(
                PAGE_W - MARGIN_R,
                18,
                f"Delivery Note No: {dn_number}",
                size=9,
                bold=True,
                rgb=_CYAN,
                align="right",
            )
        return banner_h + 18.0

    def draw_items_table_header(y: float) -> float:
        row_h = 24.0
        canvas.fill_rect(MARGIN_L, y, CONTENT_W, row_h, _SLATE_DARK)
        canvas.text(col_num_x, y + 7, "#", size=8.5, bold=True, rgb=_WHITE)
        canvas.text(col_code_x, y + 7, "ITEM CODE", size=8.5, bold=True, rgb=_WHITE)
        canvas.text(col_desc_x, y + 7, "ITEM / COMPONENT DESCRIPTION", size=8.5, bold=True, rgb=_WHITE)
        canvas.text(col_qty_r, y + 7, "QTY", size=8.5, bold=True, rgb=_WHITE, align="right")
        canvas.text(col_uom_x, y + 7, "UOM", size=8.5, bold=True, rgb=_WHITE)
        canvas.text(col_cond_x, y + 7, "SERIAL / CHECK", size=8.5, bold=True, rgb=_WHITE)
        return y + row_h

    # --- Page 1 Header ---
    y = draw_header_banner(continued=False)

    # --- Client / Delivery Destination & Asset / Dispatch Metadata Cards ---
    card_h = 104.0
    half_w = (CONTENT_W - 12.0) / 2.0
    right_x = MARGIN_L + half_w + 12.0

    # Left card: Deliver To
    canvas.fill_rect(MARGIN_L, y, half_w, card_h, _BG_LIGHT)
    canvas.stroke_rect(MARGIN_L, y, half_w, card_h, _BORDER, line_width=0.75)
    canvas.fill_rect(MARGIN_L, y, 3.5, card_h, _CYAN)
    canvas.text(MARGIN_L + 12, y + 10, "DELIVER TO (CLIENT & SITE)", size=8, bold=True, rgb=_SLATE_MUTED)
    cy = y + 24
    for cl in _wrap_text(customer_display, half_w - 22, 11.5, bold=True)[:2]:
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
    if req.recipient_name.strip():
        canvas.text(
            MARGIN_L + 12,
            cy + 3,
            f"Attention: {req.recipient_name.strip()}",
            size=8.5,
            bold=True,
            rgb=_SLATE_DARK,
        )
    if req.erpnext_customer_id and req.erpnext_customer_id.strip():
        canvas.text(
            MARGIN_L + 12,
            y + card_h - 14,
            f"Customer Ref: {req.erpnext_customer_id.strip()}",
            size=8,
            rgb=_SLATE_MUTED,
        )

    # Right card: Asset & Dispatch
    canvas.fill_rect(right_x, y, half_w, card_h, _BG_LIGHT)
    canvas.stroke_rect(right_x, y, half_w, card_h, _BORDER, line_width=0.75)
    canvas.fill_rect(right_x, y, 3.5, card_h, _NAVY)
    canvas.text(right_x + 12, y + 10, "ASSET & DISPATCH DETAILS", size=8, bold=True, rgb=_SLATE_MUTED)
    ay = y + 24
    for al in _wrap_text(asset_display, half_w - 22, 11.5, bold=True)[:2]:
        canvas.text(right_x + 12, ay, al, size=11.5, bold=True, rgb=_TEXT_DARK)
        ay += 14
    meta_lines: list[str] = []
    if req.asset_id and req.asset_id.strip() and req.asset_id.strip() != asset_display:
        meta_lines.append(f"Asset ID: {req.asset_id.strip()}")
    if req.job_card_no and req.job_card_no.strip():
        meta_lines.append(f"Job Card: {req.job_card_no.strip()} ({req.job_type.strip() or 'Service'})")
    else:
        meta_lines.append(f"Purpose: {req.job_type.strip() or 'Equipment & Parts Delivery'}")
    meta_lines.append(f"Delivered By: {delivered_by_display}")
    if req.vehicle_reg.strip():
        meta_lines.append(f"Vehicle Reg: {req.vehicle_reg.strip()}")
    for ml in meta_lines[:4]:
        for wrapped in _wrap_text(ml, half_w - 22, 8.2)[:1]:
            canvas.text(right_x + 12, ay + 1, wrapped, size=8.2, rgb=_SLATE_MUTED)
            ay += 11

    y += card_h + 18.0

    # --- Items & Components Section ---
    canvas.text(MARGIN_L, y, "ITEMS & COMPONENTS DISPATCHED (QUANTITIES ONLY)", size=10.5, bold=True, rgb=_TEXT_DARK)
    y += 16.0
    y = draw_items_table_header(y)

    page_bottom_limit = PAGE_H - 90.0

    if not item_rows:
        empty_h = 30.0
        canvas.fill_rect(MARGIN_L, y, CONTENT_W, empty_h, _BG_LIGHT)
        canvas.text(
            MARGIN_L + 12,
            y + 10,
            "No physical parts or components listed on this delivery note.",
            size=9.0,
            rgb=_SLATE_MUTED,
        )
        y += empty_h
        canvas.line(MARGIN_L, y, PAGE_W - MARGIN_R, y, _BORDER, line_width=0.5)
    else:
        for idx, row in enumerate(item_rows):
            desc_lines = _wrap_text(row["item_name"], col_desc_w, 9.0)
            cond_parts = [p for p in [row["serial_or_batch"], row["condition_note"]] if p]
            cond_text = " | ".join(cond_parts) if cond_parts else "[ ] Verified"
            cond_lines = _wrap_text(cond_text, col_cond_w, 8.0)

            max_lines = max(len(desc_lines), len(cond_lines))
            row_h = max(24.0, 10.0 + max_lines * 11.5)

            if y + row_h > page_bottom_limit:
                canvas.new_page()
                y = draw_header_banner(continued=True)
                y = draw_items_table_header(y)

            if idx % 2 == 1:
                canvas.fill_rect(MARGIN_L, y, CONTENT_W, row_h, _BG_LIGHT)

            canvas.text(col_num_x, y + 7, str(idx + 1), size=8.5, bold=True, rgb=_SLATE_MUTED)
            code_display = row["item_code"] or "-"
            canvas.text(col_code_x, y + 7, code_display[:15], size=8.5, bold=True, rgb=_SLATE_DARK)

            dy = y + 7
            for dl in desc_lines:
                canvas.text(col_desc_x, dy, dl, size=9.0, rgb=_TEXT_DARK)
                dy += 11.5

            canvas.text(col_qty_r, y + 7, _fmt_qty(row["qty"]), size=9.0, bold=True, rgb=_TEXT_DARK, align="right")
            canvas.text(col_uom_x, y + 7, row["uom"][:8], size=8.5, rgb=_TEXT_DARK)

            cy_line = y + 7
            for cl in cond_lines:
                canvas.text(col_cond_x, cy_line, cl, size=8.0, rgb=_SLATE_MUTED)
                cy_line += 11.0

            y += row_h
            canvas.line(MARGIN_L, y, PAGE_W - MARGIN_R, y, _BORDER, line_width=0.5)

    # Quantity Summary Bar (strictly counts, zero pricing)
    bar_h = 26.0
    if y + bar_h > page_bottom_limit:
        canvas.new_page()
        y = draw_header_banner(continued=True)
    canvas.fill_rect(MARGIN_L, y, CONTENT_W, bar_h, _NAVY)
    canvas.text(
        MARGIN_L + 12,
        y + 8,
        f"DISPATCH SUMMARY: {len(item_rows)} Line Item(s)",
        size=9.0,
        bold=True,
        rgb=_CYAN,
    )
    canvas.text(
        PAGE_W - MARGIN_R - 12,
        y + 8,
        f"Total Units Dispatched: {_fmt_qty(total_qty)}",
        size=9.5,
        bold=True,
        rgb=_WHITE,
        align="right",
    )
    y += bar_h + 16.0

    # --- Optional Planned Work / Installation Scope (No Pricing) ---
    if scope_rows:
        needed = 38.0 + min(len(scope_rows), 4) * 18.0
        if y + needed > PAGE_H - 60.0:
            canvas.new_page()
            y = draw_header_banner(continued=True)

        canvas.text(MARGIN_L, y, "PLANNED WORK / INSTALLATION SCOPE (FOR TECHNICIAN REFERENCE)", size=9.5, bold=True, rgb=_TEXT_DARK)
        y += 14.0
        for idx, srow in enumerate(scope_rows):
            s_lines = _wrap_text(f"{idx + 1}. {srow['description']}", CONTENT_W - 85.0, 8.5)
            sh = max(18.0, 6.0 + len(s_lines) * 11.0)
            if y + sh > page_bottom_limit:
                canvas.new_page()
                y = draw_header_banner(continued=True)
            if idx % 2 == 0:
                canvas.fill_rect(MARGIN_L, y, CONTENT_W, sh, _BG_LIGHT)
            sy = y + 4.5
            for sl in s_lines:
                canvas.text(MARGIN_L + 8, sy, sl, size=8.5, rgb=_TEXT_DARK)
                sy += 11.0
            canvas.text(
                PAGE_W - MARGIN_R - 8,
                y + 4.5,
                f"Qty: {_fmt_qty(srow['qty'])} {srow['uom']}",
                size=8.2,
                bold=True,
                rgb=_SLATE_DARK,
                align="right",
            )
            y += sh
            canvas.line(MARGIN_L, y, PAGE_W - MARGIN_R, y, _BORDER, line_width=0.4)
        y += 14.0

    # --- Handover Notes & Policy Notice ---
    notes_needed_h = 225.0
    if y + notes_needed_h > PAGE_H - 46.0:
        canvas.new_page()
        y = draw_header_banner(continued=True)

    canvas.text(MARGIN_L, y, "DELIVERY NOTES & HANDOVER CONDITIONS", size=9.0, bold=True, rgb=_SLATE_DARK)
    y += 14.0
    if req.notes.strip():
        for nl in _wrap_text(req.notes.strip(), CONTENT_W, 8.5)[:6]:
            canvas.text(MARGIN_L, y, nl, size=8.5, rgb=_TEXT_DARK)
            y += 11.5
        y += 4.0

    policy_terms = [
        "1. Please inspect all delivered components, quantities, and packaging seals upon arrival.",
        "2. Per Purveyor company policy, commercial pricing is omitted from technician Delivery Notes; official billing is issued separately.",
        "3. Any shortage, transit damage, or discrepancy must be noted on this Delivery Note before signing.",
    ]
    for term in policy_terms:
        for tl in _wrap_text(term, CONTENT_W, 8.0):
            canvas.text(MARGIN_L, y, tl, size=8.0, rgb=_SLATE_MUTED)
            y += 11.0

    y += 14.0

    # --- Dual Sign-Off Blocks (Purveyor Dispatch/Tech & Client Receiver) ---
    sig_box_h = 74.0
    if y + sig_box_h * 2 + 12 > PAGE_H - 44.0:
        canvas.new_page()
        y = draw_header_banner(continued=True) + 8.0

    # Block 1: Purveyor Store / Technician Dispatch
    canvas.fill_rect(MARGIN_L, y, CONTENT_W, sig_box_h, _BG_LIGHT)
    canvas.stroke_rect(MARGIN_L, y, CONTENT_W, sig_box_h, _BORDER, line_width=0.75)
    canvas.text(
        MARGIN_L + 12,
        y + 8,
        f"DISPATCHED & DELIVERED BY (PURVEYOR) - Store: {dispatched_by_display}",
        size=8.3,
        bold=True,
        rgb=_NAVY,
    )
    canvas.text(
        MARGIN_L + 12,
        y + 22,
        f"Technician / Driver: {delivered_by_display}",
        size=8.2,
        rgb=_SLATE_DARK,
    )
    col_w = (CONTENT_W - 44.0) / 3.0
    line_y = y + 52.0
    for idx, sig_label in enumerate(["Dispatched By (Store / Ops)", "Technician / Driver Signature", "Date & Time"]):
        sx = MARGIN_L + 12.0 + idx * (col_w + 10.0)
        canvas.line(sx, line_y, sx + col_w, line_y, _SLATE_MUTED, line_width=0.7)
        canvas.text(sx, line_y + 5, sig_label, size=7.5, rgb=_SLATE_MUTED)

    y += sig_box_h + 10.0

    # Block 2: Client / Site Acceptance
    canvas.fill_rect(MARGIN_L, y, CONTENT_W, sig_box_h, _CYAN_LIGHT)
    canvas.stroke_rect(MARGIN_L, y, CONTENT_W, sig_box_h, _BORDER, line_width=0.75)
    canvas.text(
        MARGIN_L + 12,
        y + 8,
        f"RECEIVED IN GOOD ORDER BY - {customer_display.upper()}",
        size=8.3,
        bold=True,
        rgb=_NAVY,
    )
    receiver_hint = f"Expected Recipient: {req.recipient_name.strip()}" if req.recipient_name.strip() else "Site Representative / Storekeeper Confirmation"
    canvas.text(MARGIN_L + 12, y + 22, receiver_hint, size=8.0, rgb=_SLATE_DARK)
    line_y2 = y + 52.0
    for idx, sig_label in enumerate(["Receiver Name & Title", "Client Signature / Stamp", "Date & Time"]):
        sx = MARGIN_L + 12.0 + idx * (col_w + 10.0)
        canvas.line(sx, line_y2, sx + col_w, line_y2, _SLATE_MUTED, line_width=0.7)
        canvas.text(sx, line_y2 + 5, sig_label, size=7.5, rgb=_SLATE_MUTED)

    # --- Page Footers ---
    total_pages = len(canvas.pages)
    for page_idx in range(total_pages):
        canvas._ops = canvas.pages[page_idx]
        footer_y = PAGE_H - 30.0
        canvas.line(MARGIN_L, footer_y - 6, PAGE_W - MARGIN_R, footer_y - 6, _BORDER, line_width=0.5)
        canvas.text(
            MARGIN_L,
            footer_y,
            f"Purveyor Delivery Note {dn_number} | Client: {customer_display} | Asset: {asset_display} | Non-Priced Copy",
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
