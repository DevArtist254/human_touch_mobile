export default defineEventHandler(async (event) => {
  const body = await readBody<Record<string, any>>(event);
  const action = String(body.action || "add");
  const config = useRuntimeConfig();
  const apiBase = String(
    config.purveyorApiBaseUrl || process.env.PURVEYOR_API_BASE_URL || "",
  ).replace(/\/$/, "");
  const adminKey = process.env.PURVEYOR_ADMIN_API_KEY || "purveyor-admin-key";

  if (!apiBase) {
    return {
      persisted: false,
      mode: "preview_local",
      action,
      ...body,
    };
  }

  try {
    if (action === "toggle_status") {
      const qrTokenId = encodeURIComponent(String(body.qr_token_id || ""));
      const res = await $fetch<Record<string, any>>(
        `${apiBase}/api/admin/assets/qr-access/${qrTokenId}/status`,
        {
          method: "PATCH",
          headers: { "X-Admin-Key": adminKey },
          body: { is_active: Boolean(body.is_active) },
          timeout: 5000,
        },
      );
      return { persisted: true, mode: "live", ...res };
    }

    if (action === "rotate_token") {
      const qrTokenId = encodeURIComponent(String(body.qr_token_id || ""));
      const res = await $fetch<Record<string, any>>(
        `${apiBase}/api/admin/assets/qr-access/${qrTokenId}/rotate`,
        {
          method: "POST",
          headers: { "X-Admin-Key": adminKey },
          body: { reason: String(body.reason || "Rotated by administrator") },
          timeout: 5000,
        },
      );
      return { persisted: true, mode: "live", ...res };
    }

    if (action === "delete_contact") {
      const assetId = encodeURIComponent(String(body.asset_id || ""));
      const contact = encodeURIComponent(String(body.contact || ""));
      const res = await $fetch<Record<string, any>>(
        `${apiBase}/api/admin/assets/${assetId}/qr-contacts?contact=${contact}`,
        {
          method: "DELETE",
          headers: { "X-Admin-Key": adminKey },
          timeout: 5000,
        },
      );
      return { persisted: true, mode: "live", ...res };
    }

    const assetId = encodeURIComponent(String(body.asset_id || ""));
    const payload: Record<string, any> = {
      contact_name: body.contact_name,
      phone: body.phone || null,
      email: body.email || null,
      role: body.role || "Operator",
      site_name: body.site_name || null,
      geofence_radius_m: Number(body.geofence_radius_m) || 200,
    };
    if (body.site_lat !== undefined && body.site_lat !== null && body.site_lat !== "") {
      payload.site_lat = Number(body.site_lat);
    }
    if (body.site_lng !== undefined && body.site_lng !== null && body.site_lng !== "") {
      payload.site_lng = Number(body.site_lng);
    }
    const res = await $fetch<Record<string, any>>(
      `${apiBase}/api/admin/assets/${assetId}/qr-contacts`,
      {
        method: "POST",
        headers: { "X-Admin-Key": adminKey },
        body: payload,
        timeout: 5000,
      },
    );
    return { persisted: true, mode: "live", ...res };
  } catch (err: any) {
    const statusCode = err?.statusCode || err?.response?.status || 502;
    const detail = err?.data?.detail || err?.data?.message || err?.message || "QR contact governance request failed";
    throw createError({ statusCode, statusMessage: String(detail) });
  }
});
