export default defineEventHandler(async (event) => {
  const body = await readBody(event);
  const { apiBase: baseUrl } = getPurveyorBackendConfig(event);

  if (!baseUrl) {
    return {
      template: {
        template_id: `tpl-${Date.now()}`,
        template_name: String(body?.template_name || "Untitled Template"),
        system_type: String(body?.system_type || "RO_Plant"),
        description: String(body?.description || ""),
        template_payload: {
          currency: "KES",
          components: Array.isArray(body?.components) ? body.components : [],
          assembly_cost_lines: Array.isArray(body?.assembly_cost_lines) ? body.assembly_cost_lines : [],
          data_sheet: body?.data_sheet || {},
          operator_checklist: Array.isArray(body?.operator_checklist) ? body.operator_checklist : [],
        },
      },
      source: "fallback",
    };
  }

  try {
    return await $fetch(`${baseUrl}/api/admin/asset-build-templates`, {
      method: "POST",
      headers: buildPurveyorAdminHeaders(event, {
        "Content-Type": "application/json",
      }),
      body,
    });
  } catch (err: any) {
    const upstream = err?.data || err?.response?._data || null;
    const statusCode = Number(err?.response?.status || err?.statusCode || 502);
    const message =
      (typeof upstream === "object" && upstream ? upstream.message || upstream.detail : null) ||
      err?.message ||
      "Failed to save asset build template";
    throw createError({
      statusCode,
      statusMessage: String(message),
      data: {
        error_code: (typeof upstream === "object" && upstream ? upstream.error_code : null) || "TEMPLATE_SAVE_FAILED",
        message: String(message),
        detail: upstream,
      },
    });
  }
});
