export default defineEventHandler(async (event) => {
  const query = getQuery(event);
  const status = typeof query.status === "string" ? query.status.trim() : "";
  const { apiBase: baseUrl } = getPurveyorBackendConfig(event);

  if (!baseUrl) {
    return {
      builds: [],
      count: 0,
      source: "fallback",
    };
  }

  try {
    const qs = status ? `?status=${encodeURIComponent(status)}` : "";
    const data = await $fetch<Record<string, any>>(`${baseUrl}/api/admin/asset-builds${qs}`, {
      headers: buildPurveyorAdminHeaders(event),
    });
    return {
      builds: Array.isArray(data?.builds) ? data.builds : [],
      count: Number(data?.count ?? (Array.isArray(data?.builds) ? data.builds.length : 0)),
      server_time_utc: data?.server_time_utc || new Date().toISOString(),
      source: "live",
    };
  } catch (err: any) {
    const upstream = err?.data || err?.response?._data || null;
    const statusCode = Number(err?.response?.status || err?.statusCode || 502);
    const message =
      (typeof upstream === "object" && upstream ? upstream.message || upstream.detail : null) ||
      err?.message ||
      "Failed to fetch asset system builds";
    throw createError({
      statusCode,
      statusMessage: String(message),
      data: {
        error_code: (typeof upstream === "object" && upstream ? upstream.error_code : null) || "BUILDS_FETCH_FAILED",
        message: String(message),
      },
    });
  }
});
