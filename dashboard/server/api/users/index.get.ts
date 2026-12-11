import {
  buildSeedUserGovernanceDirectory,
  type UserGovernanceDirectoryResponse,
} from "../../../app/utils/userAccessGovernance";

export default defineEventHandler(async (): Promise<UserGovernanceDirectoryResponse> => {
  const config = useRuntimeConfig();
  const apiBase = String(
    config.purveyorApiBaseUrl || process.env.PURVEYOR_API_BASE_URL || "",
  ).replace(/\/$/, "");
  const adminKey = process.env.PURVEYOR_ADMIN_API_KEY || "purveyor-admin-key";

  if (apiBase) {
    try {
      const live = await $fetch<Omit<UserGovernanceDirectoryResponse, "data_source">>(
        `${apiBase}/api/admin/users`,
        {
          headers: { "X-Admin-Key": adminKey },
          timeout: 4000,
        },
      );
      if (live && live.has_live_data) {
        return {
          ...live,
          data_source: "live",
        };
      }
    } catch {
      // Backend unreachable — gracefully return Purveyor Kenya preview directory
    }
  }

  return buildSeedUserGovernanceDirectory();
});
