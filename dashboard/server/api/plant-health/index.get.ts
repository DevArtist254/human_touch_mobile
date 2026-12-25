import {
  buildPreviewPlantHealthPayload,
  type PlantHealthAssetSummary,
  type PlantHealthDashboardPayload,
  type PlantHealthSnapshot,
} from "../../../app/utils/plantHealthDashboard";
import { buildPurveyorAdminHeaders, getPurveyorBackendConfig } from "../../utils/purveyorBackend";

export default defineEventHandler(async (event): Promise<PlantHealthDashboardPayload> => {
  const query = getQuery(event);
  const requestedAssetId = typeof query.assetId === "string" ? query.assetId.trim() : "";

  const { apiBase } = getPurveyorBackendConfig(event);
  const headers = buildPurveyorAdminHeaders(event);

  if (apiBase) {
    try {
      const fleetResp = await $fetch<{
        assets: PlantHealthAssetSummary[];
        default_asset_id?: string;
      }>(`${apiBase}/api/admin/plant-health/assets`, {
        headers,
        timeout: 5000,
      });

      const resolvedAssetId =
        requestedAssetId ||
        fleetResp.default_asset_id ||
        fleetResp.assets?.[0]?.asset_id ||
        "RO-1000-001";

      const snapshot = await $fetch<PlantHealthSnapshot>(
        `${apiBase}/api/admin/plant-health/${encodeURIComponent(resolvedAssetId)}`,
        {
          headers,
          timeout: 5000,
        },
      );

      return {
        data_source: "live",
        assets: fleetResp.assets ?? [],
        snapshot,
      };
    } catch {
      // Backend unreachable — serve preview baseline
    }
  }

  return buildPreviewPlantHealthPayload(requestedAssetId || "RO-1000-001");
});
