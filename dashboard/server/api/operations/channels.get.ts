import {
  buildSeedOperationsChannels,
  type OpsChatChannel,
  type OpsChannelsResponse,
} from '../../../app/utils/operationsWorkspace'

export default defineEventHandler(async (event): Promise<OpsChannelsResponse> => {
  const { apiBase } = getPurveyorBackendConfig(event)

  if (apiBase) {
    try {
      const live = await $fetch<{
        channels?: OpsChatChannel[]
        viewer_role?: string
        scoped_asset_id?: string | null
        server_time_utc?: string
      }>(`${apiBase}/api/ops/chat/channels`, {
        headers: buildPurveyorAdminHeaders(event),
        timeout: 4500,
      })

      if (live && Array.isArray(live.channels) && live.channels.length > 0) {
        return {
          data_source: 'live',
          viewer_role: live.viewer_role || 'Admin',
          scoped_asset_id: live.scoped_asset_id ?? null,
          channels: live.channels,
          server_time_utc: live.server_time_utc || new Date().toISOString(),
        }
      }
    } catch {
      // Backend unreachable or empty — fall back to Purveyor KES operations preview
    }
  }

  return {
    data_source: 'preview',
    viewer_role: 'Admin',
    scoped_asset_id: null,
    channels: buildSeedOperationsChannels(),
    server_time_utc: new Date().toISOString(),
  }
})
