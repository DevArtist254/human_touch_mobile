import {
  SEED_ASSET_SYSTEM_BUILDS,
  buildSeedTemplateRows,
  computeCatalogSummary,
  mapBackendBuildToCatalogRow,
  mapTemplateToCatalogRow,
  mergeBomComponentsCatalog,
  type AssetCatalogTab,
  type AssetSystemCatalogRow,
  type AssetSystemsCatalogResponse,
  type AssetTemplateCatalogRow,
  type BomComponentCatalogRow,
} from "../../../app/utils/assetSystemsCatalog";
import { handleTableQuery } from "~~/server/utils/tableQuery";

function normalizeQuery(rawQuery: Record<string, unknown>): Record<string, string | string[] | undefined> {
  const query: Record<string, string | string[] | undefined> = {};
  for (const key in rawQuery) {
    const value = rawQuery[key];
    if (typeof value === "string" || Array.isArray(value) || typeof value === "undefined") {
      query[key] = value;
    }
  }
  return query;
}

export default defineEventHandler(async (event): Promise<AssetSystemsCatalogResponse> => {
  const query = normalizeQuery(getQuery(event) as Record<string, unknown>);
  const rawTab = typeof query.tab === "string" ? query.tab : "builds";
  const tab: AssetCatalogTab =
    rawTab === "templates" || rawTab === "components" ? rawTab : "builds";

  const systemTypeFilter = typeof query.systemType === "string" ? query.systemType : "ALL";
  const statusFilter = typeof query.status === "string" ? query.status : "ALL";
  const categoryFilter = typeof query.category === "string" ? query.category : "ALL";

  const config = useRuntimeConfig();
  const apiBase = String(config.purveyorApiBaseUrl || process.env.PURVEYOR_API_BASE_URL || "").replace(
    /\/$/,
    "",
  );
  const adminKey = process.env.PURVEYOR_ADMIN_API_KEY || "purveyor-admin-key";

  let liveBuilds: AssetSystemCatalogRow[] = [];
  let liveTemplates: AssetTemplateCatalogRow[] = [];
  let liveConsumables: Record<string, any>[] = [];
  let hasLiveSource = false;

  if (apiBase) {
    const headers = { "X-Admin-Key": adminKey };
    const [buildsRes, templatesRes, consumablesRes] = await Promise.allSettled([
      $fetch<{ builds?: Record<string, any>[] }>(`${apiBase}/api/admin/asset-builds`, {
        headers,
        timeout: 4000,
      }),
      $fetch<{ templates?: Record<string, any>[] }>(`${apiBase}/api/admin/asset-build-templates`, {
        headers,
        timeout: 4000,
      }),
      $fetch<{ items?: Record<string, any>[] }>(`${apiBase}/api/admin/erpnext/consumables`, {
        headers,
        timeout: 4000,
      }),
    ]);

    if (buildsRes.status === "fulfilled" && Array.isArray(buildsRes.value?.builds)) {
      liveBuilds = buildsRes.value.builds.map(mapBackendBuildToCatalogRow);
      if (liveBuilds.length > 0) hasLiveSource = true;
    }

    if (templatesRes.status === "fulfilled" && Array.isArray(templatesRes.value?.templates)) {
      liveTemplates = templatesRes.value.templates.map((tpl) =>
        mapTemplateToCatalogRow(tpl, "backend"),
      );
      if (liveTemplates.length > 0) hasLiveSource = true;
    }

    if (consumablesRes.status === "fulfilled" && Array.isArray(consumablesRes.value?.items)) {
      liveConsumables = consumablesRes.value.items;
      if (liveConsumables.length > 0) hasLiveSource = true;
    }
  }

  const allBuilds: AssetSystemCatalogRow[] =
    liveBuilds.length > 0 ? liveBuilds : [...SEED_ASSET_SYSTEM_BUILDS];

  // Combine backend templates with Purveyor built-in presets (deduping by template_id / name)
  const seedTemplates = buildSeedTemplateRows();
  const templateByKey = new Map<string, AssetTemplateCatalogRow>();
  for (const tpl of seedTemplates) {
    templateByKey.set(tpl.template_id, tpl);
  }
  for (const tpl of liveTemplates) {
    templateByKey.set(tpl.template_id, tpl);
  }
  const allTemplates = Array.from(templateByKey.values());

  const allComponents: BomComponentCatalogRow[] = mergeBomComponentsCatalog(liveConsumables);
  const summary = computeCatalogSummary(allBuilds, allTemplates, allComponents);
  const dataSource: "live" | "seed_fallback" =
    tab === "builds"
      ? liveBuilds.length > 0
        ? "live"
        : "seed_fallback"
      : tab === "templates"
        ? liveTemplates.length > 0
          ? "live"
          : "seed_fallback"
        : liveConsumables.length > 0 || hasLiveSource
          ? "live"
          : "seed_fallback";

  if (tab === "templates") {
    let filtered = [...allTemplates];
    if (systemTypeFilter && systemTypeFilter !== "ALL") {
      filtered = filtered.filter((item) => item.system_type === systemTypeFilter);
    }
    const paginated = handleTableQuery({
      data: filtered,
      query,
      searchableFields: ["template_id", "template_name", "system_type_label", "description"],
    });
    return {
      tab,
      data_source: dataSource,
      ...paginated,
      summary,
    };
  }

  if (tab === "components") {
    let filtered = [...allComponents];
    if (categoryFilter && categoryFilter !== "ALL") {
      filtered = filtered.filter((item) => item.category === categoryFilter);
    }
    if (statusFilter && statusFilter !== "ALL") {
      // On components tab, statusFilter filters Head Type (AUTOMATIC / MANUAL / N/A) if chosen
      filtered = filtered.filter(
        (item) => item.head_type.toLowerCase() === statusFilter.toLowerCase(),
      );
    }
    const paginated = handleTableQuery({
      data: filtered,
      query,
      searchableFields: [
        "erpnext_item_code",
        "item_name",
        "category",
        "technology_label",
        "head_type",
        "uom",
      ],
    });
    return {
      tab,
      data_source: dataSource,
      ...paginated,
      summary,
    };
  }

  // Default tab: Asset System Builds
  let filteredBuilds = [...allBuilds];
  if (systemTypeFilter && systemTypeFilter !== "ALL") {
    filteredBuilds = filteredBuilds.filter((item) => item.system_type === systemTypeFilter);
  }
  if (statusFilter && statusFilter !== "ALL") {
    filteredBuilds = filteredBuilds.filter(
      (item) => String(item.status).toLowerCase() === statusFilter.toLowerCase(),
    );
  }

  const paginated = handleTableQuery({
    data: filteredBuilds,
    query,
    searchableFields: [
      "build_code",
      "asset_id",
      "asset_name",
      "client_name",
      "site_name",
      "system_type_label",
      "erpnext_bom_id",
      "erpnext_asset_id",
      "channel_handle",
      "qr_token_id",
      "status",
    ],
  });

  return {
    tab: "builds",
    data_source: dataSource,
    ...paginated,
    summary,
  };
});
