export default defineEventHandler(async (event) => {
  const body = await readBody<Record<string, any>>(event);
  const config = useRuntimeConfig();
  const apiBase = String(
    config.purveyorApiBaseUrl || process.env.PURVEYOR_API_BASE_URL || "",
  ).replace(/\/$/, "");
  const adminKey = process.env.PURVEYOR_ADMIN_API_KEY || "purveyor-admin-key";

  if (!apiBase) {
    return {
      persisted: false,
      mode: "preview_local",
      account: {
        technician_id: `tech-${Date.now()}`,
        username: String(body.username || "").trim().toLowerCase(),
        full_name: String(body.full_name || "").trim(),
        role: body.role || "Technician",
        is_active: true,
        status: "Active",
        created_at: new Date().toISOString(),
      },
      device: body.device_id
        ? {
            device_id: String(body.device_id).trim(),
            device_label: String(body.device_label || `${body.full_name} Android`).trim(),
            platform: body.platform || "Android",
            app_version: body.app_version || "2.4.1",
            status: body.auto_approve_device ? "Active" : "Pending_Approval",
            registered_at: new Date().toISOString(),
          }
        : null,
    };
  }

  try {
    const created = await $fetch<Record<string, any>>(`${apiBase}/api/admin/users`, {
      method: "POST",
      headers: { "X-Admin-Key": adminKey },
      body,
      timeout: 5000,
    });
    return {
      persisted: true,
      mode: "live",
      ...created,
    };
  } catch (err: any) {
    const statusCode = err?.statusCode || err?.response?.status || 502;
    const detail = err?.data?.detail || err?.data?.message || err?.message || "Failed to create account";
    throw createError({ statusCode, statusMessage: String(detail) });
  }
});
