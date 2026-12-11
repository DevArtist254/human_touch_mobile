export default defineEventHandler(async (event) => {
  const body = await readBody<Record<string, any>>(event);
  const action = String(body.action || "register");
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
      device_id: body.device_id,
    };
  }

  try {
    if (action === "approve") {
      const deviceId = encodeURIComponent(String(body.device_id || ""));
      const res = await $fetch<Record<string, any>>(
        `${apiBase}/admin/devices/${deviceId}/approve`,
        {
          method: "POST",
          headers: { "X-Admin-Key": adminKey },
          timeout: 5000,
        },
      );
      return { persisted: true, mode: "live", device: res };
    }

    if (action === "revoke") {
      const deviceId = encodeURIComponent(String(body.device_id || ""));
      const res = await $fetch<Record<string, any>>(
        `${apiBase}/admin/devices/${deviceId}/revoke`,
        {
          method: "POST",
          headers: { "X-Admin-Key": adminKey },
          body: {
            status: body.status || "Revoked",
            reason: body.reason || "Revoked by administrator from dashboard",
          },
          timeout: 5000,
        },
      );
      return { persisted: true, mode: "live", ...res };
    }

    const res = await $fetch<Record<string, any>>(`${apiBase}/admin/devices/register`, {
      method: "POST",
      headers: { "X-Admin-Key": adminKey },
      body: {
        device_id: body.device_id,
        device_label: body.device_label,
        assigned_technician: body.assigned_technician,
        platform: body.platform || "Android",
        app_version: body.app_version || "2.4.1",
        auto_approve: Boolean(body.auto_approve),
      },
      timeout: 5000,
    });
    return { persisted: true, mode: "live", device: res };
  } catch (err: any) {
    const statusCode = err?.statusCode || err?.response?.status || 502;
    const detail = err?.data?.detail || err?.data?.message || err?.message || "Device governance request failed";
    throw createError({ statusCode, statusMessage: String(detail) });
  }
});
