export type AssetSystemType =
  | "RO_Plant"
  | "UF_System"
  | "Milk_ATM"
  | "Borehole_Purifier"
  | "Iron_Manganese_Plant"
  | "Softener_Plant"
  | "Custom";

export type FilterTechnologyType =
  | "Sand_Multimedia"
  | "Activated_Carbon"
  | "Sediment_Cartridge"
  | "RO_Membrane"
  | "Iron_Manganese"
  | "Water_Softener";

export type FilterHeadType = "AUTOMATIC" | "MANUAL";
export type AutoScheduleMode = "DAILY" | "EVERY_N_DAYS";
export type OperatorCheckCadence = "WEEKLY" | "BI_WEEKLY";

export type OperatorChecklistType =
  | "CHEMICAL_TANK_LEVEL"
  | "CAMERA_METER_CAPTURE"
  | "AUTO_HEAD_VERIFICATION"
  | "VISUAL_PRESSURE"
  | "GENERAL";

export interface AssetBuildComponentItem {
  line_id: string;
  erpnext_item_code: string;
  item_name: string;
  qty: number;
  uom: string;
  valuation_rate: number;
  line_value: number;
  is_filter_consumable: boolean;
  technology_type: FilterTechnologyType;
  rated_volume_capacity_m3: number;
  rated_contaminant_load: number | null;
  head_type: FilterHeadType;
  auto_schedule_mode: AutoScheduleMode;
  auto_interval_days: number;
  auto_cycles_per_interval: number;
  operator_check_cadence: OperatorCheckCadence;
  backwash_volume_threshold_m3: number | null;
  spawned_filter_unit_id?: string | null;
}

export interface AssemblyCostLine {
  cost_id: string;
  label: string;
  category: string;
  amount: number;
  notes: string;
}

export interface AssetTechnicalDataSheet {
  design_flow_m3h: number | null;
  recovery_rate_pct: number | null;
  operating_pressure_bar: number | null;
  target_tds_ppm: number | null;
  pump_spec: string;
  power_spec: string;
  spec_sheet_url: string;
  custom_specs: Record<string, string>;
}

export interface AssetOperatorChecklistItem {
  item_id: string;
  check_type: OperatorChecklistType;
  title: string;
  instructions: string;
  required: boolean;
  chemical_name: string | null;
  tank_capacity_liters: number | null;
  low_level_alert_pct: number | null;
  cadence: string;
  target_min: number | null;
  target_max: number | null;
  unit_label: string | null;
}

export interface AssetAllowedContact {
  contact: string;
  name: string;
  role: "Operator" | "Client_Signer";
}

export interface AssetBuildTemplate {
  template_id: string;
  template_name: string;
  system_type: AssetSystemType;
  description: string;
  components: AssetBuildComponentItem[];
  assembly_cost_lines: AssemblyCostLine[];
  data_sheet: AssetTechnicalDataSheet;
  operator_checklist: AssetOperatorChecklistItem[];
}

export interface LiveAssetValuation {
  currency: string;
  components_total_value: number;
  assembly_and_commissioning_cost: number;
  total_asset_build_value: number;
}

export interface ErpNextCatalogItem {
  erpnext_item_code: string;
  item_name: string;
  uom: string;
  valuation_rate: number;
  default_filter_consumable?: boolean;
  default_technology_type?: FilterTechnologyType;
  default_capacity_m3?: number;
  default_head_type?: FilterHeadType;
}

export function round2(value: number): number {
  return Math.round((Number(value) || 0) * 100) / 100;
}

export function computeLiveAssetValuation(
  components: Pick<AssetBuildComponentItem, "qty" | "valuation_rate">[],
  assemblyCostLines: Pick<AssemblyCostLine, "amount">[],
  currency = "KES",
): LiveAssetValuation {
  const componentsTotal = round2(
    components.reduce(
      (sum, row) => sum + round2(Math.max(0, Number(row.qty) || 0) * Math.max(0, Number(row.valuation_rate) || 0)),
      0,
    ),
  );
  const assemblyTotal = round2(
    assemblyCostLines.reduce((sum, line) => sum + round2(Math.max(0, Number(line.amount) || 0)), 0),
  );
  return {
    currency,
    components_total_value: componentsTotal,
    assembly_and_commissioning_cost: assemblyTotal,
    total_asset_build_value: round2(componentsTotal + assemblyTotal),
  };
}

export function formatKes(amount: number, currency = "KES"): string {
  return `${currency} ${round2(amount).toLocaleString("en-KE", {
    minimumFractionDigits: 2,
    maximumFractionDigits: 2,
  })}`;
}

export function formatAutoBackwashSchedule(item: Pick<AssetBuildComponentItem, "head_type" | "auto_schedule_mode" | "auto_interval_days" | "auto_cycles_per_interval" | "operator_check_cadence">): string {
  if (item.head_type === "MANUAL") {
    return "MANUAL backwash (operator/tech triggered)";
  }
  const cycles = Math.max(1, Number(item.auto_cycles_per_interval) || 1);
  if (item.auto_schedule_mode === "DAILY") {
    return `AUTO DAILY (${cycles}x/day) • Verify ${item.operator_check_cadence.replace("_", "-")}`;
  }
  const days = Math.max(1, Number(item.auto_interval_days) || 3);
  return `AUTO EVERY ${days} DAYS (${cycles}x/${days}d) • Verify ${item.operator_check_cadence.replace("_", "-")}`;
}

export const SYSTEM_TYPE_OPTIONS: { label: string; value: AssetSystemType }[] = [
  { label: "RO Plant", value: "RO_Plant" },
  { label: "UF System", value: "UF_System" },
  { label: "Milk ATM", value: "Milk_ATM" },
  { label: "Borehole Purifier", value: "Borehole_Purifier" },
  { label: "Iron / Manganese Plant", value: "Iron_Manganese_Plant" },
  { label: "Softener Plant", value: "Softener_Plant" },
  { label: "Custom System", value: "Custom" },
];

export const TECHNOLOGY_TYPE_OPTIONS: { label: string; value: FilterTechnologyType }[] = [
  { label: "Sand / Multimedia", value: "Sand_Multimedia" },
  { label: "Activated Carbon", value: "Activated_Carbon" },
  { label: "Sediment Cartridge", value: "Sediment_Cartridge" },
  { label: "RO Membrane", value: "RO_Membrane" },
  { label: "Iron / Manganese Media", value: "Iron_Manganese" },
  { label: "Water Softener Resin", value: "Water_Softener" },
];

export const KENYA_SITE_PRESETS = [
  { label: "Mukuru Kwa Njenga, Nairobi", site_name: "Mukuru Kwa Njenga Site", site_location: "Mukuru Kwa Njenga, Nairobi, Kenya", lat: -1.3028, lng: 36.8843, radius: 300 },
  { label: "Limuru Industrial Park", site_name: "Limuru Bottling Plant", site_location: "Limuru Industrial Park, Gate B", lat: -1.1136, lng: 36.6421, radius: 200 },
  { label: "Nairobi Westlands", site_name: "Westlands Retail Kiosk", site_location: "Westlands Commercial Centre, Nairobi", lat: -1.2647, lng: 36.8019, radius: 150 },
  { label: "Ruiru Eastern Bypass", site_name: "Ruiru Main Bottling Hall", site_location: "Eastern Bypass, Ruiru Plot 22", lat: -1.1483, lng: 36.9606, radius: 250 },
  { label: "Machakos Tala", site_name: "Tala Water Bottling Depot", site_location: "Matungulu, Machakos County", lat: -1.2681, lng: 37.3194, radius: 200 },
  { label: "Nakuru Industrial Area", site_name: "Nakuru Processing Plant", site_location: "Nakuru Industrial Area, Plot 8", lat: -0.3031, lng: 36.08, radius: 250 },
];

export const DEFAULT_ERPNEXT_BOM_CATALOG: ErpNextCatalogItem[] = [
  {
    erpnext_item_code: "ITEM-RO-4040-MEMB",
    item_name: "RO Membrane 4040 Brackish Water",
    uom: "Nos",
    valuation_rate: 28500,
    default_filter_consumable: true,
    default_technology_type: "RO_Membrane",
    default_capacity_m3: 4500,
    default_head_type: "MANUAL",
  },
  {
    erpnext_item_code: "ITEM-FRP-SAND-1354",
    item_name: "FRP 1354 Multimedia Silica Sand Vessel",
    uom: "Set",
    valuation_rate: 42000,
    default_filter_consumable: true,
    default_technology_type: "Sand_Multimedia",
    default_capacity_m3: 2400,
    default_head_type: "AUTOMATIC",
  },
  {
    erpnext_item_code: "ITEM-FRP-GAC-1354",
    item_name: "FRP 1354 Activated Carbon Vessel (Coconut GAC)",
    uom: "Set",
    valuation_rate: 48500,
    default_filter_consumable: true,
    default_technology_type: "Activated_Carbon",
    default_capacity_m3: 1800,
    default_head_type: "AUTOMATIC",
  },
  {
    erpnext_item_code: "ITEM-SED-20J-5M",
    item_name: '20" Jumbo 5-Micron Sediment Cartridge',
    uom: "Nos",
    valuation_rate: 1500,
    default_filter_consumable: true,
    default_technology_type: "Sediment_Cartridge",
    default_capacity_m3: 450,
    default_head_type: "MANUAL",
  },
  {
    erpnext_item_code: "ITEM-BIRM-FE-1465",
    item_name: "Iron & Manganese Catalytic Media Vessel 1465",
    uom: "Set",
    valuation_rate: 64000,
    default_filter_consumable: true,
    default_technology_type: "Iron_Manganese",
    default_capacity_m3: 3000,
    default_head_type: "AUTOMATIC",
  },
  {
    erpnext_item_code: "ITEM-SOFT-RESIN-1354",
    item_name: "Cation Exchange Water Softener Vessel + Brine Tank",
    uom: "Set",
    valuation_rate: 58000,
    default_filter_consumable: true,
    default_technology_type: "Water_Softener",
    default_capacity_m3: 2200,
    default_head_type: "AUTOMATIC",
  },
  {
    erpnext_item_code: "ITEM-PUMP-CNP-CDL4",
    item_name: "CNP CDL4-160 Multistage High-Pressure RO Pump (2.2kW)",
    uom: "Nos",
    valuation_rate: 86000,
  },
  {
    erpnext_item_code: "ITEM-VALVE-RUNXIN-F67C",
    item_name: "Runxin F67C Automatic Backwash Control Head",
    uom: "Nos",
    valuation_rate: 19500,
  },
  {
    erpnext_item_code: "ITEM-DOSING-SEKO-20L",
    item_name: "Antiscalant Dosing Pump + 100L Chemical Tank",
    uom: "Set",
    valuation_rate: 31000,
  },
  {
    erpnext_item_code: "ITEM-METER-VOL-M3",
    item_name: "DN25 Mechanical Totalizer Water Meter (m3)",
    uom: "Nos",
    valuation_rate: 8500,
  },
  {
    erpnext_item_code: "ITEM-SKID-SS304-RO",
    item_name: "SS304 Welded RO Skid Frame + Control Panel",
    uom: "Set",
    valuation_rate: 95000,
  },
  {
    erpnext_item_code: "ITEM-MILK-TANK-500L",
    item_name: "500L Food-Grade SS304 Chilled Milk ATM Tank",
    uom: "Nos",
    valuation_rate: 165000,
  },
];

export const DEFAULT_ASSET_BUILD_TEMPLATES: AssetBuildTemplate[] = [
  {
    template_id: "tpl-ro-1000-commercial",
    template_name: "1000 LPH Commercial RO Bottling Plant",
    system_type: "RO_Plant",
    description: "Standard Purveyor 1,000 LPH RO plant with Auto Sand + Auto Carbon pre-treatment, 2x 4040 RO membranes, antiscalant dosing, and daily m³ camera meter capture.",
    components: [
      {
        line_id: "tpl-c1",
        erpnext_item_code: "ITEM-SKID-SS304-RO",
        item_name: "SS304 Welded RO Skid Frame + Control Panel",
        qty: 1,
        uom: "Set",
        valuation_rate: 95000,
        line_value: 95000,
        is_filter_consumable: false,
        technology_type: "Sand_Multimedia",
        rated_volume_capacity_m3: 1000,
        rated_contaminant_load: null,
        head_type: "MANUAL",
        auto_schedule_mode: "DAILY",
        auto_interval_days: 1,
        auto_cycles_per_interval: 1,
        operator_check_cadence: "WEEKLY",
        backwash_volume_threshold_m3: null,
      },
      {
        line_id: "tpl-c2",
        erpnext_item_code: "ITEM-PUMP-CNP-CDL4",
        item_name: "CNP CDL4-160 Multistage High-Pressure RO Pump (2.2kW)",
        qty: 1,
        uom: "Nos",
        valuation_rate: 86000,
        line_value: 86000,
        is_filter_consumable: false,
        technology_type: "Sand_Multimedia",
        rated_volume_capacity_m3: 1000,
        rated_contaminant_load: null,
        head_type: "MANUAL",
        auto_schedule_mode: "DAILY",
        auto_interval_days: 1,
        auto_cycles_per_interval: 1,
        operator_check_cadence: "WEEKLY",
        backwash_volume_threshold_m3: null,
      },
      {
        line_id: "tpl-c3",
        erpnext_item_code: "ITEM-FRP-SAND-1354",
        item_name: "FRP 1354 Multimedia Silica Sand Vessel",
        qty: 1,
        uom: "Set",
        valuation_rate: 42000,
        line_value: 42000,
        is_filter_consumable: true,
        technology_type: "Sand_Multimedia",
        rated_volume_capacity_m3: 2400,
        rated_contaminant_load: 180,
        head_type: "AUTOMATIC",
        auto_schedule_mode: "DAILY",
        auto_interval_days: 1,
        auto_cycles_per_interval: 1,
        operator_check_cadence: "WEEKLY",
        backwash_volume_threshold_m3: 120,
      },
      {
        line_id: "tpl-c4",
        erpnext_item_code: "ITEM-FRP-GAC-1354",
        item_name: "FRP 1354 Activated Carbon Vessel (Coconut GAC)",
        qty: 1,
        uom: "Set",
        valuation_rate: 48500,
        line_value: 48500,
        is_filter_consumable: true,
        technology_type: "Activated_Carbon",
        rated_volume_capacity_m3: 1800,
        rated_contaminant_load: 95,
        head_type: "AUTOMATIC",
        auto_schedule_mode: "EVERY_N_DAYS",
        auto_interval_days: 3,
        auto_cycles_per_interval: 1,
        operator_check_cadence: "BI_WEEKLY",
        backwash_volume_threshold_m3: 150,
      },
      {
        line_id: "tpl-c5",
        erpnext_item_code: "ITEM-RO-4040-MEMB",
        item_name: "RO Membrane 4040 Brackish Water",
        qty: 2,
        uom: "Nos",
        valuation_rate: 28500,
        line_value: 57000,
        is_filter_consumable: true,
        technology_type: "RO_Membrane",
        rated_volume_capacity_m3: 4500,
        rated_contaminant_load: 320,
        head_type: "MANUAL",
        auto_schedule_mode: "DAILY",
        auto_interval_days: 1,
        auto_cycles_per_interval: 1,
        operator_check_cadence: "WEEKLY",
        backwash_volume_threshold_m3: 400,
      },
      {
        line_id: "tpl-c6",
        erpnext_item_code: "ITEM-DOSING-SEKO-20L",
        item_name: "Antiscalant Dosing Pump + 100L Chemical Tank",
        qty: 1,
        uom: "Set",
        valuation_rate: 31000,
        line_value: 31000,
        is_filter_consumable: false,
        technology_type: "Sand_Multimedia",
        rated_volume_capacity_m3: 1000,
        rated_contaminant_load: null,
        head_type: "MANUAL",
        auto_schedule_mode: "DAILY",
        auto_interval_days: 1,
        auto_cycles_per_interval: 1,
        operator_check_cadence: "WEEKLY",
        backwash_volume_threshold_m3: null,
      },
    ],
    assembly_cost_lines: [
      { cost_id: "tpl-cost-1", label: "Workshop Skid Fabrication & Plumbing", category: "Assembly_Labor", amount: 35000, notes: "SS304 TIG welding & manifold pressure test" },
      { cost_id: "tpl-cost-2", label: "Site Installation, Electrical & Commissioning", category: "Commissioning", amount: 28000, notes: "Includes baseline TDS/flow verification & operator handover" },
    ],
    data_sheet: {
      design_flow_m3h: 1.0,
      recovery_rate_pct: 68,
      operating_pressure_bar: 11.5,
      target_tds_ppm: 45,
      pump_spec: "CNP CDL4-160 • 2.2 kW Multistage SS304",
      power_spec: "415V 3-Phase / 50Hz • 4.2 kW Peak",
      spec_sheet_url: "https://docs.purveyor.co.ke/specs/ro-1000lph-v3.pdf",
      custom_specs: {
        "Pre-Treatment": "1354 Auto Sand + 1354 Auto Carbon + 20in 5u",
        "Membrane Array": "2 x 4040 Brackish TFC",
      },
    },
    operator_checklist: [
      {
        item_id: "tpl-chk-1",
        check_type: "CAMERA_METER_CAPTURE",
        title: "Daily Permeate Water Meter Capture (m³)",
        instructions: "Capture a clear photo of the mechanical totalizer register and confirm the m³ digits before opening dispensing.",
        required: true,
        chemical_name: null,
        tank_capacity_liters: null,
        low_level_alert_pct: null,
        cadence: "DAILY",
        target_min: null,
        target_max: null,
        unit_label: "m³",
      },
      {
        item_id: "tpl-chk-2",
        check_type: "CHEMICAL_TANK_LEVEL",
        title: "Antiscalant Chemical Tank Level Check (PM-05)",
        instructions: "Inspect tank sight-gauge and record remaining % volume. Alert triggers automatically at or below 25%.",
        required: true,
        chemical_name: "RO Antiscalant (Genesys LF)",
        tank_capacity_liters: 50,
        low_level_alert_pct: 25,
        cadence: "DAILY",
        target_min: 25,
        target_max: 100,
        unit_label: "%",
      },
      {
        item_id: "tpl-chk-salt",
        check_type: "VISUAL_PRESSURE",
        title: "Regeneration Salt Available in Brine Tank (PM-06)",
        instructions: "Check for salt bridging and record available regeneration salt (kg). Reorder below 25 kg.",
        required: true,
        chemical_name: null,
        tank_capacity_liters: null,
        low_level_alert_pct: null,
        cadence: "DAILY",
        target_min: 25,
        target_max: 125,
        unit_label: "kg",
      },
      {
        item_id: "tpl-chk-hardness",
        check_type: "VISUAL_PRESSURE",
        title: "Softener Outlet Hardness Test (PM-07)",
        instructions: "Test softener outlet hardness as CaCO3. Alert triggers above 5.0 mg/L.",
        required: true,
        chemical_name: null,
        tank_capacity_liters: null,
        low_level_alert_pct: null,
        cadence: "DAILY",
        target_min: 0,
        target_max: 5,
        unit_label: "mg/L",
      },
      {
        item_id: "tpl-chk-chlorine",
        check_type: "VISUAL_PRESSURE",
        title: "Residual Chlorine Before RO Membranes (PM-08)",
        instructions: "Enter 0 for Not Detected (ND). Critical membrane oxidation alert triggers above 0.05 mg/L.",
        required: true,
        chemical_name: null,
        tank_capacity_liters: null,
        low_level_alert_pct: null,
        cadence: "DAILY",
        target_min: 0,
        target_max: 0.05,
        unit_label: "mg/L",
      },
      {
        item_id: "tpl-chk-dp",
        check_type: "VISUAL_PRESSURE",
        title: "Cartridge Filter Pressure Drop ΔP (PM-09)",
        instructions: "Record differential pressure across 5µm cartridge housing. Replacement assessment triggers at 0.80 bar.",
        required: true,
        chemical_name: null,
        tank_capacity_liters: null,
        low_level_alert_pct: null,
        cadence: "DAILY",
        target_min: 0.1,
        target_max: 0.79,
        unit_label: "bar",
      },
      {
        item_id: "tpl-chk-3",
        check_type: "AUTO_HEAD_VERIFICATION",
        title: "Verify Auto Sand Head Backwash Schedule (PM-10)",
        instructions: "Confirm clock time and DAILY backwash trigger on Runxin F67C head match recommended schedule.",
        required: true,
        chemical_name: null,
        tank_capacity_liters: null,
        low_level_alert_pct: null,
        cadence: "WEEKLY",
        target_min: null,
        target_max: null,
        unit_label: null,
      },
      {
        item_id: "tpl-chk-4",
        check_type: "VISUAL_PRESSURE",
        title: "Operating Pressure & Leak Visual Check (PM-04)",
        instructions: "Verify operating pressure stays between 10 and 13 bar with no high-pressure flange or housing leaks.",
        required: true,
        chemical_name: null,
        tank_capacity_liters: null,
        low_level_alert_pct: null,
        cadence: "DAILY",
        target_min: 10,
        target_max: 13,
        unit_label: "bar",
      },
    ],
  },
  {
    template_id: "tpl-borehole-iron-softener",
    template_name: "Borehole Iron/Manganese + Softener Plant (2 m³/h)",
    system_type: "Iron_Manganese_Plant",
    description: "Dual-stage automatic borehole treatment plant with Iron/Manganese catalytic vessel, cation water softener with brine tank, and chemical oxidation dosing.",
    components: [
      {
        line_id: "tpl-bh-1",
        erpnext_item_code: "ITEM-BIRM-FE-1465",
        item_name: "Iron & Manganese Catalytic Media Vessel 1465",
        qty: 1,
        uom: "Set",
        valuation_rate: 64000,
        line_value: 64000,
        is_filter_consumable: true,
        technology_type: "Iron_Manganese",
        rated_volume_capacity_m3: 3000,
        rated_contaminant_load: 120,
        head_type: "AUTOMATIC",
        auto_schedule_mode: "DAILY",
        auto_interval_days: 1,
        auto_cycles_per_interval: 1,
        operator_check_cadence: "WEEKLY",
        backwash_volume_threshold_m3: 80,
      },
      {
        line_id: "tpl-bh-2",
        erpnext_item_code: "ITEM-SOFT-RESIN-1354",
        item_name: "Cation Exchange Water Softener Vessel + Brine Tank",
        qty: 1,
        uom: "Set",
        valuation_rate: 58000,
        line_value: 58000,
        is_filter_consumable: true,
        technology_type: "Water_Softener",
        rated_volume_capacity_m3: 2200,
        rated_contaminant_load: 250,
        head_type: "AUTOMATIC",
        auto_schedule_mode: "EVERY_N_DAYS",
        auto_interval_days: 3,
        auto_cycles_per_interval: 1,
        operator_check_cadence: "BI_WEEKLY",
        backwash_volume_threshold_m3: 90,
      },
      {
        line_id: "tpl-bh-3",
        erpnext_item_code: "ITEM-METER-VOL-M3",
        item_name: "DN25 Mechanical Totalizer Water Meter (m3)",
        qty: 1,
        uom: "Nos",
        valuation_rate: 8500,
        line_value: 8500,
        is_filter_consumable: false,
        technology_type: "Sand_Multimedia",
        rated_volume_capacity_m3: 1000,
        rated_contaminant_load: null,
        head_type: "MANUAL",
        auto_schedule_mode: "DAILY",
        auto_interval_days: 1,
        auto_cycles_per_interval: 1,
        operator_check_cadence: "WEEKLY",
        backwash_volume_threshold_m3: null,
      },
    ],
    assembly_cost_lines: [
      { cost_id: "tpl-bh-c1", label: "Borehole Interconnect & Auto Valve Programming", category: "Commissioning", amount: 24000, notes: "Configured Runxin backwash & brine regeneration clocks" },
    ],
    data_sheet: {
      design_flow_m3h: 2.0,
      recovery_rate_pct: 92,
      operating_pressure_bar: 3.5,
      target_tds_ppm: 280,
      pump_spec: "2.0 m³/h Borehole Booster Transfer Pump",
      power_spec: "240V Single Phase / 50Hz",
      spec_sheet_url: "",
      custom_specs: { "Iron Target": "< 0.2 mg/L", "Hardness Target": "< 60 mg/L CaCO3" },
    },
    operator_checklist: [
      {
        item_id: "tpl-bh-chk-1",
        check_type: "CHEMICAL_TANK_LEVEL",
        title: "Softener Brine Salt Tank Level Check",
        instructions: "Check pellet salt saturation level inside the 150L brine tank.",
        required: true,
        chemical_name: "Regeneration Brine Salt (NaCl)",
        tank_capacity_liters: 150,
        low_level_alert_pct: 25,
        cadence: "DAILY",
        target_min: 25,
        target_max: 100,
        unit_label: "%",
      },
      {
        item_id: "tpl-bh-chk-2",
        check_type: "CAMERA_METER_CAPTURE",
        title: "Daily Borehole Treated Volume Capture (m³)",
        instructions: "Photograph outlet totalizer register and confirm reading.",
        required: true,
        chemical_name: null,
        tank_capacity_liters: null,
        low_level_alert_pct: null,
        cadence: "DAILY",
        target_min: null,
        target_max: null,
        unit_label: "m³",
      },
      {
        item_id: "tpl-bh-chk-3",
        check_type: "AUTO_HEAD_VERIFICATION",
        title: "Verify Auto Iron & Softener Head Timers",
        instructions: "Check both automatic heads show correct local EAT time and scheduled regeneration days.",
        required: true,
        chemical_name: null,
        tank_capacity_liters: null,
        low_level_alert_pct: null,
        cadence: "WEEKLY",
        target_min: null,
        target_max: null,
        unit_label: null,
      },
    ],
  },
];
