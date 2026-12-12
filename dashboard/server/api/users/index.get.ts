import {
  buildSeedUserGovernanceDirectory,
  type UserGovernanceDirectoryResponse,
} from "../../../app/utils/userAccessGovernance";

export default defineEventHandler(async (event): Promise<UserGovernanceDirectoryResponse> => {
  const { apiBase } = getPurveyorBackendConfig(event);

  if (apiBase) {
    try {
      const live = await $fetch<Omit<UserGovernanceDirectoryResponse, "data_source">>(
        `${apiBase}/api/admin/users`,
        {
          headers: buildPurveyorAdminHeaders(event),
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
      const statusCode = err?.statusCode || err?.response?.status || 502;
      const data = err?.data || err?.response?._data;
      throw createError({
        statusCode,
        statusMessage: data?.message || data?.detail || err?.message || "Failed to load users from Purveyor backend",
        data,
      });
    }
  }

  return buildSeedUserGovernanceDirectory();
});
