"""1000 LPH RO Preventive Maintenance Report Generator (Excel .xlsx & Landscape A4 PDF 1.4).

Zero external dependencies. Mirrors the exact 3-sheet layout of `RO_1000LPH_Preventive_Maintenance.xlsx`:
1. `Preventive maintenance` — PM-01..PM-18 with live Excel `Next due`, `COUNTIF` summary, and status coloring
2. `Shift readings` — AM/PM operator readings with live `Filter ΔP bar`, `Recovery %`, and `Rejection %` formulas
3. `Major service history` — Completed & Assessment pending condition-based interventions
"""

from __future__ import annotations

from datetime import date
import io
import re
from typing import Any, Optional
from xml.sax.saxutils import escape as xml_escape
import zipfile


EXCEL_EPOCH = date(1899, 12, 30)


def _excel_col_letter(col_index_1based: int) -> str:
    n = col_index_1based
    chars: list[str] = []
    while n > 0:
        n, rem = divmod(n - 1, 26)
        chars.append(chr(ord("A") + rem))
    return "".join(reversed(chars))


def _cell_ref(col_1based: int, row_1based: int) -> str:
    return f"{_excel_col_letter(col_1based)}{row_1based}"


def _parse_iso_to_date(iso: Optional[str]) -> Optional[date]:
    if not iso:
        return None
    try:
        return date.fromisoformat(str(iso).strip()[:10])
    except Exception:
        return None


def _date_to_excel_serial(d: Optional[date]) -> Optional[int]:
    if d is None:
        return None
    return (d - EXCEL_EPOCH).days


def _format_display_date(iso: Optional[str]) -> str:
    d = _parse_iso_to_date(iso)
    if d is None:
        return ""
    return d.strftime("%d %b %Y")


def _format_frequency(freq: str) -> str:
    mapping = {
        "EVERY_SHIFT": "Every shift",
        "DAILY": "Daily",
        "DAILY_OR_AS_REQUIRED": "Daily / as required",
        "WEEKLY": "Weekly",
        "MONTHLY": "Monthly",
        "CONDITION_BASED": "Condition based",
    }
    return mapping.get(str(freq).upper(), str(freq))


def _format_responsible(resp: str) -> str:
    return "Technician" if str(resp).upper() == "TECHNICIAN" else "Operator"


def _format_pm_status(status: str) -> str:
    mapping = {
        "EACH_SHIFT": "Each shift",
        "SCHEDULED": "Scheduled",
        "OVERDUE": "Overdue",
        "REVIEW_REQUIRED": "Review required",
        "MONITOR": "Monitor",
    }
    return mapping.get(str(status).upper(), str(status))


def _format_service_type(svc: str) -> str:
    mapping = {
        "CARTRIDGE_REPLACEMENT": "Cartridge replacement",
        "MEMBRANE_CIP": "Membrane CIP",
        "RO_MEMBRANE_REPLACEMENT": "RO membrane replacement",
        "MEDIA_BACKWASH": "Media filter backwash",
        "CARBON_CHANGEOUT": "Activated carbon changeout",
        "RESIN_REGENERATION": "Softener resin service",
        "UV_LAMP_REPLACEMENT": "UV lamp replacement",
    }
    return mapping.get(str(svc).upper(), str(svc))


def _format_service_status(status: str) -> str:
    return "Completed" if str(status).upper() == "COMPLETED" else "Assessment pending"


def build_report_filename(snapshot: dict[str, Any], fmt: str = "xlsx") -> str:
    rated = int(round(float(snapshot.get("rated_capacity_lph", 1000.0))))
    asset_raw = str(snapshot.get("asset_id") or "RO-1000-001")
    asset_safe = re.sub(r"[^A-Za-z0-9_-]+", "_", asset_raw).strip("_") or "RO_1000"
    review_date = str(snapshot.get("review_date_iso") or date.today().isoformat())[:10]
    ext = "pdf" if fmt.lower() == "pdf" else "xlsx"
    return f"RO_{rated}LPH_Preventive_Maintenance_{asset_safe}_{review_date}.{ext}"


# ==============================================================================
# 1. OPENXML (.XLSX) WORKBOOK GENERATOR (ZERO EXTERNAL DEPENDENCIES)
# ==============================================================================

# Style index map in xl/styles.xml:
#  0: Default body (left, normal)
#  1: Navy Title Banner (white bold 14pt, #16364A fill)
#  2: Info Strip Banner (dark slate 9.5pt, #E8F4F5 fill)
#  3: Summary Label (bold 10pt, white fill, thin border)
#  4: Summary Date (dd mmm yyyy, right, white fill, thin border)
#  5: Summary Int (right, bold, white fill, thin border)
#  6: Teal Table Header (white bold 10pt, #0E7682 fill)
#  7: Body Even Text (left, wrap, #FFFFFF fill, subtle border)
#  8: Body Odd Text (left, wrap, #F4F8FA fill, subtle border)
#  9: Body Even Number (right, #FFFFFF fill, subtle border)
# 10: Body Odd Number (right, #F4F8FA fill, subtle border)
# 11: Body Even Date (dd mmm yyyy, right, #FFFFFF fill)
# 12: Body Odd Date (dd mmm yyyy, right, #F4F8FA fill)
# 13: Body Even 2-dec (0.00, right, #FFFFFF fill)
# 14: Body Odd 2-dec (0.00, right, #F4F8FA fill)
# 15: Body Even Pct (0.0%, right, #FFFFFF fill)
# 16: Body Odd Pct (0.0%, right, #F4F8FA fill)
# 17: Status Scheduled / Completed (#D9F7DF fill, #14532D text)
# 18: Status Review Required / Assessment Pending (#FDE68A fill, #78350F text)
# 19: Status Overdue (#FECACA fill, #7F1D1D text)


def _build_styles_xml() -> str:
    return """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
  <numFmts count="3">
    <numFmt numFmtId="164" formatCode="dd mmm yyyy"/>
    <numFmt numFmtId="165" formatCode="0.00"/>
    <numFmt numFmtId="166" formatCode="0.0%"/>
  </numFmts>
  <fonts count="7">
    <font><sz val="10"/><color rgb="FF111827"/><name val="Calibri"/></font>
    <font><b/><sz val="14"/><color rgb="FFFFFFFF"/><name val="Calibri"/></font>
    <font><sz val="9.5"/><color rgb="FF1E293B"/><name val="Calibri"/></font>
    <font><b/><sz val="10"/><color rgb="FFFFFFFF"/><name val="Calibri"/></font>
    <font><sz val="10"/><color rgb="FF14532D"/><name val="Calibri"/></font>
    <font><sz val="10"/><color rgb="FF78350F"/><name val="Calibri"/></font>
    <font><sz val="10"/><color rgb="FF7F1D1D"/><name val="Calibri"/></font>
  </fonts>
  <fills count="9">
    <fill><patternFill patternType="none"/></fill>
    <fill><patternFill patternType="gray125"/></fill>
    <fill><patternFill patternType="solid"><fgColor rgb="FF16364A"/><bgColor indexed="64"/></patternFill></fill>
    <fill><patternFill patternType="solid"><fgColor rgb="FFE8F4F5"/><bgColor indexed="64"/></patternFill></fill>
    <fill><patternFill patternType="solid"><fgColor rgb="FF0E7682"/><bgColor indexed="64"/></patternFill></fill>
    <fill><patternFill patternType="solid"><fgColor rgb="FFF4F8FA"/><bgColor indexed="64"/></patternFill></fill>
    <fill><patternFill patternType="solid"><fgColor rgb="FFD9F7DF"/><bgColor indexed="64"/></patternFill></fill>
    <fill><patternFill patternType="solid"><fgColor rgb="FFFDE68A"/><bgColor indexed="64"/></patternFill></fill>
    <fill><patternFill patternType="solid"><fgColor rgb="FFFECACA"/><bgColor indexed="64"/></patternFill></fill>
  </fills>
  <borders count="2">
    <border><left/><right/><top/><bottom/><diagonal/></border>
    <border>
      <left style="thin"><color rgb="FFE2E8F0"/></left>
      <right style="thin"><color rgb="FFE2E8F0"/></right>
      <top style="thin"><color rgb="FFE2E8F0"/></top>
      <bottom style="thin"><color rgb="FFE2E8F0"/></bottom>
      <diagonal/>
    </border>
  </borders>
  <cellStyleXfs count="1">
    <xf numFmtId="0" fontId="0" fillId="0" borderId="0"/>
  </cellStyleXfs>
  <cellXfs count="20">
    <xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>
    <xf numFmtId="0" fontId="1" fillId="2" borderId="0" xfId="0" applyFont="1" applyFill="1" applyAlignment="1"><alignment horizontal="left" vertical="center"/></xf>
    <xf numFmtId="0" fontId="2" fillId="3" borderId="0" xfId="0" applyFont="1" applyFill="1" applyAlignment="1"><alignment horizontal="left" vertical="center" wrapText="1"/></xf>
    <xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyBorder="1" applyAlignment="1"><alignment horizontal="left" vertical="center"/></xf>
    <xf numFmtId="164" fontId="0" fillId="0" borderId="1" xfId="0" applyNumberFormat="1" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf>
    <xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf>
    <xf numFmtId="0" fontId="3" fillId="4" borderId="0" xfId="0" applyFont="1" applyFill="1" applyAlignment="1"><alignment horizontal="left" vertical="center" wrapText="1"/></xf>
    <xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyBorder="1" applyAlignment="1"><alignment horizontal="left" vertical="center" wrapText="1"/></xf>
    <xf numFmtId="0" fontId="0" fillId="5" borderId="1" xfId="0" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="left" vertical="center" wrapText="1"/></xf>
    <xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf>
    <xf numFmtId="0" fontId="0" fillId="5" borderId="1" xfId="0" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf>
    <xf numFmtId="164" fontId="0" fillId="0" borderId="1" xfId="0" applyNumberFormat="1" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf>
    <xf numFmtId="164" fontId="0" fillId="5" borderId="1" xfId="0" applyNumberFormat="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf>
    <xf numFmtId="165" fontId="0" fillId="0" borderId="1" xfId="0" applyNumberFormat="1" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf>
    <xf numFmtId="165" fontId="0" fillId="5" borderId="1" xfId="0" applyNumberFormat="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf>
    <xf numFmtId="166" fontId="0" fillId="0" borderId="1" xfId="0" applyNumberFormat="1" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf>
    <xf numFmtId="166" fontId="0" fillId="5" borderId="1" xfId="0" applyNumberFormat="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf>
    <xf numFmtId="0" fontId="4" fillId="6" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="left" vertical="center"/></xf>
    <xf numFmtId="0" fontId="5" fillId="7" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="left" vertical="center"/></xf>
    <xf numFmtId="0" fontId="6" fillId="8" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="left" vertical="center"/></xf>
  </cellXfs>
</styleSheet>"""


def _xml_str_cell(col: int, row: int, text: str, style: int) -> str:
    ref = _cell_ref(col, row)
    return f'<c r="{ref}" s="{style}" t="inlineStr"><is><t>{xml_escape(text)}</t></is></c>'


def _xml_num_cell(col: int, row: int, value: float | int, style: int) -> str:
    ref = _cell_ref(col, row)
    return f'<c r="{ref}" s="{style}"><v>{value}</v></c>'


def _xml_formula_cell(
    col: int,
    row: int,
    formula: str,
    cached_value: Any,
    style: int,
    *,
    is_string_result: bool = False,
) -> str:
    ref = _cell_ref(col, row)
    t_attr = ' t="str"' if is_string_result else ""
    v_str = "" if cached_value is None else xml_escape(str(cached_value))
    return f'<c r="{ref}" s="{style}"{t_attr}><f>{xml_escape(formula)}</f><v>{v_str}</v></c>'


def _wrap_worksheet(
    col_widths: list[float],
    rows_xml: list[str],
    merges: list[str],
    freeze_rows: int,
) -> str:
    cols_xml = "".join(
        f'<col min="{i}" max="{i}" width="{w:.1f}" customWidth="1"/>'
        for i, w in enumerate(col_widths, start=1)
    )
    merges_xml = (
        f'<mergeCells count="{len(merges)}">'
        + "".join(f'<mergeCell ref="{m}"/>' for m in merges)
        + "</mergeCells>"
        if merges
        else ""
    )
    return (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">'
        '<sheetViews><sheetView workbookViewId="0">'
        f'<pane ySplit="{freeze_rows}" topLeftCell="A{freeze_rows + 1}" activePane="bottomLeft" state="frozen"/>'
        "</sheetView></sheetViews>"
        '<sheetFormatPr defaultRowHeight="20"/>'
        f"<cols>{cols_xml}</cols>"
        f'<sheetData>{"".join(rows_xml)}</sheetData>'
        f"{merges_xml}"
        '<pageSetup orientation="landscape" paperSize="9" fitToWidth="1" fitToHeight="0"/>'
        "</worksheet>"
    )


def _build_pm_sheet_xml(snapshot: dict[str, Any]) -> str:
    rated = int(round(float(snapshot.get("rated_capacity_lph", 1000.0))))
    asset_id = str(snapshot.get("asset_id") or "RO-1000-001")
    site_name = str(snapshot.get("site_name") or "Demo plant")
    review_iso = str(snapshot.get("review_date_iso") or date.today().isoformat())
    review_serial = _date_to_excel_serial(_parse_iso_to_date(review_iso)) or 0
    is_sim = bool(snapshot.get("is_simulated_baseline"))
    tasks = list(snapshot.get("pm_tasks") or [])

    prefix = "DEMO DATA • " if is_sim else f"ASSET {asset_id} ({site_name}) • "
    info_note = (
        f"{prefix}Calendar intervals are site guidelines; shift tasks require each-shift checks. "
        "Condition-based work is never due solely by date."
    )

    last_data_row = 5 + max(1, len(tasks))
    overdue_count = int(snapshot.get("pm_overdue_count", 0))
    review_count = int(snapshot.get("pm_review_required_count", 0))

    rows: list[str] = []
    # Row 1: Title banner (A1:K1)
    r1_cells = [_xml_str_cell(1, 1, f"{rated} LPH RO | Preventive maintenance", 1)] + [
        _xml_str_cell(c, 1, "", 1) for c in range(2, 12)
    ]
    rows.append(f'<row r="1" ht="28" customHeight="1">{"".join(r1_cells)}</row>')

    # Row 2: Info banner (A2:K2)
    r2_cells = [_xml_str_cell(1, 2, info_note, 2)] + [
        _xml_str_cell(c, 2, "", 2) for c in range(2, 12)
    ]
    rows.append(f'<row r="2" ht="22" customHeight="1">{"".join(r2_cells)}</row>')

    # Row 3: Summary metrics
    r3_cells = [
        _xml_str_cell(1, 3, "Review date", 3),
        _xml_num_cell(2, 3, review_serial, 4),
        _xml_str_cell(3, 3, "Overdue", 3),
        _xml_formula_cell(4, 3, f'COUNTIF(K6:K{last_data_row},"Overdue")', overdue_count, 5),
        _xml_str_cell(5, 3, "Review required", 3),
        _xml_formula_cell(6, 3, f'COUNTIF(K6:K{last_data_row},"Review required")', review_count, 5),
    ]
    rows.append(f'<row r="3" ht="21" customHeight="1">{"".join(r3_cells)}</row>')

    # Row 4: Blank spacer
    rows.append('<row r="4" ht="10" customHeight="1"/>')

    # Row 5: Teal header row
    headers = [
        "ID",
        "Maintenance activity",
        "Frequency",
        "Interval (days)",
        "Responsible",
        "Last completed",
        "Next due",
        "Observation",
        "Action / acceptance basis",
        "Condition review",
        "Status",
    ]
    r5_cells = [_xml_str_cell(i, 5, h, 6) for i, h in enumerate(headers, start=1)]
    rows.append(f'<row r="5" ht="24" customHeight="1">{"".join(r5_cells)}</row>')

    # Rows 6+: PM-01..PM-18
    for idx, task in enumerate(tasks):
        r = 6 + idx
        odd = idx % 2 == 1
        s_txt = 8 if odd else 7
        s_num = 10 if odd else 9
        s_date = 12 if odd else 11

        freq_label = _format_frequency(task.get("frequency", ""))
        interval = task.get("interval_days")
        last_serial = _date_to_excel_serial(_parse_iso_to_date(task.get("last_completed_date_iso")))
        next_serial = _date_to_excel_serial(_parse_iso_to_date(task.get("next_due_date_iso")))
        cond_label = "Review" if task.get("condition_review_required") else "Not required"
        status_code = str(task.get("status") or "SCHEDULED").upper()
        status_label = _format_pm_status(status_code)

        if status_code == "SCHEDULED":
            s_status = 17
        elif status_code == "REVIEW_REQUIRED":
            s_status = 18
        elif status_code == "OVERDUE":
            s_status = 19
        else:
            s_status = s_txt

        cells = [
            _xml_str_cell(1, r, str(task.get("code") or ""), s_txt),
            _xml_str_cell(2, r, str(task.get("activity") or ""), s_txt),
            _xml_str_cell(3, r, freq_label, s_txt),
            _xml_num_cell(4, r, int(interval), s_num) if interval is not None else _xml_str_cell(4, r, "", s_num),
            _xml_str_cell(5, r, _format_responsible(task.get("responsible", "")), s_txt),
            _xml_num_cell(6, r, last_serial, s_date) if last_serial is not None else _xml_str_cell(6, r, "", s_date),
        ]

        # Live Next Due formula (column G) — blank for Every shift & Condition based
        if interval is not None and last_serial is not None and str(task.get("frequency")).upper() not in ("EVERY_SHIFT", "CONDITION_BASED"):
            cells.append(_xml_formula_cell(7, r, f'IF(AND(D{r}<>"",F{r}<>""),F{r}+D{r},"")', next_serial, s_date))
        else:
            cells.append(_xml_str_cell(7, r, "", s_date))

        cells.append(_xml_str_cell(8, r, str(task.get("observation") or ""), s_txt))
        cells.append(_xml_str_cell(9, r, str(task.get("action_basis") or ""), s_txt))
        cells.append(_xml_str_cell(10, r, cond_label, s_txt))

        # Live Status formula (column K) enforcing condition-based non-overdue rule
        status_formula = (
            f'IF(C{r}="Every shift","Each shift",'
            f'IF(C{r}="Condition based",IF(J{r}="Review","Review required","Monitor"),'
            f'IF(AND(G{r}<>"",G{r}<$B$3),"Overdue","Scheduled")))'
        )
        cells.append(_xml_formula_cell(11, r, status_formula, status_label, s_status, is_string_result=True))
        rows.append(f'<row r="{r}" ht="22" customHeight="1">{"".join(cells)}</row>')

    col_widths = [9.0, 32.0, 18.0, 14.0, 14.0, 15.0, 15.0, 30.0, 32.0, 16.0, 17.0]
    return _wrap_worksheet(col_widths, rows, merges=["A1:K1", "A2:K2"], freeze_rows=5)


def _build_shift_readings_sheet_xml(snapshot: dict[str, Any]) -> str:
    rated = int(round(float(snapshot.get("rated_capacity_lph", 1000.0))))
    is_sim = bool(snapshot.get("is_simulated_baseline"))
    readings = list(snapshot.get("shift_readings") or [])
    # Display chronologically oldest -> newest just like the workbook screenshot
    readings_chrono = sorted(
        readings,
        key=lambda x: (str(x.get("date_iso") or ""), 0 if str(x.get("shift_code") or "AM") == "AM" else 1),
    )

    note = (
        "Illustrative readings only. ND = not detected; use validated methods and site-specific limits. Conductivity measured on the same basis."
        if is_sim
        else "Live recorded operator shift readings. ND = not detected; Filter ΔP, Recovery %, and Rejection % calculated via live Excel formulas."
    )

    rows: list[str] = []
    # Row 1: Navy Title (A1:S1)
    r1 = [_xml_str_cell(1, 1, f"{rated} LPH RO | Shift readings", 1)] + [
        _xml_str_cell(c, 1, "", 1) for c in range(2, 20)
    ]
    rows.append(f'<row r="1" ht="28" customHeight="1">{"".join(r1)}</row>')

    # Row 2: Info strip (A2:S2)
    r2 = [_xml_str_cell(1, 2, note, 2)] + [_xml_str_cell(c, 2, "", 2) for c in range(2, 20)]
    rows.append(f'<row r="2" ht="22" customHeight="1">{"".join(r2)}</row>')

    # Row 3: Blank spacer
    rows.append('<row r="3" ht="10" customHeight="1"/>')

    # Row 4: Teal Header Row
    headers = [
        "Date",
        "Shift",
        "Filter inlet bar",
        "Filter outlet bar",
        "RO inlet bar",
        "RO reject bar",
        "Product L/h",
        "Reject L/h",
        "Feed µS/cm",
        "Product µS/cm",
        "Temp °C",
        "Chemical %",
        "Hardness mg/L",
        "Chlorine mg/L",
        "Leaks",
        "Operator",
        "Filter ΔP bar",
        "Recovery %",
        "Rejection %",
    ]
    r4 = [_xml_str_cell(i, 4, h, 6) for i, h in enumerate(headers, start=1)]
    rows.append(f'<row r="4" ht="24" customHeight="1">{"".join(r4)}</row>')

    # Rows 5+: Shift rows with live Excel formulas
    for idx, rec in enumerate(readings_chrono):
        r = 5 + idx
        odd = idx % 2 == 1
        s_txt = 8 if odd else 7
        s_num = 10 if odd else 9
        s_date = 12 if odd else 11
        s_dec2 = 14 if odd else 13
        s_pct = 16 if odd else 15

        d_serial = _date_to_excel_serial(_parse_iso_to_date(rec.get("date_iso")))
        chlorine = rec.get("chlorine_mg_l")
        filter_dp = round(float(rec.get("filter_inlet_bar", 0.0)) - float(rec.get("filter_outlet_bar", 0.0)), 4)
        prod = float(rec.get("product_lph", 0.0))
        rej = float(rec.get("reject_lph", 0.0))
        recovery_ratio = (prod / (prod + rej)) if (prod + rej) > 0 else 0.0
        feed_c = float(rec.get("feed_conductivity_us_cm", 0.0))
        prod_c = float(rec.get("product_conductivity_us_cm", 0.0))
        rejection_ratio = (1.0 - (prod_c / feed_c)) if feed_c > 0 else 0.0

        cells = [
            _xml_num_cell(1, r, d_serial, s_date) if d_serial is not None else _xml_str_cell(1, r, str(rec.get("date_iso") or ""), s_txt),
            _xml_str_cell(2, r, str(rec.get("shift_code") or "AM"), s_txt),
            _xml_num_cell(3, r, float(rec.get("filter_inlet_bar", 0.0)), s_num),
            _xml_num_cell(4, r, float(rec.get("filter_outlet_bar", 0.0)), s_num),
            _xml_num_cell(5, r, float(rec.get("ro_inlet_bar", 0.0)), s_num),
            _xml_num_cell(6, r, float(rec.get("ro_reject_bar", 0.0)), s_num),
            _xml_num_cell(7, r, prod, s_num),
            _xml_num_cell(8, r, rej, s_num),
            _xml_num_cell(9, r, feed_c, s_num),
            _xml_num_cell(10, r, prod_c, s_num),
            _xml_num_cell(11, r, float(rec.get("temp_c", 25.0)), s_num),
            _xml_num_cell(12, r, float(rec.get("chemical_pct", 0.0)), s_num),
            _xml_num_cell(13, r, float(rec.get("hardness_mg_l", 0.0)), s_num),
            _xml_str_cell(14, r, "ND", s_txt) if chlorine is None else _xml_num_cell(14, r, float(chlorine), s_num),
            _xml_str_cell(15, r, "Yes" if rec.get("leaks_detected") else "No", s_txt),
            _xml_str_cell(16, r, str(rec.get("operator_name") or "Operator"), s_txt),
            _xml_formula_cell(17, r, f"C{r}-D{r}", round(filter_dp, 2), s_dec2),
            _xml_formula_cell(18, r, f"IF((G{r}+H{r})>0,G{r}/(G{r}+H{r}),0)", round(recovery_ratio, 4), s_pct),
            _xml_formula_cell(19, r, f"IF(I{r}>0,1-(J{r}/I{r}),0)", round(rejection_ratio, 4), s_pct),
        ]
        rows.append(f'<row r="{r}" ht="20" customHeight="1">{"".join(cells)}</row>')

    col_widths = [14.0, 8.0, 14.0, 14.0, 12.0, 13.0, 12.0, 11.0, 12.0, 14.0, 10.0, 12.0, 14.0, 13.0, 9.0, 16.0, 13.0, 12.0, 12.0]
    return _wrap_worksheet(col_widths, rows, merges=["A1:S1", "A2:S2"], freeze_rows=4)


def _build_service_history_sheet_xml(snapshot: dict[str, Any]) -> str:
    rated = int(round(float(snapshot.get("rated_capacity_lph", 1000.0))))
    is_sim = bool(snapshot.get("is_simulated_baseline"))
    services = list(snapshot.get("service_history") or [])

    note = (
        "Dummy historical events and pending assessments. Do not replace membranes or perform CIP on a fixed calendar without condition assessment."
        if is_sim
        else "Verified major service records and pending condition assessments. Do not replace membranes or perform CIP on a fixed calendar without condition assessment."
    )

    rows: list[str] = []
    # Row 1: Navy Title (A1:I1)
    r1 = [_xml_str_cell(1, 1, f"{rated} LPH RO | Major service history", 1)] + [
        _xml_str_cell(c, 1, "", 1) for c in range(2, 10)
    ]
    rows.append(f'<row r="1" ht="28" customHeight="1">{"".join(r1)}</row>')

    # Row 2: Info strip (A2:I2)
    r2 = [_xml_str_cell(1, 2, note, 2)] + [_xml_str_cell(c, 2, "", 2) for c in range(2, 10)]
    rows.append(f'<row r="2" ht="22" customHeight="1">{"".join(r2)}</row>')

    # Row 3: Blank spacer
    rows.append('<row r="3" ht="10" customHeight="1"/>')

    # Row 4: Teal Header Row
    headers = [
        "Date",
        "Service",
        "Status",
        "Trigger / reason",
        "Before",
        "After",
        "Parts / materials",
        "Technician",
        "Verification / notes",
    ]
    r4 = [_xml_str_cell(i, 4, h, 6) for i, h in enumerate(headers, start=1)]
    rows.append(f'<row r="4" ht="24" customHeight="1">{"".join(r4)}</row>')

    for idx, rec in enumerate(services):
        r = 5 + idx
        odd = idx % 2 == 1
        s_txt = 8 if odd else 7
        s_date = 12 if odd else 11
        d_serial = _date_to_excel_serial(_parse_iso_to_date(rec.get("date_iso")))
        status_code = str(rec.get("status") or "ASSESSMENT_PENDING").upper()
        s_status = 17 if status_code == "COMPLETED" else 18

        cells = [
            _xml_num_cell(1, r, d_serial, s_date) if d_serial is not None else _xml_str_cell(1, r, str(rec.get("date_iso") or ""), s_txt),
            _xml_str_cell(2, r, _format_service_type(rec.get("service_type", "")), s_txt),
            _xml_str_cell(3, r, _format_service_status(status_code), s_status),
            _xml_str_cell(4, r, str(rec.get("trigger_reason") or ""), s_txt),
            _xml_str_cell(5, r, str(rec.get("before_metric") or ""), s_txt),
            _xml_str_cell(6, r, str(rec.get("after_metric") or ""), s_txt),
            _xml_str_cell(7, r, str(rec.get("parts_materials") or ""), s_txt),
            _xml_str_cell(8, r, str(rec.get("technician_name") or ""), s_txt),
            _xml_str_cell(9, r, str(rec.get("verification_notes") or ""), s_txt),
        ]
        rows.append(f'<row r="{r}" ht="22" customHeight="1">{"".join(cells)}</row>')

    col_widths = [15.0, 26.0, 20.0, 34.0, 16.0, 16.0, 26.0, 18.0, 30.0]
    return _wrap_worksheet(col_widths, rows, merges=["A1:I1", "A2:I2"], freeze_rows=4)


def render_ro_plant_health_xlsx(snapshot: dict[str, Any]) -> bytes:
    """Builds a valid multi-sheet OpenXML `.xlsx` workbook matching the RO PM Excel template."""
    content_types = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
  <Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>
  <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
  <Override PartName="/xl/worksheets/sheet2.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
  <Override PartName="/xl/worksheets/sheet3.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
</Types>"""

    root_rels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
</Relationships>"""

    workbook_xml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
          xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
  <sheets>
    <sheet name="Preventive maintenance" sheetId="1" r:id="rId1"/>
    <sheet name="Shift readings" sheetId="2" r:id="rId2"/>
    <sheet name="Major service history" sheetId="3" r:id="rId3"/>
  </sheets>
</workbook>"""

    workbook_rels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet2.xml"/>
  <Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet3.xml"/>
  <Relationship Id="rId4" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
</Relationships>"""

    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        zf.writestr("[Content_Types].xml", content_types)
        zf.writestr("_rels/.rels", root_rels)
        zf.writestr("xl/workbook.xml", workbook_xml)
        zf.writestr("xl/_rels/workbook.xml.rels", workbook_rels)
        zf.writestr("xl/styles.xml", _build_styles_xml())
        zf.writestr("xl/worksheets/sheet1.xml", _build_pm_sheet_xml(snapshot))
        zf.writestr("xl/worksheets/sheet2.xml", _build_shift_readings_sheet_xml(snapshot))
        zf.writestr("xl/worksheets/sheet3.xml", _build_service_history_sheet_xml(snapshot))
    return buf.getvalue()


# ==============================================================================
# 2. LANDSCAPE A4 PDF 1.4 GENERATOR (ZERO EXTERNAL DEPENDENCIES)
# ==============================================================================

PAGE_W = 842.0  # A4 Landscape width (pt)
PAGE_H = 595.0  # A4 Landscape height (pt)
MARGIN = 26.0


def _pdf_escape(text: str) -> str:
    # Transliterate common Unicode symbols to WinAnsi-safe ASCII equivalents for Helvetica Type1
    safe = (
        str(text)
        .replace("µ", "u")
        .replace("μ", "u")
        .replace("Δ", "d")
        .replace("°", " deg")
        .replace("•", "-")
        .replace("—", "-")
        .replace("→", "->")
        .replace("≤", "<=")
        .replace("≥", ">=")
    )
    safe = "".join(ch if 32 <= ord(ch) <= 126 else " " for ch in safe)
    return safe.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")


def _truncate(text: str, max_chars: int) -> str:
    s = str(text or "").strip()
    if len(s) <= max_chars:
        return s
    return s[: max(1, max_chars - 2)] + ".."


class _PdfPageCanvas:
    def __init__(self) -> None:
        self.ops: list[str] = []

    def rect(self, x: float, y_top: float, w: float, h: float, rgb: tuple[float, float, float]) -> None:
        y_pdf = PAGE_H - y_top - h
        self.ops.append(f"{rgb[0]:.3f} {rgb[1]:.3f} {rgb[2]:.3f} rg {x:.1f} {y_pdf:.1f} {w:.1f} {h:.1f} re f")

    def stroke_line(self, x1: float, y_top1: float, x2: float, y_top2: float, rgb: tuple[float, float, float] = (0.85, 0.88, 0.91)) -> None:
        self.ops.append(
            f"0.4 w {rgb[0]:.3f} {rgb[1]:.3f} {rgb[2]:.3f} RG "
            f"{x1:.1f} {PAGE_H - y_top1:.1f} m {x2:.1f} {PAGE_H - y_top2:.1f} l S"
        )

    def text(
        self,
        x: float,
        y_top: float,
        value: str,
        size: float = 8.0,
        bold: bool = False,
        rgb: tuple[float, float, float] = (0.07, 0.09, 0.15),
    ) -> None:
        font = "F2" if bold else "F1"
        y_pdf = PAGE_H - y_top
        self.ops.append(
            f"BT /{font} {size:.1f} Tf {rgb[0]:.3f} {rgb[1]:.3f} {rgb[2]:.3f} rg "
            f"1 0 0 1 {x:.1f} {y_pdf:.1f} Tm ({_pdf_escape(value)}) Tj ET"
        )

    def stream_bytes(self) -> bytes:
        return "\n".join(self.ops).encode("latin-1", errors="replace")


def _assemble_pdf(pages: list[_PdfPageCanvas]) -> bytes:
    objects: list[bytes] = []

    def add_obj(content: bytes) -> int:
        objects.append(content)
        return len(objects)

    font_reg_id = add_obj(b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")
    font_bold_id = add_obj(b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold >>")

    page_ids: list[int] = []
    # Reserve placeholder for Pages tree object (id 3)
    pages_tree_id = add_obj(b"")

    for page in pages:
        stream = page.stream_bytes()
        content_id = add_obj(
            f"<< /Length {len(stream)} >>\nstream\n".encode("ascii") + stream + b"\nendstream"
        )
        page_dict = (
            f"<< /Type /Page /Parent {pages_tree_id} 0 R "
            f"/MediaBox [0 0 {int(PAGE_W)} {int(PAGE_H)}] "
            f"/Resources << /Font << /F1 {font_reg_id} 0 R /F2 {font_bold_id} 0 R >> >> "
            f"/Contents {content_id} 0 R >>"
        ).encode("ascii")
        page_ids.append(add_obj(page_dict))

    kids = " ".join(f"{pid} 0 R" for pid in page_ids)
    objects[pages_tree_id - 1] = f"<< /Type /Pages /Kids [{kids}] /Count {len(page_ids)} >>".encode("ascii")
    catalog_id = add_obj(f"<< /Type /Catalog /Pages {pages_tree_id} 0 R >>".encode("ascii"))

    out = io.BytesIO()
    out.write(b"%PDF-1.4\n%\xe2\xe3\xcf\xd3\n")
    offsets: list[int] = [0]
    for i, obj in enumerate(objects, start=1):
        offsets.append(out.tell())
        out.write(f"{i} 0 obj\n".encode("ascii"))
        out.write(obj)
        out.write(b"\nendobj\n")

    xref_pos = out.tell()
    out.write(f"xref\n0 {len(objects) + 1}\n".encode("ascii"))
    out.write(b"0000000000 65535 f \n")
    for off in offsets[1:]:
        out.write(f"{off:010d} 00000 n \n".encode("ascii"))

    out.write(
        f"trailer\n<< /Size {len(objects) + 1} /Root {catalog_id} 0 R >>\nstartxref\n{xref_pos}\n%%EOF\n".encode("ascii")
    )
    return out.getvalue()


def _draw_pdf_banner(canvas: _PdfPageCanvas, title: str, subtitle: str, page_num: int, total_pages: int, asset_id: str) -> float:
    content_w = PAGE_W - (MARGIN * 2)
    # Navy header bar (#16364A)
    canvas.rect(MARGIN, MARGIN, content_w, 26, (0.086, 0.212, 0.290))
    canvas.text(MARGIN + 10, MARGIN + 17, title, size=12.5, bold=True, rgb=(1.0, 1.0, 1.0))
    canvas.text(PAGE_W - MARGIN - 130, MARGIN + 17, f"Asset: {asset_id}", size=8.5, bold=False, rgb=(0.82, 0.91, 0.95))

    # Light ice info strip (#E8F4F5)
    canvas.rect(MARGIN, MARGIN + 26, content_w, 18, (0.910, 0.957, 0.961))
    canvas.text(MARGIN + 10, MARGIN + 38, _truncate(subtitle, 145), size=7.8, bold=False, rgb=(0.12, 0.16, 0.23))

    # Footer
    canvas.text(
        MARGIN,
        PAGE_H - 12,
        f"Purveyor BM Ltd | RO Plant Health & Preventive Maintenance Report | Page {page_num} of {total_pages}",
        size=7.0,
        rgb=(0.45, 0.50, 0.56),
    )
    return MARGIN + 52


def render_ro_plant_health_pdf(snapshot: dict[str, Any]) -> bytes:
    """Renders a crisp 3-page landscape A4 PDF matching the 3 RO Preventive Maintenance sheets."""
    rated = int(round(float(snapshot.get("rated_capacity_lph", 1000.0))))
    asset_id = str(snapshot.get("asset_id") or "RO-1000-001")
    site_name = str(snapshot.get("site_name") or "Demo plant")
    review_disp = _format_display_date(snapshot.get("review_date_iso"))
    content_w = PAGE_W - (MARGIN * 2)

    teal = (0.055, 0.463, 0.510)
    zebra = (0.957, 0.973, 0.980)
    green_bg = (0.851, 0.969, 0.875)
    amber_bg = (0.992, 0.902, 0.541)
    red_bg = (0.996, 0.792, 0.792)

    pages: list[_PdfPageCanvas] = []

    # ---- PAGE 1: PREVENTIVE MAINTENANCE (PM-01..PM-18) ----
    p1 = _PdfPageCanvas()
    y = _draw_pdf_banner(
        p1,
        f"{rated} LPH RO | Preventive maintenance",
        f"{site_name} | Review date: {review_disp} | Overdue: {snapshot.get('pm_overdue_count', 0)} | "
        f"Review required: {snapshot.get('pm_review_required_count', 0)} | Condition-based work is never due solely by date.",
        1,
        3,
        asset_id,
    )

    pm_cols = [
        ("ID", 38, 8),
        ("Maintenance activity", 145, 32),
        ("Frequency", 76, 17),
        ("Int.", 26, 4),
        ("Responsible", 60, 12),
        ("Last done", 62, 12),
        ("Next due", 62, 12),
        ("Observation", 118, 25),
        ("Action / basis", 118, 25),
        ("Status", 85, 16),
    ]
    p1.rect(MARGIN, y, content_w, 18, teal)
    cx = MARGIN
    for label, w, _ in pm_cols:
        p1.text(cx + 3, y + 12, label, size=7.2, bold=True, rgb=(1.0, 1.0, 1.0))
        cx += w
    y += 18

    for idx, task in enumerate(list(snapshot.get("pm_tasks") or [])[:22]):
        row_h = 20.0
        if idx % 2 == 1:
            p1.rect(MARGIN, y, content_w, row_h, zebra)
        st = str(task.get("status") or "SCHEDULED").upper()
        st_x = MARGIN + sum(c[1] for c in pm_cols[:-1])
        st_w = pm_cols[-1][1]
        if st == "SCHEDULED":
            p1.rect(st_x, y, st_w, row_h, green_bg)
        elif st == "REVIEW_REQUIRED":
            p1.rect(st_x, y, st_w, row_h, amber_bg)
        elif st == "OVERDUE":
            p1.rect(st_x, y, st_w, row_h, red_bg)

        vals = [
            str(task.get("code") or ""),
            str(task.get("activity") or ""),
            _format_frequency(task.get("frequency", "")),
            "" if task.get("interval_days") is None else str(task["interval_days"]),
            _format_responsible(task.get("responsible", "")),
            _format_display_date(task.get("last_completed_date_iso")),
            _format_display_date(task.get("next_due_date_iso")),
            str(task.get("observation") or ""),
            str(task.get("action_basis") or ""),
            _format_pm_status(st),
        ]
        cx = MARGIN
        for val, (_, w, max_ch) in zip(vals, pm_cols):
            p1.text(cx + 3, y + 13, _truncate(val, max_ch), size=7.0)
            cx += w
        p1.stroke_line(MARGIN, y + row_h, PAGE_W - MARGIN, y + row_h)
        y += row_h
    pages.append(p1)

    # ---- PAGE 2: SHIFT READINGS ----
    p2 = _PdfPageCanvas()
    y = _draw_pdf_banner(
        p2,
        f"{rated} LPH RO | Shift readings",
        "ND = not detected; Filter dP = inlet - outlet; Recovery % = Product / (Product + Reject); Rejection % = 1 - Product / Feed.",
        2,
        3,
        asset_id,
    )
    sh_cols = [
        ("Date", 56, 11),
        ("Shf", 24, 3),
        ("F.In", 32, 5),
        ("F.Out", 34, 5),
        ("RO In", 36, 5),
        ("RO Rj", 36, 5),
        ("Prod", 38, 6),
        ("Rej", 34, 5),
        ("Feed", 38, 6),
        ("Prod uS", 40, 6),
        ("Tmp", 28, 4),
        ("Chm%", 34, 5),
        ("Hrd", 30, 4),
        ("Cl2", 30, 5),
        ("Lk", 24, 3),
        ("Operator", 70, 14),
        ("F.dP", 42, 6),
        ("Rec %", 48, 7),
        ("Rej %", 50, 7),
    ]
    # Scale widths slightly to fit exact content_w
    scale = content_w / sum(c[1] for c in sh_cols)
    sh_cols_scaled = [(lbl, w * scale, ch) for lbl, w, ch in sh_cols]

    p2.rect(MARGIN, y, content_w, 18, teal)
    cx = MARGIN
    for label, w, _ in sh_cols_scaled:
        p2.text(cx + 2, y + 12, label, size=6.8, bold=True, rgb=(1.0, 1.0, 1.0))
        cx += w
    y += 18

    readings_chrono = sorted(
        list(snapshot.get("shift_readings") or []),
        key=lambda x: (str(x.get("date_iso") or ""), 0 if str(x.get("shift_code") or "AM") == "AM" else 1),
    )[-22:]

    for idx, rec in enumerate(readings_chrono):
        row_h = 19.0
        if idx % 2 == 1:
            p2.rect(MARGIN, y, content_w, row_h, zebra)
        vals = [
            _format_display_date(rec.get("date_iso")),
            str(rec.get("shift_code") or "AM"),
            f"{float(rec.get('filter_inlet_bar', 0)):.1f}",
            f"{float(rec.get('filter_outlet_bar', 0)):.1f}",
            f"{float(rec.get('ro_inlet_bar', 0)):.1f}",
            f"{float(rec.get('ro_reject_bar', 0)):.1f}",
            f"{int(round(float(rec.get('product_lph', 0))))}",
            f"{int(round(float(rec.get('reject_lph', 0))))}",
            f"{int(round(float(rec.get('feed_conductivity_us_cm', 0))))}",
            f"{float(rec.get('product_conductivity_us_cm', 0)):.1f}",
            f"{int(round(float(rec.get('temp_c', 25))))}",
            f"{int(round(float(rec.get('chemical_pct', 0))))}",
            f"{float(rec.get('hardness_mg_l', 0)):.0f}",
            "ND" if rec.get("chlorine_mg_l") is None else f"{float(rec['chlorine_mg_l']):.2f}",
            "Yes" if rec.get("leaks_detected") else "No",
            str(rec.get("operator_name") or ""),
            f"{float(rec.get('filter_delta_p_bar', 0)):.2f}",
            f"{float(rec.get('recovery_pct', 0)):.1f}%",
            f"{float(rec.get('rejection_pct', 0)):.1f}%",
        ]
        cx = MARGIN
        for val, (_, w, max_ch) in zip(vals, sh_cols_scaled):
            p2.text(cx + 2, y + 12.5, _truncate(val, max_ch), size=6.7)
            cx += w
        p2.stroke_line(MARGIN, y + row_h, PAGE_W - MARGIN, y + row_h)
        y += row_h
    pages.append(p2)

    # ---- PAGE 3: MAJOR SERVICE HISTORY ----
    p3 = _PdfPageCanvas()
    y = _draw_pdf_banner(
        p3,
        f"{rated} LPH RO | Major service history",
        "Historical events and pending assessments. Do not replace membranes or perform CIP on a fixed calendar without condition assessment.",
        3,
        3,
        asset_id,
    )
    svc_cols = [
        ("Date", 66, 12),
        ("Service", 118, 24),
        ("Status", 90, 19),
        ("Trigger / reason", 142, 30),
        ("Before", 72, 15),
        ("After", 72, 15),
        ("Parts / materials", 104, 22),
        ("Technician", 64, 13),
        ("Verification", 62, 14),
    ]
    p3.rect(MARGIN, y, content_w, 18, teal)
    cx = MARGIN
    for label, w, _ in svc_cols:
        p3.text(cx + 3, y + 12, label, size=7.2, bold=True, rgb=(1.0, 1.0, 1.0))
        cx += w
    y += 18

    for idx, rec in enumerate(list(snapshot.get("service_history") or [])[:20]):
        row_h = 22.0
        if idx % 2 == 1:
            p3.rect(MARGIN, y, content_w, row_h, zebra)
        st = str(rec.get("status") or "ASSESSMENT_PENDING").upper()
        st_x = MARGIN + svc_cols[0][1] + svc_cols[1][1]
        p3.rect(st_x, y, svc_cols[2][1], row_h, green_bg if st == "COMPLETED" else amber_bg)

        vals = [
            _format_display_date(rec.get("date_iso")),
            _format_service_type(rec.get("service_type", "")),
            _format_service_status(st),
            str(rec.get("trigger_reason") or ""),
            str(rec.get("before_metric") or ""),
            str(rec.get("after_metric") or ""),
            str(rec.get("parts_materials") or ""),
            str(rec.get("technician_name") or ""),
            str(rec.get("verification_notes") or ""),
        ]
        cx = MARGIN
        for val, (_, w, max_ch) in zip(vals, svc_cols):
            p3.text(cx + 3, y + 14, _truncate(val, max_ch), size=7.0)
            cx += w
        p3.stroke_line(MARGIN, y + row_h, PAGE_W - MARGIN, y + row_h)
        y += row_h
    pages.append(p3)

    return _assemble_pdf(pages)
