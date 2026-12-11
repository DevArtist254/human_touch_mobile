import {
  buildSeedSingleAssetAnalytics,
  type SingleAssetAnalyticsPayload,
} from "../../../app/utils/singleAssetAnalytics";

export default defineEventHandler(async (event): Promise<SingleAssetAnalyticsPayload> => {
  const query = getQuery(event);
  const assetId = typeof query.assetId === "string" ? query.assetId.trim() : "";
  const days = Math.max(7, Math.min(Number(query.days) || 30, 365));

  const config = useRuntimeConfig();
  const apiBase = String(
    config.purveyorApiBaseUrl || process.env.PURVEYOR_API_BASE_URL || "",
  ).replace(/\/$/, "");
  const adminKey = process.env.PURVEYOR_ADMIN_API_KEY || "purveyor-admin-key";

  if (apiBase) {
    try {
      const params = new URLSearchParams({ days: String(days) });
      if (assetId) params.set("asset_id", assetId);

      const live = await $fetch<Omit<SingleAssetAnalyticsPayload, "data_source">>(
        `${apiBase}/api/admin/assets/analytics?${params.toString()}`,
        {
          headers: { "X-Admin-Key": adminKey },
          timeout: 4000,
        },
      );
      if (live && live.has_live_data && live.selected_asset) {
        return {
          ...live,
          data_source: "live",
        };
      }
    } catch {
      // Backend unreachable or empty — serve Kenya Purveyor single-asset preview data
    }
  }

  return buildSeedSingleAssetAnalytics({ assetId, days });
});
