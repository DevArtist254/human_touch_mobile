import { buildPurveyorAdminHeaders, getPurveyorBackendConfig } from "../../utils/purveyorBackend";

export default defineEventHandler(async (event) => {
  const body = await readBody<{
    asset_id?: string;
    task_code: string;
    completed_date_iso?: string;
    observation?: string;
  }>(event);
  const assetId = String(body?.asset_id || "RO-1000-001").trim() || "RO-1000-001";
  const taskCode = String(body?.task_code || "").trim();
  if (!taskCode) {
    throw createError({ statusCode: 400, statusMessage: "task_code is required" });
  }
  const { apiBase } = getPurveyorBackendConfig(event);
  const headers = buildPurveyorAdminHeaders(event, { "Content-Type": "application/json" });

  return await $fetch(
    `${apiBase}/api/admin/plant-health/${encodeURIComponent(assetId)}/pm-tasks/${encodeURIComponent(taskCode)}/complete`,
    {
      method: "POST",
      headers,
      body: {
        completed_date_iso: body.completed_date_iso,
        observation: body.observation || "",
      },
      timeout: 8000,
    },
  );
});
