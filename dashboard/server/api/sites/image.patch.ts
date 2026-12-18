export default defineEventHandler(async (event) => {
  const body = await readBody<Record<string, any>>(event);
  if (!body || (!body.asset_id && !body.build_id && !body.job_card_id && !body.site_name)) {
    throw createError({
      statusCode: 400,
      statusMessage: "Provide asset_id, build_id, job_card_id, or site_name to link the site image",
    });
  }

  const { apiBase } = getPurveyorBackendConfig(event);
  if (!apiBase) {
    return {
      persisted: false,
      mode: "preview_local",
      site_image_url: body.site_image_url ?? null,
      asset_id: body.asset_id ?? null,
      build_id: body.build_id ?? null,
      job_card_id: body.job_card_id ?? null,
      site_name: body.site_name ?? null,
      updated_builds: 0,
      updated_job_cards: 0,
    };
  }

  try {
    const updated = await $fetch<Record<string, any>>(
      `${apiBase}/api/ops/sites/image`,
      {
        method: "PATCH",
        headers: buildPurveyorAdminHeaders(event),
        body,
        timeout: 8000,
      },
    );
    return {
      persisted: true,
      mode: "live",
      ...updated,
    };
  } catch (err: any) {
    const statusCode = err?.statusCode || err?.response?.status || 502;
    const detail =
      err?.data?.detail ||
      err?.data?.message ||
      err?.statusMessage ||
      err?.message ||
      "Failed to update linked site image";
    throw createError({ statusCode, statusMessage: String(detail) });
  }
});
