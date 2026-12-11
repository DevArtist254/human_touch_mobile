export default defineEventHandler(async (event) => {
  const id = getRouterParam(event, "id");
  if (!id) {
    throw createError({ statusCode: 400, statusMessage: "Missing technician_id" });
  }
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
        technician_id: id,
        ...body,
      },
      revoked_sessions: body.is_active === false ? 1 : 0,
    };
  }

  try {
    const updated = await $fetch<Record<string, any>>(
      `${apiBase}/api/admin/users/${encodeURIComponent(id)}`,
      {
        method: "PATCH",
        headers: { "X-Admin-Key": adminKey },
        body,
        timeout: 5000,
      },
    );
    return {
      persisted: true,
      mode: "live",
      ...updated,
    };
  } catch (err: any) {
    const statusCode = err?.statusCode || err?.response?.status || 502;
    const detail = err?.data?.detail || err?.data?.message || err?.message || "Failed to update account";
    throw createError({ statusCode, statusMessage: String(detail) });
  }
});
