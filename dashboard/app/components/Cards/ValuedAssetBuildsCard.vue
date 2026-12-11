<script setup lang="ts">
import { h, resolveComponent } from 'vue'
import type { TableColumn } from '@nuxt/ui'
import {
  formatKes,
  formatSystemTypeLabel,
  type OverviewAssetBuildRow,
} from '~/utils/overviewAnalytics'

defineProps<{
  assetBuilds: OverviewAssetBuildRow[]
}>()

const columns: TableColumn<OverviewAssetBuildRow>[] = [
  {
    accessorKey: 'asset_name',
    header: 'Asset System & Channel',
    cell: (ctx) => {
      const row = ctx.row.original
      return h('div', { class: 'flex flex-col gap-0.5' }, [
        h('span', { class: 'font-semibold text-default text-sm' }, row.asset_name),
        h('div', { class: 'flex flex-wrap items-center gap-1.5' }, [
          h(
            'span',
            { class: 'text-xs text-toned font-mono' },
            `${row.asset_id} • ${formatSystemTypeLabel(row.system_type)}`,
          ),
          row.channel_handle
            ? h(
                resolveComponent('NuxtLink'),
                {
                  to: { path: '/operations', query: { channel: row.channel_handle } },
                  class: 'w-fit',
                },
                () =>
                  h(resolveComponent('UBadge'), {
                    label: row.channel_handle,
                    color: 'primary',
                    variant: 'subtle',
                    size: 'xs',
                    class: 'font-mono',
                  }),
              )
            : null,
        ]),
      ])
    },
  },
  {
    accessorKey: 'client_name',
    header: 'Client & Filters',
    cell: (ctx) => {
      const row = ctx.row.original
      return h('div', { class: 'flex flex-col' }, [
        h('span', { class: 'text-sm text-default' }, row.client_name),
        h(
          'span',
          { class: 'text-xs text-toned' },
          `${row.site_name} • ${row.filter_consumables_count} filter unit(s)`,
        ),
      ])
    },
  },
  {
    accessorKey: 'total_value_kes',
    header: 'Assembled Value',
    cell: (ctx) => {
      const row = ctx.row.original
      return h('div', { class: 'flex flex-col text-right' }, [
        h('span', { class: 'text-sm font-semibold text-default' }, formatKes(row.total_value_kes)),
        h(
          'span',
          { class: 'text-xs text-toned' },
          `BOM ${formatKes(row.components_value_kes)}`,
        ),
      ])
    },
  },
  {
    accessorKey: 'status',
    header: 'Lifecycle',
    cell: (ctx) => {
      const status = String(ctx.row.getValue('status') || 'Draft')
      return h(resolveComponent('UBadge'), {
        label: status,
        color: status === 'Commissioned' ? 'success' : status === 'Draft' ? 'warning' : 'neutral',
        variant: 'subtle',
      })
    },
  },
]
</script>

<template>
  <UCard class="w-full">
    <div class="flex items-center justify-between gap-2 mb-3">
      <div>
        <h3 class="text-base font-semibold text-highlighted">Valued Asset System Builds</h3>
        <p class="text-xs text-toned">BOM components + assembly valuation (KES) linked to #asset-* channels</p>
      </div>
      <UButton to="/asset-builder" variant="ghost" size="xs" trailing-icon="i-lucide-arrow-right">
        Open Builder
      </UButton>
    </div>
    <UTable
      v-if="assetBuilds.length > 0"
      :columns="columns"
      :data="assetBuilds"
      class="w-full"
      :ui="{
        root: 'bg-transparent dark:bg-transparent !border-hidden dark:border-hidden',
      }"
    />
    <div v-else class="py-8 text-center text-sm text-toned">
      No asset system builds match the current filters.
    </div>
  </UCard>
</template>
