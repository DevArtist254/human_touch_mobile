import { buildPurveyorAdminHeaders, getPurveyorBackendConfig } from "../../utils/purveyorBackend";

export default defineEventHandler(async (event) => {
  const query = getQuery(event);
  const assetId = String(query.assetId || "RO-1000-001").trim() || "RO-1000-001";
  const format = String(query.format || "xlsx").trim().toLowerCase() === "pdf" ? "pdf" : "xlsx";
  const inline = query.inline === "true" || query.inline === "1";

  const { apiBase } = getPurveyorBackendConfig(event);
  if (!apiBase) {
    throw createError({
      statusCode: 503,
      statusMessage: "Purveyor backend URL is not configured for RO report generation",
    });
  }

  const params = new URLSearchParams({
    format,
    inline: inline ? "true" : "false",
  });
  const targetUrl = `${apiBase}/api/admin/plant-health/${encodeURIComponent(assetId)}/report?${params.toString()}`;

  const upstream = await fetch(targetUrl, {
    method: "GET",
    headers: buildPurveyorAdminHeaders(event),
  });

  if (!upstream.ok) {
    const errPayload = await upstream.json().catch(() => null);
    throw createError({
      statusCode: upstream.status,
      statusMessage:
        errPayload?.message ||
        errPayload?.detail ||
        `Failed to generate RO ${format.toUpperCase()} report (${upstream.status})`,
      data: errPayload,
    });
  }

  const contentType =
    upstream.headers.get("content-type") ||
    (format === "pdf"
      ? "application/pdf"
      : "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
  const contentDisposition = upstream.headers.get("content-disposition");

  setResponseHeader(event, "Content-Type", contentType);
  setResponseHeader(event, "Cache-Control", "no-store");
  if (contentDisposition) {
    setResponseHeader(event, "Content-Disposition", contentDisposition);
  }

  const buffer = await upstream.arrayBuffer();
  return new Uint8Array(buffer);
});
