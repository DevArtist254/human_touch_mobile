import {
  buildSeedUserGovernanceDirectory,
  recomputeGovernanceSummary,
  type StaffAccountRow,
  type UserGovernanceDirectoryResponse,
} from "../../../app/utils/userAccessGovernance";

function sanitizeStatusMessage(raw: unknown, fallback: string): string {
  const cleaned = String(raw || fallback)
    .replace(/[\r\n\t]+/g, " ")
    .replace(/[^\x20-\x7E]/g, "")
    .trim();
  return (cleaned || fallback).slice(0, 180);
}

export default defineEventHandler(async (event): Promise<UserGovernanceDirectoryResponse> => {
  const { apiBase } = getPurveyorBackendConfig(event);

  if (apiBase) {
    const headers = buildPurveyorAdminHeaders(event);
    try {
      const live = await $fetch<Omit<UserGovernanceDirectoryResponse, "data_source">>(
        `${apiBase}/api/admin/users`,
        {
          headers,
          timeout: 8000,
        },
      );
      if (live) {
        return {
          ...live,
          data_source: "live",
        };
      }
    } catch (err: any) {
      const statusCode = Number(err?.statusCode || err?.response?.status || 502);

      // If /api/admin/users encounters a backend 5xx error, fall back to /api/ops/technicians
      // so Job Cards & Users pages still receive live technician accounts instead of crashing.
      if (statusCode >= 500) {
        try {
          const opsRes = await $fetch<{
            technicians?: Array<Record<string, any>>;
            server_time_utc?: string;
          }>(`${apiBase}/api/ops/technicians?include_inactive=true`, {
            headers,
            timeout: 8000,
          });
          if (opsRes && Array.isArray(opsRes.technicians)) {
            const accounts: StaffAccountRow[] = opsRes.technicians.map((t) => {
              const isActive = Boolean(t.is_active ?? true);
              return {
                technician_id: String(t.technician_id || t.username || ""),
                username: String(t.username || t.technician_id || ""),
                full_name: String(t.full_name || t.username || t.technician_id || ""),
                role: String(t.role || "Technician"),
                profile_photo_url: typeof t.profile_photo_url === "string" ? t.profile_photo_url : null,
                is_active: isActive,
                status: isActive ? "Active" : "Suspended",
                created_at: String(t.created_at || new Date().toISOString()),
                devices_count: 0,
                primary_device_id: null,
                primary_device_label: null,
                primary_device_status: "Unbound",
                active_job_cards_count: 0,
                active_sessions_count: 0,
              };
            }).filter((a) => a.technician_id.length > 0);

            return {
              data_source: "live",
              has_live_data: accounts.length > 0,
              accounts,
              devices: [],
              qr_contacts: [],
              summary: recomputeGovernanceSummary(accounts, [], [], 0),
              server_time_utc: opsRes.server_time_utc || new Date().toISOString(),
            };
          }
        } catch {
          // Proceed to surface sanitized error below
        }
      }

      const data = err?.data || err?.response?._data;
      throw createError({
        statusCode: statusCode >= 400 && statusCode < 600 ? statusCode : 502,
        statusMessage: sanitizeStatusMessage(
          data?.message || data?.detail || err?.message,
          "Failed to load users from Purveyor backend",
        ),
        data,
      });
    }
  }

  return buildSeedUserGovernanceDirectory();
});
