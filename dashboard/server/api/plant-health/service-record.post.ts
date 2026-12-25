import { buildPurveyorAdminHeaders, getPurveyorBackendConfig } from "../../utils/purveyorBackend";

export default defineEventHandler(async (event) => {
  const body = await readBody<Record<string, unknown>>(event);
  const assetId = String(body?.asset_id || "RO-1000-001").trim() || "RO-1000-001";
  const { apiBase } = getPurveyorBackendConfig(event);
  const headers = buildPurveyorAdminHeaders(event, { "Content-Type": "application/json" });

  return await $fetch(`${apiBase}/api/admin/plant-health/${encodeURIComponent(assetId)}/service-history`, {
    method: "POST",
    headers,
    body,
    timeout: 8000,
  });
});
