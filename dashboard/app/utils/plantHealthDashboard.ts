export type ConsumableStatus = "HEALTHY" | "MONITOR" | "REORDER" | "REPLACE_SOON";
export type PmTaskStatus = "EACH_SHIFT" | "SCHEDULED" | "OVERDUE" | "REVIEW_REQUIRED" | "MONITOR";

export interface PlantHealthAssetSummary {
  asset_id: string;
  site_name: string;
  rated_capacity_lph: number;
  plant_production_lph: number;
  plant_production_pct: number;
  urgent_attention_count: number;
  reorder_required_count: number;
  pm_overdue_count: number;
  pm_review_required_count: number;
  is_simulated_baseline: boolean;
  updated_at: string;
}

export interface PlantConsumableCard {
  category: string;
  title: string;
  subtitle: string;
  health_pct: number;
  status: ConsumableStatus;
  remaining_label: string;
  remaining_days: number | null;
  current_reading_label: string;
  is_urgent: boolean;
  requires_reorder: boolean;
}

export interface PlantPmTask {
  task_key: string;
  asset_id: string;
  code: string;
  activity: string;
  frequency: string;
  interval_days: number | null;
  responsible: string;
  last_completed_date_iso: string | null;
  next_due_date_iso: string | null;
  observation: string;
  action_basis: string;
  condition_review_required: boolean;
  status: PmTaskStatus;
}

export interface PlantShiftReading {
  reading_id: string;
  asset_id: string;
  date_iso: string;
  shift_code: "AM" | "PM";
  filter_inlet_bar: number;
  filter_outlet_bar: number;
  ro_inlet_bar: number;
  ro_reject_bar: number;
  product_lph: number;
  reject_lph: number;
  feed_conductivity_us_cm: number;
  product_conductivity_us_cm: number;
  temp_c: number;
  chemical_pct: number;
  hardness_mg_l: number;
  chlorine_mg_l: number | null;
  leaks_detected: boolean;
  operator_name: string;
  filter_delta_p_bar: number;
  ro_delta_p_bar: number;
  recovery_pct: number;
  rejection_pct: number;
  normalized_flow_decline_pct: number;
  validation_warnings: string[];
  recorded_at: string;
}

export interface PlantMajorServiceRecord {
  service_id: string;
  asset_id: string;
  date_iso: string;
  service_type: string;
  status: "COMPLETED" | "ASSESSMENT_PENDING";
  trigger_reason: string;
  before_metric: string;
  after_metric: string;
  parts_materials: string;
  technician_name: string;
  verification_notes: string;
}

export interface PlantHealthSnapshot {
  asset_id: string;
  site_name: string;
  rated_capacity_lph: number;
  is_online: boolean;
  review_date_iso: string;
  plant_production_lph: number;
  plant_production_pct: number;
  consumables_tracked_count: number;
  urgent_attention_count: number;
  urgent_attention_summary: string;
  reorder_required_count: number;
  reorder_required_summary: string;
  pm_overdue_count: number;
  pm_review_required_count: number;
  is_simulated_baseline: boolean;
  stock_state: Record<string, unknown>;
  consumables: PlantConsumableCard[];
  pm_tasks: PlantPmTask[];
  shift_readings: PlantShiftReading[];
  service_history: PlantMajorServiceRecord[];
  server_time_utc: string;
}

export interface PlantHealthDashboardPayload {
  data_source: "live" | "preview";
  assets: PlantHealthAssetSummary[];
  snapshot: PlantHealthSnapshot;
}

export function formatConsumableStatusLabel(status: ConsumableStatus): string {
  switch (status) {
    case "REPLACE_SOON":
      return "Replace soon";
    case "REORDER":
      return "Reorder";
    case "MONITOR":
      return "Monitor";
    default:
      return "Healthy";
  }
}

export function formatPmFrequencyLabel(freq: string): string {
  switch (freq) {
    case "EVERY_SHIFT":
      return "Every shift";
    case "DAILY":
      return "Daily";
    case "DAILY_OR_AS_REQUIRED":
      return "Daily / as required";
    case "WEEKLY":
      return "Weekly";
    case "MONTHLY":
      return "Monthly";
    case "CONDITION_BASED":
      return "Condition based";
    default:
      return freq;
  }
}

export function formatPmStatusLabel(status: PmTaskStatus): string {
  switch (status) {
    case "EACH_SHIFT":
      return "Each shift";
    case "OVERDUE":
      return "Overdue";
    case "REVIEW_REQUIRED":
      return "Review required";
    case "MONITOR":
      return "Monitor";
    default:
      return "Scheduled";
  }
}

export function formatServiceTypeLabel(serviceType: string): string {
  switch (serviceType) {
    case "CARTRIDGE_REPLACEMENT":
      return "Cartridge replacement";
    case "MEMBRANE_CIP":
      return "Membrane CIP";
    case "RO_MEMBRANE_REPLACEMENT":
      return "RO membrane replacement";
    case "MEDIA_BACKWASH":
      return "Media filter backwash";
    case "CARBON_CHANGEOUT":
      return "Activated carbon changeout";
    case "RESIN_REGENERATION":
      return "Softener resin service";
    case "UV_LAMP_REPLACEMENT":
      return "UV lamp replacement";
    default:
      return serviceType;
  }
}

export function consumableUnitPrompt(category: string): { label: string; unit: string; hint: string } {
  switch (category) {
    case "CARTRIDGE_FILTERS":
      return { label: "Cartridge ΔP", unit: "bar", hint: "e.g. 0.25 (replace at ≥ 0.80 bar)" };
    case "RO_MEMBRANES":
      return { label: "Membrane salt rejection", unit: "%", hint: "e.g. 98.0" };
    case "ACTIVATED_CARBON":
      return { label: "Residual chlorine before RO", unit: "mg/L", hint: "0 for Not Detected (ND)" };
    case "SOFTENER_RESIN":
      return { label: "Softener outlet hardness", unit: "mg/L CaCO3", hint: "e.g. 2.0 (limit ≤ 5)" };
    case "ANTISCALANT":
      return { label: "Antiscalant tank level", unit: "litres", hint: "e.g. 45 (50 L tank)" };
    case "REGENERATION_SALT":
      return { label: "Regeneration salt stock", unit: "kg", hint: "e.g. 100 (125 kg capacity)" };
    case "UV_LAMP":
      return { label: "UV lamp operating hours", unit: "hours", hint: "e.g. 3240 (rated 9000 h)" };
    default:
      return { label: "Multimedia filter ΔP", unit: "bar", hint: "e.g. 0.25" };
  }
}

export function buildPreviewPlantHealthPayload(assetId = "RO-1000-001"): PlantHealthDashboardPayload {
  const cleanId = assetId.trim() || "RO-1000-001";
  const today = new Date().toISOString().slice(0, 10);
  const snapshot: PlantHealthSnapshot = {
    asset_id: cleanId,
    site_name: "Demo plant",
    rated_capacity_lph: 1000,
    is_online: true,
    review_date_iso: today,
    plant_production_lph: 985,
    plant_production_pct: 98.5,
    consumables_tracked_count: 8,
    urgent_attention_count: 2,
    urgent_attention_summary: "Cartridge and salt",
    reorder_required_count: 2,
    reorder_required_summary: "Antiscalant and salt",
    pm_overdue_count: 2,
    pm_review_required_count: 3,
    is_simulated_baseline: true,
    stock_state: {},
    consumables: [
      {
        category: "CARTRIDGE_FILTERS",
        title: "Cartridge filters",
        subtitle: "Differential pressure",
        health_pct: 18,
        status: "REPLACE_SOON",
        remaining_label: "~4 days remaining",
        remaining_days: 4,
        current_reading_label: "Current reading: 0.85 bar",
        is_urgent: true,
        requires_reorder: false,
      },
      {
        category: "RO_MEMBRANES",
        title: "RO membranes",
        subtitle: "Normalized performance",
        health_pct: 72,
        status: "HEALTHY",
        remaining_label: "Condition based",
        remaining_days: null,
        current_reading_label: "Current reading: 98% rejection",
        is_urgent: false,
        requires_reorder: false,
      },
      {
        category: "ACTIVATED_CARBON",
        title: "Activated carbon",
        subtitle: "Capacity & chlorine",
        health_pct: 34,
        status: "MONITOR",
        remaining_label: "~21 days remaining",
        remaining_days: 21,
        current_reading_label: "Current reading: Chlorine not detected",
        is_urgent: false,
        requires_reorder: false,
      },
      {
        category: "SOFTENER_RESIN",
        title: "Softener resin",
        subtitle: "Exchange capacity",
        health_pct: 85,
        status: "HEALTHY",
        remaining_label: "~150 days remaining",
        remaining_days: 150,
        current_reading_label: "Current reading: 2 mg/L hardness",
        is_urgent: false,
        requires_reorder: false,
      },
      {
        category: "ANTISCALANT",
        title: "Antiscalant",
        subtitle: "Chemical consumption",
        health_pct: 24,
        status: "REORDER",
        remaining_label: "~6 days remaining",
        remaining_days: 6,
        current_reading_label: "Current reading: 12 litres",
        is_urgent: false,
        requires_reorder: true,
      },
      {
        category: "REGENERATION_SALT",
        title: "Regeneration salt",
        subtitle: "Salt consumption",
        health_pct: 12,
        status: "REORDER",
        remaining_label: "~3 days remaining",
        remaining_days: 3,
        current_reading_label: "Current reading: 15 kg",
        is_urgent: true,
        requires_reorder: true,
      },
      {
        category: "UV_LAMP",
        title: "UV lamp",
        subtitle: "Operating hours",
        health_pct: 64,
        status: "HEALTHY",
        remaining_label: "~180 days remaining",
        remaining_days: 180,
        current_reading_label: "Current reading: 3,240 hours used",
        is_urgent: false,
        requires_reorder: false,
      },
      {
        category: "MULTIMEDIA_FILTER",
        title: "Multimedia filter",
        subtitle: "Media condition",
        health_pct: 81,
        status: "HEALTHY",
        remaining_label: "Condition based",
        remaining_days: null,
        current_reading_label: "Current reading: 0.25 bar ΔP",
        is_urgent: false,
        requires_reorder: false,
      },
    ],
    pm_tasks: [
      {
        task_key: `${cleanId}::PM-01`,
        asset_id: cleanId,
        code: "PM-01",
        activity: "Record pressure readings",
        frequency: "EVERY_SHIFT",
        interval_days: null,
        responsible: "OPERATOR",
        last_completed_date_iso: today,
        next_due_date_iso: null,
        observation: "Feed 2.5 bar; RO 10.2 bar",
        action_basis: "Compare with commissioning limits",
        condition_review_required: false,
        status: "EACH_SHIFT",
      },
      {
        task_key: `${cleanId}::PM-11`,
        asset_id: cleanId,
        code: "PM-11",
        activity: "Inspect chemical dosing pump",
        frequency: "WEEKLY",
        interval_days: 7,
        responsible: "TECHNICIAN",
        last_completed_date_iso: today,
        next_due_date_iso: today,
        observation: "Primed; no leaks",
        action_basis: "Verify dosing rate",
        condition_review_required: false,
        status: "OVERDUE",
      },
      {
        task_key: `${cleanId}::PM-16`,
        asset_id: cleanId,
        code: "PM-16",
        activity: "Replace cartridge filters",
        frequency: "CONDITION_BASED",
        interval_days: null,
        responsible: "TECHNICIAN",
        last_completed_date_iso: today,
        next_due_date_iso: null,
        observation: "0.8 bar differential",
        action_basis: "Replace at approved differential limit",
        condition_review_required: true,
        status: "REVIEW_REQUIRED",
      },
    ],
    shift_readings: [
      {
        reading_id: "preview-1",
        asset_id: cleanId,
        date_iso: today,
        shift_code: "PM",
        filter_inlet_bar: 2.5,
        filter_outlet_bar: 2.2,
        ro_inlet_bar: 10.2,
        ro_reject_bar: 9.7,
        product_lph: 961,
        reject_lph: 750,
        feed_conductivity_us_cm: 663,
        product_conductivity_us_cm: 14.3,
        temp_c: 25,
        chemical_pct: 52,
        hardness_mg_l: 2,
        chlorine_mg_l: null,
        leaks_detected: false,
        operator_name: "Operator B",
        filter_delta_p_bar: 0.3,
        ro_delta_p_bar: 0.5,
        recovery_pct: 56.2,
        rejection_pct: 97.8,
        normalized_flow_decline_pct: 3.9,
        validation_warnings: [],
        recorded_at: new Date().toISOString(),
      },
    ],
    service_history: [
      {
        service_id: "preview-svc-1",
        asset_id: cleanId,
        date_iso: today,
        service_type: "CARTRIDGE_REPLACEMENT",
        status: "ASSESSMENT_PENDING",
        trigger_reason: "Differential trending upward",
        before_metric: "0.8 bar",
        after_metric: "",
        parts_materials: "",
        technician_name: "Technician A",
        verification_notes: "Confirm site limit",
      },
    ],
    server_time_utc: new Date().toISOString(),
  };

  return {
    data_source: "preview",
    assets: [
      {
        asset_id: cleanId,
        site_name: "Demo plant",
        rated_capacity_lph: 1000,
        plant_production_lph: 985,
        plant_production_pct: 98.5,
        urgent_attention_count: 2,
        reorder_required_count: 2,
        pm_overdue_count: 2,
        pm_review_required_count: 3,
        is_simulated_baseline: true,
        updated_at: new Date().toISOString(),
      },
    ],
    snapshot,
  };
}
