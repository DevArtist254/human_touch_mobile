export interface SingleAssetSummaryOption {
  asset_id: string;
  asset_name: string;
  system_type: string;
  client_name: string;
  site_name: string;
  status: string;
  total_value_kes: number;
}

export interface SelectedAssetProfile {
  asset_id: string;
  build_id: string | null;
  build_code: string;
  asset_name: string;
  system_type: string;
  client_name: string;
  site_name: string;
  site_location: string;
  status: string;
  channel_handle: string;
  erpnext_bom_id: string;
  erpnext_asset_id: string;
  geofence_radius_m: number;
  qr_contacts_count: number;
  components_count: number;
  operator_checklist_count: number;
  components_value_kes: number;
  assembly_cost_kes: number;
  total_value_kes: number;
  data_sheet: {
    design_flow_m3h?: number | null;
    recovery_rate_pct?: number | null;
    operating_pressure_bar?: number | null;
    target_tds_ppm?: number | null;
    pump_spec?: string;
    power_spec?: string;
    spec_sheet_url?: string;
    custom_specs?: Record<string, string>;
  };
}

export interface SingleAssetKpis {
  period_volume_m3: number;
  cumulative_volume_m3: number;
  avg_daily_volume_m3: number;
  captures_count: number;
  verified_captures_pct: number;
  highest_consumed_pct: number;
  lowest_rul_pct_remaining: number;
  lowest_rul_days: number | null;
  lowest_rul_unit_name: string;
  filter_units_count: number;
  backwash_due_count: number;
  maintenance_spend_kes: number;
  period_maintenance_spend_kes: number;
  job_cards_count: number;
  active_service_hours: number;
  maintenance_to_value_pct: number;
  open_alerts_count: number;
  open_prompts_count: number;
  critical_alerts_count: number;
  latest_effluent_tds_ppm: number | null;
  latest_turbidity_ntu: number | null;
}

export interface DailyVolumePoint {
  bucket_key: string;
  date: string;
  volume_m3: number;
  captures_count: number;
  avg_flow_m3h: number | null;
  effluent_tds_ppm: number | null;
}

export interface AssetFilterUnitRow {
  unit_id: string;
  unit_name: string;
  technology_type: string;
  head_type: string;
  cumulative_volume_m3: number;
  rated_capacity_m3: number;
  consumed_pct: number;
  rul_remaining_m3: number;
  rul_estimated_days: number | null;
  lifecycle_status: string;
  recovery_status: string;
  backwash_required: boolean;
  backwash_cycle_count: number;
  latest_delta_p_bar: number | null;
  max_delta_p_bar: number;
  replacement_part_item_code: string;
  auto_schedule_summary: string;
}

export interface AssetCostBreakdownRow {
  key: string;
  label: string;
  amount_kes: number;
  share_pct: number;
  note: string;
}

export interface AssetJobCardRow {
  id: string;
  job_card_no: string;
  title: string;
  assigned_technician: string;
  status: string;
  active_hours: number;
  total_kes: number;
  created_at: string;
}

export interface AssetAlertPromptRow {
  id: string;
  kind: "PROMPT" | "ALERT" | string;
  severity: "INFO" | "WARNING" | "CRITICAL" | string;
  title: string;
  message: string;
  status: string;
  created_at: string;
}

export interface AssetChannelMessageRow {
  message_id: string;
  sender_name: string;
  sender_role: string;
  message_type: string;
  body: string;
  created_at: string;
}

export interface SingleAssetAnalyticsPayload {
  data_source: "live" | "seed_fallback";
  has_live_data?: boolean;
  currency: string;
  window_days: number;
  available_assets: SingleAssetSummaryOption[];
  selected_asset: SelectedAssetProfile | null;
  kpis: SingleAssetKpis;
  daily_volume: DailyVolumePoint[];
  filter_units: AssetFilterUnitRow[];
  cost_breakdown: AssetCostBreakdownRow[];
  recent_job_cards: AssetJobCardRow[];
  alerts_and_prompts: AssetAlertPromptRow[];
  recent_channel_messages: AssetChannelMessageRow[];
  server_time_utc: string;
}

export function formatAssetKes(amount: number): string {
  const num = Number(amount) || 0;
  return `KES ${num.toLocaleString("en-KE", {
    minimumFractionDigits: 2,
    maximumFractionDigits: 2,
  })}`;
}

export function formatAssetSystemLabel(systemType?: string | null): string {
  const labels: Record<string, string> = {
    RO_Plant: "RO Plant",
    UF_System: "UF System",
    Milk_ATM: "Milk ATM",
    Borehole_Purifier: "Borehole Purifier",
    Iron_Manganese_Plant: "Iron / Manganese Plant",
    Softener_Plant: "Softener Plant",
    Custom: "Custom System",
  };
  const key = String(systemType || "Custom").trim();
  return labels[key] || key.replace(/_/g, " ");
}

export function formatFilterTechLabel(tech?: string | null): string {
  const labels: Record<string, string> = {
    Sand_Multimedia: "Sand / Multimedia",
    Activated_Carbon: "Activated Carbon",
    Sediment_Cartridge: "Sediment Cartridge",
    RO_Membrane: "RO Membrane",
    Iron_Manganese: "Iron / Manganese",
    Water_Softener: "Water Softener",
  };
  const key = String(tech || "Sand_Multimedia").trim();
  return labels[key] || key.replace(/_/g, " ");
}

interface SeedProfileSpec {
  profile: SelectedAssetProfile;
  dailyBaseM3: number;
  tdsTarget: number;
  turbidity: number;
  filterUnits: AssetFilterUnitRow[];
  costs: { consumables: number; upwardAdj: number; labor: number; workDone: number; transport: number; hours: number };
  jobs: AssetJobCardRow[];
  alerts: AssetAlertPromptRow[];
  messages: AssetChannelMessageRow[];
}

const SEED_ASSET_PROFILES: Record<string, SeedProfileSpec> = {
  "RO-PLANT-01": {
    profile: {
      asset_id: "RO-PLANT-01",
      build_id: "build-seed-ro-limuru-01",
      build_code: "BLD-RO-LIMURU-01",
      asset_name: "Commercial RO Bottling Plant 1000 LPH (Line 1)",
      system_type: "RO_Plant",
      client_name: "Highlands Dairy Ltd",
      site_name: "Limuru Bottling Plant",
      site_location: "Limuru Industrial Park, Gate B",
      status: "Commissioned",
      channel_handle: "#asset-RO-PLANT-01",
      erpnext_bom_id: "BOM-RO-PLANT-01-001",
      erpnext_asset_id: "ACC-ASS-2026-0014",
      geofence_radius_m: 200,
      qr_contacts_count: 2,
      components_count: 6,
      operator_checklist_count: 4,
      components_value_kes: 359500,
      assembly_cost_kes: 63000,
      total_value_kes: 422500,
      data_sheet: {
        design_flow_m3h: 1.0,
        recovery_rate_pct: 68,
        operating_pressure_bar: 11.5,
        target_tds_ppm: 45,
        pump_spec: "CNP CDL4-160 • 2.2 kW Multistage SS304",
        power_spec: "415V 3-Phase / 50Hz • 4.2 kW Peak",
        custom_specs: {
          "Pre-Treatment": "1354 Auto Sand + 1354 Auto Carbon + 20in 5u",
          "Membrane Array": "2 x 4040 Brackish TFC",
        },
      },
    },
    dailyBaseM3: 14.8,
    tdsTarget: 39,
    turbidity: 0.24,
    filterUnits: [
      {
        unit_id: "fu-ro01-gac",
        unit_name: "FRP 1354 Activated Carbon Vessel (GAC)",
        technology_type: "Activated_Carbon",
        head_type: "AUTOMATIC",
        cumulative_volume_m3: 1512,
        rated_capacity_m3: 1800,
        consumed_pct: 84.0,
        rul_remaining_m3: 288,
        rul_estimated_days: 19,
        lifecycle_status: "Warning",
        recovery_status: "MONITOR",
        backwash_required: false,
        backwash_cycle_count: 41,
        latest_delta_p_bar: 0.9,
        max_delta_p_bar: 1.5,
        replacement_part_item_code: "ITEM-FRP-GAC-1354",
        auto_schedule_summary: "Auto Every 3d (1x)",
      },
      {
        unit_id: "fu-ro01-sand",
        unit_name: "FRP 1354 Multimedia Silica Sand Vessel",
        technology_type: "Sand_Multimedia",
        head_type: "AUTOMATIC",
        cumulative_volume_m3: 1480,
        rated_capacity_m3: 2400,
        consumed_pct: 61.7,
        rul_remaining_m3: 920,
        rul_estimated_days: 62,
        lifecycle_status: "Healthy",
        recovery_status: "HEALTHY",
        backwash_required: false,
        backwash_cycle_count: 88,
        latest_delta_p_bar: 0.55,
        max_delta_p_bar: 1.5,
        replacement_part_item_code: "ITEM-FRP-SAND-1354",
        auto_schedule_summary: "Auto Daily (1x/day)",
      },
      {
        unit_id: "fu-ro01-memb",
        unit_name: "RO Membrane Array (2 x 4040 Brackish)",
        technology_type: "RO_Membrane",
        head_type: "MANUAL",
        cumulative_volume_m3: 2070,
        rated_capacity_m3: 4500,
        consumed_pct: 46.0,
        rul_remaining_m3: 2430,
        rul_estimated_days: 164,
        lifecycle_status: "Healthy",
        recovery_status: "HEALTHY",
        backwash_required: false,
        backwash_cycle_count: 6,
        latest_delta_p_bar: 0.7,
        max_delta_p_bar: 1.8,
        replacement_part_item_code: "ITEM-RO-4040-MEMB",
        auto_schedule_summary: "Manual CIP / Flush",
      },
    ],
    costs: { consumables: 28500, upwardAdj: 4200, labor: 16500, workDone: 19000, transport: 9000, hours: 7.5 },
    jobs: [
      {
        id: "jc-ro01-1",
        job_card_no: "JC-2026-0142",
        title: "Quarterly RO Membrane CIP & Pre-Filter Cartridge Swap",
        assigned_technician: "James Kamau",
        status: "Completed",
        active_hours: 4.5,
        total_kes: 44500,
        created_at: "2026-07-04T08:15:00Z",
      },
      {
        id: "jc-ro01-2",
        job_card_no: "JC-2026-0119",
        title: "Antiscalant Dosing Calibration & Auto-Head Clock Check",
        assigned_technician: "Faith Wambui",
        status: "Completed",
        active_hours: 3.0,
        total_kes: 28500,
        created_at: "2026-06-21T10:30:00Z",
      },
    ],
    alerts: [
      {
        id: "prm-ro01-1",
        kind: "PROMPT",
        severity: "WARNING",
        title: "Activated Carbon Media Approaching 85% Rated Capacity",
        message: "FRP 1354 GAC vessel reached 84% (1,512 / 1,800 m³). Estimated 19 days remaining — schedule coconut GAC re-bedding.",
        status: "OPEN",
        created_at: "2026-07-09T11:20:00Z",
      },
      {
        id: "alt-ro01-2",
        kind: "ALERT",
        severity: "INFO",
        title: "Weekly Auto-Sand Head Verification Logged",
        message: "Operator Grace Wanjiku confirmed Runxin F67C daily 02:00 EAT backwash schedule.",
        status: "ACTIVE",
        created_at: "2026-07-08T06:45:00Z",
      },
    ],
    messages: [
      {
        message_id: "msg-ro01-1",
        sender_name: "Grace Wanjiku",
        sender_role: "Operator",
        message_type: "METER_LOG",
        body: "Morning totalizer photo captured: 2,070.4 m³ (+15.1 m³ since yesterday). Permeate TDS 39 ppm.",
        created_at: "2026-07-10T06:15:00Z",
      },
      {
        message_id: "msg-ro01-2",
        sender_name: "James Kamau",
        sender_role: "Technician",
        message_type: "TEXT",
        body: "Pre-ordered 50kg Coconut GAC media bag via Inventory Manager for next week's scheduled re-bed.",
        created_at: "2026-07-09T14:30:00Z",
      },
    ],
  },
  "BH-RUIRU-02": {
    profile: {
      asset_id: "BH-RUIRU-02",
      build_id: "build-seed-bh-ruiru-02",
      build_code: "BLD-BH-RUIRU-02",
      asset_name: "Borehole Iron/Manganese + Softener Plant (2 m³/h)",
      system_type: "Iron_Manganese_Plant",
      client_name: "Ruiru Springs Bottlers",
      site_name: "Ruiru Main Bottling Hall",
      site_location: "Eastern Bypass, Ruiru Plot 22",
      status: "Commissioned",
      channel_handle: "#asset-BH-RUIRU-02",
      erpnext_bom_id: "BOM-BH-RUIRU-02-001",
      erpnext_asset_id: "ACC-ASS-2026-0019",
      geofence_radius_m: 250,
      qr_contacts_count: 1,
      components_count: 4,
      operator_checklist_count: 3,
      components_value_kes: 216500,
      assembly_cost_kes: 44000,
      total_value_kes: 260500,
      data_sheet: {
        design_flow_m3h: 2.0,
        recovery_rate_pct: 92,
        operating_pressure_bar: 3.5,
        target_tds_ppm: 280,
        pump_spec: "2.0 m³/h Borehole Booster Transfer Pump",
        power_spec: "240V Single Phase / 50Hz",
        custom_specs: { "Iron Target": "< 0.2 mg/L", "Hardness Target": "< 60 mg/L CaCO3" },
      },
    },
    dailyBaseM3: 24.5,
    tdsTarget: 262,
    turbidity: 0.42,
    filterUnits: [
      {
        unit_id: "fu-bh02-iron",
        unit_name: "Iron & Manganese Catalytic Vessel 1465",
        technology_type: "Iron_Manganese",
        head_type: "AUTOMATIC",
        cumulative_volume_m3: 2760,
        rated_capacity_m3: 3000,
        consumed_pct: 92.0,
        rul_remaining_m3: 240,
        rul_estimated_days: 10,
        lifecycle_status: "Critical",
        recovery_status: "DEGRADED",
        backwash_required: true,
        backwash_cycle_count: 112,
        latest_delta_p_bar: 1.38,
        max_delta_p_bar: 1.5,
        replacement_part_item_code: "ITEM-BIRM-FE-1465",
        auto_schedule_summary: "Auto Daily (1x/day)",
      },
      {
        unit_id: "fu-bh02-soft",
        unit_name: "Cation Water Softener + Brine Tank",
        technology_type: "Water_Softener",
        head_type: "AUTOMATIC",
        cumulative_volume_m3: 1540,
        rated_capacity_m3: 2200,
        consumed_pct: 70.0,
        rul_remaining_m3: 660,
        rul_estimated_days: 27,
        lifecycle_status: "Healthy",
        recovery_status: "HEALTHY",
        backwash_required: false,
        backwash_cycle_count: 54,
        latest_delta_p_bar: 0.6,
        max_delta_p_bar: 1.5,
        replacement_part_item_code: "ITEM-SOFT-RESIN-1354",
        auto_schedule_summary: "Auto Every 3d (1x)",
      },
    ],
    costs: { consumables: 19500, upwardAdj: 2800, labor: 12000, workDone: 11000, transport: 6500, hours: 5.5 },
    jobs: [
      {
        id: "jc-bh02-1",
        job_card_no: "JC-2026-0138",
        title: "Brine Valve Cleaning & Iron Oxidation Check",
        assigned_technician: "Samuel Otieno",
        status: "Completed",
        active_hours: 3.5,
        total_kes: 31500,
        created_at: "2026-07-02T09:10:00Z",
      },
      {
        id: "jc-bh02-2",
        job_card_no: "JC-2026-0148",
        title: "Emergency Birm Media Backwash & Differential Pressure Inspection",
        assigned_technician: "Samuel Otieno",
        status: "Dispatched",
        active_hours: 2.0,
        total_kes: 17500,
        created_at: "2026-07-09T16:05:00Z",
      },
    ],
    alerts: [
      {
        id: "prm-bh02-1",
        kind: "PROMPT",
        severity: "CRITICAL",
        title: "Iron/Manganese Media Above 90% Capacity + Elevated ΔP (1.38 bar)",
        message: "Vessel 1465 at 92% rated volume with only ~10 days RUL. Recommend dispatching full media replacement Job Card.",
        status: "OPEN",
        created_at: "2026-07-09T15:50:00Z",
      },
    ],
    messages: [
      {
        message_id: "msg-bh02-1",
        sender_name: "Joseph Njoroge",
        sender_role: "Operator",
        message_type: "TEXT",
        body: "Brine tank salt topped up to 85%. Outlet pressure dropped slightly before backwash.",
        created_at: "2026-07-09T13:05:00Z",
      },
    ],
  },
  "MILK-ATM-03": {
    profile: {
      asset_id: "MILK-ATM-03",
      build_id: "build-seed-milk-westlands-03",
      build_code: "BLD-MILK-WESTLANDS-03",
      asset_name: "500L Chilled Milk ATM + UV Polishing Skid",
      system_type: "Milk_ATM",
      client_name: "Green Valley Creameries",
      site_name: "Westlands Retail Kiosk",
      site_location: "Westlands Commercial Centre, Nairobi",
      status: "Commissioned",
      channel_handle: "#asset-MILK-ATM-03",
      erpnext_bom_id: "BOM-MILK-ATM-03-001",
      erpnext_asset_id: "ACC-ASS-2026-0023",
      geofence_radius_m: 150,
      qr_contacts_count: 1,
      components_count: 3,
      operator_checklist_count: 3,
      components_value_kes: 175000,
      assembly_cost_kes: 22000,
      total_value_kes: 197000,
      data_sheet: {
        design_flow_m3h: 0.4,
        recovery_rate_pct: 98,
        operating_pressure_bar: 2.2,
        target_tds_ppm: 120,
        pump_spec: "Food-Grade SS316 Sanitary Dispensing Pump",
        power_spec: "240V Single Phase • 1.4 kW Chiller",
        custom_specs: { "Holding Temp": "2.5°C – 4.0°C", "CIP Cycle": "Daily Hot Caustic Rinse" },
      },
    },
    dailyBaseM3: 1.8,
    tdsTarget: 112,
    turbidity: 0.18,
    filterUnits: [
      {
        unit_id: "fu-milk03-sed",
        unit_name: '20" Jumbo 5-Micron Rinse Water Cartridge',
        technology_type: "Sediment_Cartridge",
        head_type: "MANUAL",
        cumulative_volume_m3: 248,
        rated_capacity_m3: 450,
        consumed_pct: 55.1,
        rul_remaining_m3: 202,
        rul_estimated_days: 112,
        lifecycle_status: "Healthy",
        recovery_status: "HEALTHY",
        backwash_required: false,
        backwash_cycle_count: 0,
        latest_delta_p_bar: 0.3,
        max_delta_p_bar: 1.2,
        replacement_part_item_code: "ITEM-SED-20J-5M",
        auto_schedule_summary: "Manual cartridge swap",
      },
    ],
    costs: { consumables: 4500, upwardAdj: 600, labor: 5500, workDone: 6000, transport: 2500, hours: 2.5 },
    jobs: [
      {
        id: "jc-milk03-1",
        job_card_no: "JC-2026-0131",
        title: "Chiller Thermostat Calibration & Sanitary Seal Audit",
        assigned_technician: "Faith Wambui",
        status: "Completed",
        active_hours: 2.5,
        total_kes: 18500,
        created_at: "2026-06-29T11:45:00Z",
      },
    ],
    alerts: [
      {
        id: "alt-milk03-1",
        kind: "ALERT",
        severity: "INFO",
        title: "Daily CIP & Chiller Temperature Verified (3.2°C)",
        message: "Beatrice Mutua signed off daily sanitization checklist within geofence.",
        status: "ACTIVE",
        created_at: "2026-07-10T07:10:00Z",
      },
    ],
    messages: [
      {
        message_id: "msg-milk03-1",
        sender_name: "Beatrice Mutua",
        sender_role: "Client_Signer",
        message_type: "TEXT",
        body: "Chiller holding steady at 3.2°C all morning after calibration.",
        created_at: "2026-07-10T07:12:00Z",
      },
    ],
  },
  "UF-NAKURU-04": {
    profile: {
      asset_id: "UF-NAKURU-04",
      build_id: "build-seed-uf-nakuru-04",
      build_code: "BLD-UF-NAKURU-04",
      asset_name: "Ultrafiltration Beverage Prep Skid (1500 LPH)",
      system_type: "UF_System",
      client_name: "Rift Valley Juices Ltd",
      site_name: "Nakuru Processing Plant",
      site_location: "Nakuru Industrial Area, Plot 8",
      status: "Commissioned",
      channel_handle: "#asset-UF-NAKURU-04",
      erpnext_bom_id: "BOM-UF-NAKURU-04-001",
      erpnext_asset_id: "ACC-ASS-2026-0027",
      geofence_radius_m: 250,
      qr_contacts_count: 2,
      components_count: 5,
      operator_checklist_count: 4,
      components_value_kes: 294000,
      assembly_cost_kes: 48500,
      total_value_kes: 342500,
      data_sheet: {
        design_flow_m3h: 1.5,
        recovery_rate_pct: 94,
        operating_pressure_bar: 2.8,
        target_tds_ppm: 185,
        pump_spec: "1.5 kW SS304 Sanitary Feed Pump",
        power_spec: "415V 3-Phase / 50Hz",
        custom_specs: { "UF Cutoff": "0.02 Micron Hollow Fiber" },
      },
    },
    dailyBaseM3: 19.2,
    tdsTarget: 178,
    turbidity: 0.15,
    filterUnits: [
      {
        unit_id: "fu-uf04-sand",
        unit_name: "FRP 1354 Multimedia Sand Vessel",
        technology_type: "Sand_Multimedia",
        head_type: "AUTOMATIC",
        cumulative_volume_m3: 1872,
        rated_capacity_m3: 2400,
        consumed_pct: 78.0,
        rul_remaining_m3: 528,
        rul_estimated_days: 28,
        lifecycle_status: "Healthy",
        recovery_status: "HEALTHY",
        backwash_required: false,
        backwash_cycle_count: 74,
        latest_delta_p_bar: 0.72,
        max_delta_p_bar: 1.5,
        replacement_part_item_code: "ITEM-FRP-SAND-1354",
        auto_schedule_summary: "Auto Daily (1x/day)",
      },
      {
        unit_id: "fu-uf04-gac",
        unit_name: "FRP 1354 Activated Carbon Vessel",
        technology_type: "Activated_Carbon",
        head_type: "AUTOMATIC",
        cumulative_volume_m3: 1314,
        rated_capacity_m3: 1800,
        consumed_pct: 73.0,
        rul_remaining_m3: 486,
        rul_estimated_days: 25,
        lifecycle_status: "Healthy",
        recovery_status: "HEALTHY",
        backwash_required: false,
        backwash_cycle_count: 35,
        latest_delta_p_bar: 0.64,
        max_delta_p_bar: 1.5,
        replacement_part_item_code: "ITEM-FRP-GAC-1354",
        auto_schedule_summary: "Auto Every 3d (1x)",
      },
    ],
    costs: { consumables: 15000, upwardAdj: 2100, labor: 14000, workDone: 13500, transport: 9500, hours: 6.0 },
    jobs: [
      {
        id: "jc-uf04-1",
        job_card_no: "JC-2026-0134",
        title: "UF Hollow-Fiber Chemically Enhanced Backwash (CEB)",
        assigned_technician: "James Kamau",
        status: "Completed",
        active_hours: 6.0,
        total_kes: 52000,
        created_at: "2026-06-27T08:00:00Z",
      },
    ],
    alerts: [],
    messages: [
      {
        message_id: "msg-uf04-1",
        sender_name: "James Kamau",
        sender_role: "Technician",
        message_type: "TEXT",
        body: "Post-CEB turbidity stabilized at 0.15 NTU with full flux recovery.",
        created_at: "2026-06-27T15:20:00Z",
      },
    ],
  },
};

export function buildSeedSingleAssetAnalytics({
  assetId,
  days = 30,
}: {
  assetId?: string;
  days?: number;
} = {}): SingleAssetAnalyticsPayload {
  const windowDays = Math.max(7, Math.min(Number(days) || 30, 90));
  const availableAssets: SingleAssetSummaryOption[] = Object.values(SEED_ASSET_PROFILES).map(
    ({ profile }) => ({
      asset_id: profile.asset_id,
      asset_name: profile.asset_name,
      system_type: profile.system_type,
      client_name: profile.client_name,
      site_name: profile.site_name,
      status: profile.status,
      total_value_kes: profile.total_value_kes,
    }),
  );

  const selectedKey =
    assetId && SEED_ASSET_PROFILES[assetId] ? assetId : "RO-PLANT-01";
  const spec = SEED_ASSET_PROFILES[selectedKey]!;

  // Generate deterministic daily production series over the chosen window
  const pointsCount = Math.min(windowDays, 14);
  const stepDays = Math.max(1, Math.floor(windowDays / pointsCount));
  const dailyVolume: DailyVolumePoint[] = [];
  let periodVolume = 0;
  const baseDate = new Date("2026-07-10T00:00:00Z");

  for (let i = pointsCount - 1; i >= 0; i--) {
    const dt = new Date(baseDate.getTime() - i * stepDays * 86_400_000);
    const wave = 0.86 + (((i * 7 + selectedKey.length * 3) % 9) * 0.035);
    const vol = Math.round(spec.dailyBaseM3 * stepDays * wave * 10) / 10;
    periodVolume += vol;
    dailyVolume.push({
      bucket_key: dt.toISOString().slice(0, 10),
      date: dt.toLocaleDateString("en-KE", { day: "2-digit", month: "short" }),
      volume_m3: vol,
      captures_count: stepDays,
      avg_flow_m3h: spec.profile.data_sheet.design_flow_m3h ?? 1.0,
      effluent_tds_ppm: Math.round(spec.tdsTarget + ((i % 3) - 1) * 2),
    });
  }

  const mostCritical = [...spec.filterUnits].sort((a, b) => b.consumed_pct - a.consumed_pct)[0];
  const totalSpend =
    spec.costs.consumables + spec.costs.labor + spec.costs.workDone + spec.costs.transport;
  const denom = totalSpend || 1;

  const costBreakdown: AssetCostBreakdownRow[] = [
    {
      key: "consumables",
      label: "Consumables & Replacement Media",
      amount_kes: spec.costs.consumables,
      share_pct: Math.round((spec.costs.consumables / denom) * 1000) / 10,
      note: `Includes ${formatAssetKes(spec.costs.upwardAdj)} dashboard upward adjustment`,
    },
    {
      key: "work_done",
      label: "Work Done & Service Rates",
      amount_kes: spec.costs.workDone,
      share_pct: Math.round((spec.costs.workDone / denom) * 1000) / 10,
      note: "Billable line items (excl. Warranty/AMC)",
    },
    {
      key: "labor",
      label: "On-Site Technician Time",
      amount_kes: spec.costs.labor,
      share_pct: Math.round((spec.costs.labor / denom) * 1000) / 10,
      note: `${spec.costs.hours} verified active hours`,
    },
    {
      key: "transport",
      label: "Site Transport (Range-Enforced)",
      amount_kes: spec.costs.transport,
      share_pct: Math.round((spec.costs.transport / denom) * 1000) / 10,
      note: `Across ${spec.jobs.length} job card(s)`,
    },
  ];

  const cumulativeVolume = Math.max(
    ...spec.filterUnits.map((u) => u.cumulative_volume_m3),
    periodVolume,
  );

  return {
    data_source: "seed_fallback",
    currency: "KES",
    window_days: windowDays,
    available_assets: availableAssets,
    selected_asset: spec.profile,
    kpis: {
      period_volume_m3: Math.round(periodVolume * 10) / 10,
      cumulative_volume_m3: Math.round(cumulativeVolume * 10) / 10,
      avg_daily_volume_m3: Math.round((periodVolume / windowDays) * 10) / 10,
      captures_count: windowDays,
      verified_captures_pct: 96.7,
      highest_consumed_pct: mostCritical?.consumed_pct ?? 0,
      lowest_rul_pct_remaining: Math.round((100 - (mostCritical?.consumed_pct ?? 0)) * 10) / 10,
      lowest_rul_days: mostCritical?.rul_estimated_days ?? null,
      lowest_rul_unit_name: mostCritical?.unit_name ?? "No tracked filters",
      filter_units_count: spec.filterUnits.length,
      backwash_due_count: spec.filterUnits.filter((u) => u.backwash_required).length,
      maintenance_spend_kes: totalSpend,
      period_maintenance_spend_kes: totalSpend,
      job_cards_count: spec.jobs.length,
      active_service_hours: spec.costs.hours,
      maintenance_to_value_pct:
        spec.profile.total_value_kes > 0
          ? Math.round((totalSpend / spec.profile.total_value_kes) * 1000) / 10
          : 0,
      open_alerts_count: spec.alerts.filter((a) => a.kind === "ALERT").length,
      open_prompts_count: spec.alerts.filter((a) => a.kind === "PROMPT").length,
      critical_alerts_count: spec.alerts.filter((a) => a.severity === "CRITICAL").length,
      latest_effluent_tds_ppm: spec.tdsTarget,
      latest_turbidity_ntu: spec.turbidity,
    },
    daily_volume: dailyVolume,
    filter_units: spec.filterUnits,
    cost_breakdown: costBreakdown,
    recent_job_cards: spec.jobs,
    alerts_and_prompts: spec.alerts,
    recent_channel_messages: spec.messages,
    server_time_utc: new Date().toISOString(),
  };
}
