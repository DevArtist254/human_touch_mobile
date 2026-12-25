import { buildPurveyorAdminHeaders, getPurveyorBackendConfig } from "../../utils/purveyorBackend";

export default defineEventHandler(async (event) => {
  const body = await readBody<{
    asset_id?: string;
    category: string;
    numeric_value: number;
  }>(event);
  const assetId = String(body?.asset_id || "RO-1000-001").trim() || "RO-1000-001";
  const { apiBase } = getPurveyorBackendConfig(event);
  const headers = buildPurveyorAdminHeaders(event, { "Content-Type": "application/json" });

  return await $fetch(`${apiBase}/api/admin/plant-health/${encodeURIComponent(assetId)}/consumables/update`, {
    method: "POST",
    headers,
    body: {
      category: body.category,
      numeric_value: Number(body.numeric_value),
    },
    timeout: 8000,
  });
});
