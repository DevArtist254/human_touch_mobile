import {
  DEFAULT_ASSET_BUILD_TEMPLATES,
  DEFAULT_ERPNEXT_BOM_CATALOG,
  SYSTEM_TYPE_OPTIONS,
  computeLiveAssetValuation,
  formatKes,
  round2,
  type AssetBuildComponentItem,
  type AssetBuildTemplate,
  type AssetSystemType,
  type ErpNextCatalogItem,
  type FilterHeadType,
  type FilterTechnologyType,
} from "./assetBuilderValuation";

export type AssetCatalogTab = "builds" | "templates" | "components";

export interface AssetSystemCatalogRow {
  build_id: string;
  build_code: string;
  asset_id: string;
  asset_name: string;
  system_type: AssetSystemType | string;
  system_type_label: string;
  client_name: string;
  site_name: string;
  site_location: string;
  status: "Commissioned" | "Draft" | "Archived" | string;
  erpnext_bom_id: string;
  erpnext_asset_id: string;
  channel_handle: string;
  qr_token_id: string | null;
  qr_is_active: boolean;
  site_lat: number | null;
  site_lng: number | null;
  geofence_radius_m: number;
  components_count: number;
  filter_consumables_count: number;
  auto_heads_count: number;
  manual_heads_count: number;
  components_value_kes: number;
  assembly_cost_kes: number;
  total_value_kes: number;
  currency: string;
  updated_at: string;
}

export interface AssetTemplateCatalogRow {
  template_id: string;
  template_name: string;
  system_type: AssetSystemType | string;
  system_type_label: string;
  description: string;
  components_count: number;
  filter_consumables_count: number;
  auto_heads_count: number;
  checklist_items_count: number;
  estimated_components_kes: number;
  estimated_assembly_kes: number;
  estimated_total_kes: number;
  design_flow_m3h: number | null;
  target_tds_ppm: number | null;
  source: "backend" | "preset";
  updated_at: string;
}

export interface BomComponentCatalogRow {
  erpnext_item_code: string;
  item_name: string;
  uom: string;
  category: "Filter Consumable" | "Plant Hardware";
  is_filter_consumable: boolean;
  technology_type: FilterTechnologyType | "None";
  technology_label: string;
  head_type: FilterHeadType | "N/A";
  rated_capacity_m3: number | null;
  valuation_rate_kes: number;
  currency: string;
  source: "erpnext_live" | "bom_catalog";
}

export interface AssetCatalogSummary {
  totalBuilds: number;
  commissionedCount: number;
  draftCount: number;
  totalPortfolioKes: number;
  totalTemplates: number;
  totalComponents: number;
  trackedFiltersCount: number;
}

export interface AssetSystemsCatalogResponse<T = unknown> {
  tab: AssetCatalogTab;
  data_source: "live" | "seed_fallback";
  data: T[];
  totalItems: number;
  currentPage: number;
  pageSize: number;
  totalPages: number;
  summary: AssetCatalogSummary;
}

const SYSTEM_TYPE_LABELS: Record<string, string> = Object.fromEntries(
  SYSTEM_TYPE_OPTIONS.map((opt) => [opt.value, opt.label]),
);

const TECHNOLOGY_LABELS: Record<string, string> = {
  Sand_Multimedia: "Sand / Multimedia",
  Activated_Carbon: "Activated Carbon",
  Sediment_Cartridge: "Sediment Cartridge",
  RO_Membrane: "RO Membrane",
  Iron_Manganese: "Iron / Manganese",
  Water_Softener: "Water Softener",
  None: "Non-Filter Hardware",
};

export function formatSystemTypeLabel(systemType?: string | null): string {
  const key = String(systemType || "Custom").trim();
  return SYSTEM_TYPE_LABELS[key] || key.replace(/_/g, " ");
}

export function formatTechnologyLabel(tech?: string | null): string {
  if (!tech) return "Non-Filter Hardware";
  return TECHNOLOGY_LABELS[tech] || tech.replace(/_/g, " ");
}

export function formatCatalogKes(amount: number): string {
  return formatKes(Number(amount) || 0, "KES");
}

function normalizeChannelHandle(assetId: string, rawChannelId?: string | null): string {
  const cleanAsset = String(assetId || "").trim();
  if (rawChannelId && String(rawChannelId).trim().startsWith("#")) {
    return String(rawChannelId).trim();
  }
  return cleanAsset ? `#asset-${cleanAsset}` : "#asset-unassigned";
}

export function mapBackendBuildToCatalogRow(raw: Record<string, any>): AssetSystemCatalogRow {
  const components: Record<string, any>[] = Array.isArray(raw.components) ? raw.components : [];
  const filterItems = components.filter((c) => Boolean(c.is_filter_consumable));
  const autoHeads = filterItems.filter((c) => String(c.head_type || "").toUpperCase() === "AUTOMATIC").length;
  const manualHeads = Math.max(0, filterItems.length - autoHeads);

  const assetId = String(raw.asset_id || raw.build_code || raw.build_id || "ASSET-NEW").trim();
  const componentsValue = round2(Number(raw.components_total_value ?? 0));
  const assemblyCost = round2(Number(raw.assembly_and_commissioning_cost ?? 0));
  const totalValue = round2(
    raw.total_asset_build_value != null
      ? Number(raw.total_asset_build_value)
      : componentsValue + assemblyCost,
  );

  const qrObj = raw.asset_qr_access && typeof raw.asset_qr_access === "object" ? raw.asset_qr_access : null;
  const qrTokenId = String(raw.qr_token_id || qrObj?.qr_token_id || "").trim() || null;
  const rawLat = qrObj?.site_lat ?? raw.site_lat;
  const rawLng = qrObj?.site_lng ?? raw.site_lng;
  const parsedLat = rawLat !== undefined && rawLat !== null && rawLat !== "" ? Number(rawLat) : null;
  const parsedLng = rawLng !== undefined && rawLng !== null && rawLng !== "" ? Number(rawLng) : null;
  const geofenceRadius = Number(qrObj?.geofence_radius_m ?? raw.geofence_radius_m ?? 200) || 200;

  return {
    build_id: String(raw.build_id || `build-${assetId}`),
    build_code: String(raw.build_code || `BLD-${assetId}`),
    asset_id: assetId,
    asset_name: String(raw.asset_name || assetId),
    system_type: String(raw.system_type || "Custom"),
    system_type_label: formatSystemTypeLabel(raw.system_type),
    client_name: String(raw.client_name || "Unassigned Client"),
    site_name: String(raw.site_name || "Field Site"),
    site_location: String(raw.site_location || ""),
    status: String(raw.status || "Draft"),
    erpnext_bom_id: String(raw.erpnext_bom_id || "Pending BOM"),
    erpnext_asset_id: String(raw.erpnext_asset_id || "Pending Asset"),
    channel_handle: normalizeChannelHandle(assetId, raw.chat_channel_id),
    qr_token_id: qrTokenId,
    qr_is_active: qrTokenId ? Boolean(raw.qr_is_active ?? qrObj?.is_active ?? true) : false,
    site_lat: parsedLat !== null && !Number.isNaN(parsedLat) ? parsedLat : null,
    site_lng: parsedLng !== null && !Number.isNaN(parsedLng) ? parsedLng : null,
    geofence_radius_m: geofenceRadius,
    components_count: components.length,
    filter_consumables_count: filterItems.length,
    auto_heads_count: autoHeads,
    manual_heads_count: manualHeads,
    components_value_kes: componentsValue,
    assembly_cost_kes: assemblyCost,
    total_value_kes: totalValue,
    currency: String(raw.currency || "KES"),
    updated_at: String(raw.updated_at || raw.commissioned_at || raw.created_at || new Date().toISOString()),
  };
}

export function mapTemplateToCatalogRow(
  raw: Record<string, any> | AssetBuildTemplate,
  source: "backend" | "preset" = "preset",
): AssetTemplateCatalogRow {
  const payload = (raw as Record<string, any>).template_payload ?? raw;
  const components: AssetBuildComponentItem[] = Array.isArray(payload.components) ? payload.components : [];
  const assemblyLines = Array.isArray(payload.assembly_cost_lines) ? payload.assembly_cost_lines : [];
  const checklist = Array.isArray(payload.operator_checklist) ? payload.operator_checklist : [];
  const dataSheet = payload.data_sheet || {};
  const valuation = computeLiveAssetValuation(components, assemblyLines, "KES");

  const filterItems = components.filter((c) => Boolean(c.is_filter_consumable));
  const autoHeads = filterItems.filter((c) => String(c.head_type || "").toUpperCase() === "AUTOMATIC").length;
  const systemType = String((raw as Record<string, any>).system_type || payload.system_type || "Custom");

  return {
    template_id: String((raw as Record<string, any>).template_id || `tpl-${Date.now()}`),
    template_name: String((raw as Record<string, any>).template_name || "Asset System Template"),
    system_type: systemType,
    system_type_label: formatSystemTypeLabel(systemType),
    description: String((raw as Record<string, any>).description || payload.description || ""),
    components_count: components.length,
    filter_consumables_count: filterItems.length,
    auto_heads_count: autoHeads,
    checklist_items_count: checklist.length,
    estimated_components_kes: valuation.components_total_value,
    estimated_assembly_kes: valuation.assembly_and_commissioning_cost,
    estimated_total_kes: valuation.total_asset_build_value,
    design_flow_m3h: dataSheet.design_flow_m3h != null ? Number(dataSheet.design_flow_m3h) : null,
    target_tds_ppm: dataSheet.target_tds_ppm != null ? Number(dataSheet.target_tds_ppm) : null,
    source,
    updated_at: String((raw as Record<string, any>).updated_at || new Date().toISOString()),
  };
}

export function mergeBomComponentsCatalog(
  erpConsumables: Record<string, any>[] = [],
): BomComponentCatalogRow[] {
  const byCode = new Map<string, BomComponentCatalogRow>();

  for (const item of DEFAULT_ERPNEXT_BOM_CATALOG) {
    const isFilter = Boolean(item.default_filter_consumable);
    const tech = isFilter && item.default_technology_type ? item.default_technology_type : "None";
    byCode.set(item.erpnext_item_code, {
      erpnext_item_code: item.erpnext_item_code,
      item_name: item.item_name,
      uom: item.uom,
      category: isFilter ? "Filter Consumable" : "Plant Hardware",
      is_filter_consumable: isFilter,
      technology_type: tech,
      technology_label: formatTechnologyLabel(tech),
      head_type: isFilter ? (item.default_head_type || "MANUAL") : "N/A",
      rated_capacity_m3: isFilter ? Number(item.default_capacity_m3 ?? 1000) : null,
      valuation_rate_kes: round2(Number(item.valuation_rate || 0)),
      currency: "KES",
      source: "bom_catalog",
    });
  }

  for (const raw of erpConsumables) {
    const code = String(raw.item_code || raw.erpnext_item_code || "").trim();
    if (!code) continue;
    const existing = byCode.get(code);
    const rate = round2(Number(raw.erp_unit_price ?? raw.valuation_rate ?? existing?.valuation_rate_kes ?? 0));
    const itemName = String(raw.item_name || existing?.item_name || code);
    const uom = String(raw.uom || existing?.uom || "Nos");
    const inferredFilter =
      existing?.is_filter_consumable ??
      /membrane|cartridge|carbon|sand|resin|filter|media|antiscalant/i.test(itemName);

    let tech: FilterTechnologyType | "None" = existing?.technology_type ?? "None";
    if (tech === "None" && inferredFilter) {
      if (/membrane|ro/i.test(itemName)) tech = "RO_Membrane";
      else if (/carbon|gac/i.test(itemName)) tech = "Activated_Carbon";
      else if (/sand|multimedia/i.test(itemName)) tech = "Sand_Multimedia";
      else if (/softener|resin/i.test(itemName)) tech = "Water_Softener";
      else if (/iron|manganese|birm/i.test(itemName)) tech = "Iron_Manganese";
      else tech = "Sediment_Cartridge";
    }

    byCode.set(code, {
      erpnext_item_code: code,
      item_name: itemName,
      uom,
      category: inferredFilter ? "Filter Consumable" : "Plant Hardware",
      is_filter_consumable: inferredFilter,
      technology_type: tech,
      technology_label: formatTechnologyLabel(tech),
      head_type: existing?.head_type ?? (inferredFilter ? "MANUAL" : "N/A"),
      rated_capacity_m3: existing?.rated_capacity_m3 ?? (inferredFilter ? 1000 : null),
      valuation_rate_kes: rate,
      currency: String(raw.currency || "KES"),
      source: "erpnext_live",
    });
  }

  return Array.from(byCode.values());
}

export const SEED_ASSET_SYSTEM_BUILDS: AssetSystemCatalogRow[] = [
  {
    build_id: "build-seed-ro-limuru-01",
    build_code: "BLD-RO-LIMURU-01",
    asset_id: "RO-PLANT-01",
    asset_name: "Commercial RO Bottling Plant 1000 LPH (Line 1)",
    system_type: "RO_Plant",
    system_type_label: "RO Plant",
    client_name: "Highlands Dairy Ltd",
    site_name: "Limuru Bottling Plant",
    site_location: "Limuru Industrial Park, Gate B",
    status: "Commissioned",
    erpnext_bom_id: "BOM-RO-PLANT-01-001",
    erpnext_asset_id: "ACC-ASS-2026-0014",
    channel_handle: "#asset-RO-PLANT-01",
    qr_token_id: "qr_ro_plant_01_limuru",
    qr_is_active: true,
    site_lat: -1.1136,
    site_lng: 36.6421,
    geofence_radius_m: 200,
    components_count: 6,
    filter_consumables_count: 3,
    auto_heads_count: 2,
    manual_heads_count: 1,
    components_value_kes: 359500,
    assembly_cost_kes: 63000,
    total_value_kes: 422500,
    currency: "KES",
    updated_at: "2026-07-08T09:15:00Z",
  },
  {
    build_id: "build-seed-bh-ruiru-02",
    build_code: "BLD-BH-RUIRU-02",
    asset_id: "BH-RUIRU-02",
    asset_name: "Borehole Iron/Manganese + Softener Plant (2 m³/h)",
    system_type: "Iron_Manganese_Plant",
    system_type_label: "Iron / Manganese Plant",
    client_name: "Ruiru Springs Bottlers",
    site_name: "Ruiru Main Bottling Hall",
    site_location: "Eastern Bypass, Ruiru Plot 22",
    status: "Commissioned",
    erpnext_bom_id: "BOM-BH-RUIRU-02-001",
    erpnext_asset_id: "ACC-ASS-2026-0019",
    channel_handle: "#asset-BH-RUIRU-02",
    qr_token_id: "qr_bh_ruiru_02_springs",
    qr_is_active: true,
    site_lat: -1.1483,
    site_lng: 36.9606,
    geofence_radius_m: 200,
    components_count: 4,
    filter_consumables_count: 2,
    auto_heads_count: 2,
    manual_heads_count: 0,
    components_value_kes: 216500,
    assembly_cost_kes: 44000,
    total_value_kes: 260500,
    currency: "KES",
    updated_at: "2026-07-07T14:40:00Z",
  },
  {
    build_id: "build-seed-milk-westlands-03",
    build_code: "BLD-MILK-WESTLANDS-03",
    asset_id: "MILK-ATM-03",
    asset_name: "500L Chilled Milk ATM + UV Polishing Skid",
    system_type: "Milk_ATM",
    system_type_label: "Milk ATM",
    client_name: "Green Valley Creameries",
    site_name: "Westlands Retail Kiosk",
    site_location: "Westlands Commercial Centre, Nairobi",
    status: "Commissioned",
    erpnext_bom_id: "BOM-MILK-ATM-03-001",
    erpnext_asset_id: "ACC-ASS-2026-0023",
    channel_handle: "#asset-MILK-ATM-03",
    qr_token_id: "qr_milk_atm_03_westlands",
    qr_is_active: true,
    site_lat: -1.2647,
    site_lng: 36.8041,
    geofence_radius_m: 150,
    components_count: 3,
    filter_consumables_count: 1,
    auto_heads_count: 0,
    manual_heads_count: 1,
    components_value_kes: 175000,
    assembly_cost_kes: 22000,
    total_value_kes: 197000,
    currency: "KES",
    updated_at: "2026-07-06T11:20:00Z",
  },
  {
    build_id: "build-seed-uf-nakuru-04",
    build_code: "BLD-UF-NAKURU-04",
    asset_id: "UF-NAKURU-04",
    asset_name: "Ultrafiltration Beverage Prep Skid (1500 LPH)",
    system_type: "UF_System",
    system_type_label: "UF System",
    client_name: "Rift Valley Juices Ltd",
    site_name: "Nakuru Processing Plant",
    site_location: "Nakuru Industrial Area, Plot 8",
    status: "Commissioned",
    erpnext_bom_id: "BOM-UF-NAKURU-04-001",
    erpnext_asset_id: "ACC-ASS-2026-0027",
    channel_handle: "#asset-UF-NAKURU-04",
    qr_token_id: "qr_uf_nakuru_04_rift",
    qr_is_active: true,
    site_lat: -0.2827,
    site_lng: 36.0667,
    geofence_radius_m: 250,
    components_count: 5,
    filter_consumables_count: 3,
    auto_heads_count: 2,
    manual_heads_count: 1,
    components_value_kes: 294000,
    assembly_cost_kes: 48500,
    total_value_kes: 342500,
    currency: "KES",
    updated_at: "2026-07-05T16:10:00Z",
  },
  {
    build_id: "build-seed-soft-tala-05",
    build_code: "BLD-SOFT-TALA-05",
    asset_id: "SOFT-TALA-05",
    asset_name: "Duplex Cation Softener + Brine Station",
    system_type: "Softener_Plant",
    system_type_label: "Softener Plant",
    client_name: "Tala Fresh Bottling Co.",
    site_name: "Tala Water Bottling Depot",
    site_location: "Matungulu, Machakos County",
    status: "Draft",
    erpnext_bom_id: "Pending BOM",
    erpnext_asset_id: "Pending Asset",
    channel_handle: "#asset-SOFT-TALA-05",
    qr_token_id: null,
    qr_is_active: false,
    site_lat: -1.2704,
    site_lng: 37.3193,
    geofence_radius_m: 200,
    components_count: 4,
    filter_consumables_count: 2,
    auto_heads_count: 1,
    manual_heads_count: 1,
    components_value_kes: 148000,
    assembly_cost_kes: 29000,
    total_value_kes: 177000,
    currency: "KES",
    updated_at: "2026-07-08T11:05:00Z",
  },
  {
    build_id: "build-seed-ro-limuru-06",
    build_code: "BLD-RO-LIMURU-06",
    asset_id: "RO-LIMURU-02",
    asset_name: "Commercial RO Bottling Plant 1000 LPH (Line 2)",
    system_type: "RO_Plant",
    system_type_label: "RO Plant",
    client_name: "Highlands Dairy Ltd",
    site_name: "Limuru Bottling Plant",
    site_location: "Limuru Industrial Park, Gate B",
    status: "Draft",
    erpnext_bom_id: "Pending BOM",
    erpnext_asset_id: "Pending Asset",
    channel_handle: "#asset-RO-LIMURU-02",
    qr_token_id: null,
    qr_is_active: false,
    site_lat: -1.1136,
    site_lng: 36.6421,
    geofence_radius_m: 200,
    components_count: 6,
    filter_consumables_count: 3,
    auto_heads_count: 2,
    manual_heads_count: 1,
    components_value_kes: 359500,
    assembly_cost_kes: 63000,
    total_value_kes: 422500,
    currency: "KES",
    updated_at: "2026-07-08T12:30:00Z",
  },
];

export function buildSeedTemplateRows(): AssetTemplateCatalogRow[] {
  return DEFAULT_ASSET_BUILD_TEMPLATES.map((tpl) => mapTemplateToCatalogRow(tpl, "preset"));
}

export function computeCatalogSummary(
  builds: AssetSystemCatalogRow[],
  templates: AssetTemplateCatalogRow[],
  components: BomComponentCatalogRow[],
): AssetCatalogSummary {
  const commissionedCount = builds.filter(
    (b) => String(b.status).toLowerCase() === "commissioned",
  ).length;
  const draftCount = builds.filter(
    (b) => String(b.status).toLowerCase() === "draft",
  ).length;
  const totalPortfolioKes = round2(
    builds.reduce((sum, b) => sum + (Number(b.total_value_kes) || 0), 0),
  );
  const trackedFiltersCount = components.filter((c) => c.is_filter_consumable).length;

  return {
    totalBuilds: builds.length,
    commissionedCount,
    draftCount,
    totalPortfolioKes,
    totalTemplates: templates.length,
    totalComponents: components.length,
    trackedFiltersCount,
  };
}
