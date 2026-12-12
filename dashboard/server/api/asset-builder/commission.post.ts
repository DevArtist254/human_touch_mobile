import { computeLiveAssetValuation, formatAutoBackwashSchedule } from "~/utils/assetBuilderValuation";

export default defineEventHandler(async (event) => {
  const body = await readBody(event);
  const { apiBase: baseUrl } = getPurveyorBackendConfig(event);

  // When connected to live Purveyor FastAPI backend, execute the real server transaction
  if (baseUrl) {
    try {
      return await $fetch(`${baseUrl}/api/admin/asset-builds?commission_now=true`, {
        method: "POST",
        headers: buildPurveyorAdminHeaders(event, {
          "Content-Type": "application/json",
        }),
        body,
      });
    } catch (err: any) {
      const upstream = err?.data || err?.response?._data || null;
      const statusCode = Number(err?.response?.status || err?.statusCode || 502);
      const errorCode =
        (typeof upstream === "object" && upstream ? upstream.error_code : null) ||
        (statusCode === 409 ? "BUILD_ALREADY_COMMISSIONED" : "COMMISSION_FAILED");
      const message =
        (typeof upstream === "object" && upstream
          ? upstream.message || upstream.detail
          : typeof upstream === "string"
            ? upstream
            : null) ||
        err?.statusMessage ||
        err?.message ||
        "Failed to commission asset build on Purveyor backend";

      throw createError({
        statusCode,
        statusMessage: String(message),
        data: {
          error_code: errorCode,
          message: String(message),
          detail: upstream,
        },
      });
    }
  }

  // Standalone dashboard fallback: deterministic valuation roll-up + commissioning preview response
  const nowIso = new Date().toISOString();
  const components = Array.isArray(body?.components) ? body.components : [];
  const assemblyCosts = Array.isArray(body?.assembly_cost_lines) ? body.assembly_cost_lines : [];
  const checklist = Array.isArray(body?.operator_checklist) ? body.operator_checklist : [];
  const assetId = String(body?.asset_id || "AST-NEW-01").trim();
  const currency = String(body?.currency || "KES").toUpperCase();

  const valuation = computeLiveAssetValuation(components, assemblyCosts, currency);
  const normalizedComponents = components.map((c: any, idx: number) => ({
    ...c,
    line_value: Math.round((Number(c.qty) || 0) * (Number(c.valuation_rate) || 0) * 100) / 100,
    spawned_filter_unit_id: c.is_filter_consumable
      ? `FU-${assetId.replace(/[^A-Za-z0-9_-]+/g, "-").toUpperCase()}-${String(idx + 1).padStart(2, "0")}`
      : null,
  }));

  const filterUnits = normalizedComponents
    .filter((c: any) => c.is_filter_consumable)
    .map((c: any) => ({
      unit_id: c.spawned_filter_unit_id,
      asset_id: assetId,
      unit_name: c.item_name,
      technology_type: c.technology_type || "Sand_Multimedia",
      head_type: c.head_type || "MANUAL",
      rated_capacity_m3: Number(c.rated_volume_capacity_m3) || 1000,
      rated_contaminant_load: c.rated_contaminant_load ?? null,
      auto_schedule_mode: c.head_type === "AUTOMATIC" ? c.auto_schedule_mode || "DAILY" : null,
      auto_interval_days: c.head_type === "AUTOMATIC" ? Number(c.auto_interval_days) || 1 : null,
      auto_cycles_per_interval: c.head_type === "AUTOMATIC" ? Number(c.auto_cycles_per_interval) || 1 : null,
      operator_check_cadence: c.head_type === "AUTOMATIC" ? c.operator_check_cadence || "WEEKLY" : null,
      auto_head_configured_schedule:
        c.head_type === "AUTOMATIC" ? formatAutoBackwashSchedule(c) : null,
      lifecycle_status: "Healthy",
    }));

  const slug = assetId.replace(/[^A-Za-z0-9_-]+/g, "-").toUpperCase();
  const buildId = body?.build_id || `bld-${Date.now()}`;
  const qrTokenId = `QR-${slug}`;
  const channelId = `asset-${assetId}`;

  return {
    build: {
      ...body,
      build_id: buildId,
      build_code: body?.build_code || `BLD-${slug}`,
      currency,
      ...valuation,
      components: normalizedComponents,
      operator_checklist: checklist,
      status: "Commissioned",
      erpnext_bom_id: `BOM-${slug}-001`,
      erpnext_stock_entry_id: `MAT-STE-BLD-${slug.slice(0, 8)}`,
      erpnext_asset_id: `ERP-AST-${slug}`,
      qr_token_id: qrTokenId,
      chat_channel_id: channelId,
      commissioned_at: nowIso,
    },
    valuation,
    filter_units: filterUnits,
    asset_qr_access: {
      qr_token_id: qrTokenId,
      asset_id: assetId,
      site_name: body?.site_name || "",
      site_lat: Number(body?.site_lat || 0),
      site_lng: Number(body?.site_lng || 0),
      geofence_radius_m: Number(body?.geofence_radius_m || 200),
      allowed_contacts: body?.allowed_contacts || [],
      is_active: true,
    },
    chat_channel: {
      channel_id: channelId,
      asset_id: assetId,
      channel_name: `#asset-${assetId}`,
      site_name: body?.site_name || "",
      system_type: body?.system_type || "RO_Plant",
    },
    commissioned_card: {
      message_id: `eng-commissioned-${buildId}`,
      channel_id: channelId,
      asset_id: assetId,
      sender_type: "ENGINE_PROGRAM",
      sender_name: "Purveyor Engine",
      message_kind: "ASSET_COMMISSIONED_CARD",
      body_text: `Asset Commissioned: ${body?.asset_name || assetId} (${assetId}) at ${body?.site_name || "Site"} • ${filterUnits.length} filter unit(s) • ${checklist.length} operator checklist item(s) • Baseline: ${Number(body?.baseline_meter_reading_m3 || 0).toFixed(2)} m³ • Build Value: ${currency} ${valuation.total_asset_build_value.toLocaleString("en-KE", { minimumFractionDigits: 2 })}`,
      server_received_at: nowIso,
    },
    server_time_utc: nowIso,
  };
});
