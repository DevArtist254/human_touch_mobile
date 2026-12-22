export default defineEventHandler(async (event) => {
  const assetId = String(getRouterParam(event, "assetId") || "").trim();
  if (!assetId) {
    throw createError({ statusCode: 400, statusMessage: "Asset ID is required." });
  }

  const body = await readBody<Record<string, any>>(event);
  const siteLat = Number(body?.site_lat);
  const siteLng = Number(body?.site_lng);
  const radiusM = body?.geofence_radius_m !== undefined && body?.geofence_radius_m !== ""
    ? Number(body.geofence_radius_m)
    : 200;

  if (!Number.isFinite(siteLat) || siteLat < -90 || siteLat > 90) {
    throw createError({ statusCode: 400, statusMessage: "Valid site_lat (-90 to 90) is required." });
  }
  if (!Number.isFinite(siteLng) || siteLng < -180 || siteLng > 180) {
    throw createError({ statusCode: 400, statusMessage: "Valid site_lng (-180 to 180) is required." });
  }
  if (!Number.isFinite(radiusM) || radiusM < 25 || radiusM > 5000) {
    throw createError({ statusCode: 400, statusMessage: "geofence_radius_m must be between 25 and 5000." });
  }

  const { apiBase } = getPurveyorBackendConfig(event);
  if (!apiBase) {
    return {
      persisted: false,
      mode: "preview_local",
      asset_id: assetId,
      site_lat: siteLat,
      site_lng: siteLng,
      geofence_radius_m: radiusM,
      site_name: body?.site_name || null,
    };
  }

  try {
    const payload: Record<string, any> = {
      site_lat: siteLat,
      site_lng: siteLng,
      geofence_radius_m: radiusM,
    };
    if (typeof body?.site_name === "string" && body.site_name.trim()) {
      payload.site_name = body.site_name.trim();
    }

    const res = await $fetch<Record<string, any>>(
      `${apiBase}/api/admin/assets/${encodeURIComponent(assetId)}/geofence`,
      {
        method: "PATCH",
        headers: buildPurveyorAdminHeaders(event),
        body: payload,
        timeout: 8000,
      },
    );
    return { persisted: true, mode: "live", ...res };
  } catch (err: any) {
    const statusCode = Number(err?.statusCode || err?.response?.status || 502);
    const detail =
      err?.data?.message ||
      err?.data?.detail ||
      err?.message ||
      "Failed to update asset site geofence";
    throw createError({
      statusCode: statusCode >= 400 && statusCode < 600 ? statusCode : 502,
      statusMessage: String(detail),
    });
  }
});
