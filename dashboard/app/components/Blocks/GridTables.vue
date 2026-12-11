<script setup lang="ts">
import CardsRecentJobCardsCard from '../Cards/RecentJobCardsCard.vue'
import CardsValuedAssetBuildsCard from '../Cards/ValuedAssetBuildsCard.vue'
import type { OverviewAnalyticsPayload } from '~/utils/overviewAnalytics'

defineProps<{
  childOrder: [0 | 1, 0 | 1]
  analytics: OverviewAnalyticsPayload
}>()

const cardComponents = [CardsRecentJobCardsCard, CardsValuedAssetBuildsCard] as const
</script>
<template>
  <div class="grid grid-cols-1 gap-6 md:grid-cols-2 xl:grid-cols-6 w-full px-4 md:px-8 mb-6">
    <component
      :is="cardComponents[childOrder[0]]"
      v-bind="
        childOrder[0] === 0
          ? { activeChannels: analytics.active_channels, jobCards: analytics.recent_job_cards }
          : { assetBuilds: analytics.top_asset_builds }
      "
      class="col-span-1 md:col-span-2 xl:col-span-3"
    />
    <component
      :is="cardComponents[childOrder[1]]"
      v-bind="
        childOrder[1] === 0
          ? { activeChannels: analytics.active_channels, jobCards: analytics.recent_job_cards }
          : { assetBuilds: analytics.top_asset_builds }
      "
      class="col-span-1 md:col-span-2 xl:col-span-3"
    />
  </div>
</template>
