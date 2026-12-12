export default defineEventHandler(async (event) => {
  const query = getQuery(event);
  const systemType = typeof query.system_type === "string" ? query.system_type.trim() : "";
  const { apiBase: baseUrl } = getPurveyorBackendConfig(event);

  if (!baseUrl) {
    return {
      templates: [],
      count: 0,
      source: "fallback",
    };
  }

  try {
    const qs = systemType ? `?system_type=${encodeURIComponent(systemType)}` : "";
    const data = await $fetch<Record<string, any>>(`${baseUrl}/api/admin/asset-build-templates${qs}`, {
      headers: buildPurveyorAdminHeaders(event),
    });
    return {
      templates: Array.isArray(data?.templates) ? data.templates : [],
      count: Number(data?.count ?? (Array.isArray(data?.templates) ? data.templates.length : 0)),
      server_time_utc: data?.server_time_utc || new Date().toISOString(),
      source: "live",
    };
  } catch (err: any) {
    const upstream = err?.data || err?.response?._data || null;
    const statusCode = Number(err?.response?.status || err?.statusCode || 502);
    const message =
      (typeof upstream === "object" && upstream ? upstream.message || upstream.detail : null) ||
      err?.message ||
      "Failed to fetch asset build templates";
    throw createError({
      statusCode,
      statusMessage: String(message),
      data: {
        error_code: (typeof upstream === "object" && upstream ? upstream.error_code : null) || "TEMPLATES_FETCH_FAILED",
        message: String(message),
      },
    });
  }
});
