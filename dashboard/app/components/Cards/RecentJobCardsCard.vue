<script setup lang="ts">
import { h, ref, resolveComponent } from 'vue'
import type { TableColumn } from '@nuxt/ui'
import {
  formatKes,
  formatSystemTypeLabel,
  type OverviewActiveChannel,
  type OverviewRecentJobCard,
} from '~/utils/overviewAnalytics'

defineProps<{
  activeChannels: OverviewActiveChannel[]
  jobCards: OverviewRecentJobCard[]
}>()

const activeTab = ref<'channels' | 'jobs'>('channels')

function statusBadgeColor(status: string) {
  if (status === 'Completed') return 'success'
  if (status === 'Pending Client Sign-Off') return 'warning'
  if (status === 'In Progress' || status === 'En Route' || status === 'Arrived') return 'info'
  return 'neutral'
}

function formatActivityTime(iso: string): string {
  const date = new Date(iso)
  if (Number.isNaN(date.getTime())) return 'Recent'
  return date.toLocaleString('en-KE', {
    day: '2-digit',
    month: 'short',
    hour: '2-digit',
    minute: '2-digit',
    hour12: false,
  })
}

const channelColumns: TableColumn<OverviewActiveChannel>[] = [
  {
    accessorKey: 'channel_handle',
    header: 'Channel',
    cell: (ctx) => {
      const row = ctx.row.original
      return h('div', { class: 'flex flex-col gap-0.5' }, [
        h(
          resolveComponent('NuxtLink'),
          {
            to: { path: '/operations', query: { channel: row.channel_handle } },
            class: 'font-mono font-semibold text-sm text-primary hover:underline',
          },
          () => row.channel_handle,
        ),
        h(
          resolveComponent('UBadge'),
          {
            label: row.channel_scope === 'JOB_CARD' ? 'Standalone Job' : 'Asset Channel',
            color: row.channel_scope === 'JOB_CARD' ? 'secondary' : 'primary',
            variant: 'subtle',
            size: 'xs',
            class: 'w-fit',
          },
        ),
      ])
    },
  },
  {
    accessorKey: 'site_name',
    header: 'Site & System',
    cell: (ctx) => {
      const row = ctx.row.original
      return h('div', { class: 'flex flex-col' }, [
        h('span', { class: 'text-sm text-default font-medium' }, row.site_name || 'Field Site'),
        h('span', { class: 'text-xs text-toned' }, formatSystemTypeLabel(row.system_type)),
      ])
    },
  },
  {
    accessorKey: 'last_activity_at',
    header: 'Last Activity',
    cell: (ctx) =>
      h('span', { class: 'text-xs text-toned whitespace-nowrap' }, formatActivityTime(ctx.row.original.last_activity_at)),
  },
  {
    accessorKey: 'unread_alert_count',
    header: 'Alerts',
    cell: (ctx) => {
      const row = ctx.row.original
      return h('div', { class: 'flex items-center justify-end gap-2' }, [
        h(resolveComponent('UBadge'), {
          label: row.unread_alert_count > 0 ? `${row.unread_alert_count} Alert(s)` : 'Synced',
          color: row.unread_alert_count > 0 ? 'warning' : 'success',
          variant: 'subtle',
        }),
        h(
          resolveComponent('UButton'),
          {
            to: { path: '/operations', query: { channel: row.channel_handle } },
            size: 'xs',
            variant: 'ghost',
            icon: 'i-lucide-arrow-up-right',
          },
        ),
      ])
    },
  },
]

const jobColumns: TableColumn<OverviewRecentJobCard>[] = [
  {
    accessorKey: 'job_card_no',
    header: 'Job Card & Channel',
    cell: (ctx) => {
      const row = ctx.row.original
      return h('div', { class: 'flex flex-col gap-0.5' }, [
        h('span', { class: 'font-semibold text-default text-sm' }, row.job_card_no),
        h(
          resolveComponent('NuxtLink'),
          {
            to: { path: '/operations', query: { channel: row.channel_handle } },
            class: 'w-fit',
          },
          () =>
            h(resolveComponent('UBadge'), {
              label: row.channel_handle,
              color: row.channel_scope === 'JOB_CARD' ? 'secondary' : 'primary',
              variant: 'subtle',
              size: 'xs',
              class: 'font-mono',
            }),
        ),
      ])
    },
  },
  {
    accessorKey: 'client_name',
    header: 'Client & Site',
    cell: (ctx) => {
      const row = ctx.row.original
      return h('div', { class: 'flex flex-col' }, [
        h('span', { class: 'text-sm text-default font-medium' }, row.client_name),
        h('span', { class: 'text-xs text-toned' }, row.site_name || formatSystemTypeLabel(row.system_type)),
      ])
    },
  },
  {
    accessorKey: 'grand_total_kes',
    header: 'Billed Total',
    cell: (ctx) => {
      const row = ctx.row.original
      return h('div', { class: 'flex flex-col text-right' }, [
        h('span', { class: 'text-sm font-semibold text-default' }, formatKes(row.grand_total_kes)),
        row.upward_adjustment_kes > 0
          ? h(
              'span',
              { class: 'text-xs text-success-600 dark:text-success-400' },
              `+${formatKes(row.upward_adjustment_kes)} adj`,
            )
          : null,
      ])
    },
  },
  {
    accessorKey: 'status',
    header: 'Status',
    cell: (ctx) => {
      const status = String(ctx.row.getValue('status') || 'Assigned')
      return h(resolveComponent('UBadge'), {
        label: status,
        color: statusBadgeColor(status),
        variant: 'subtle',
      })
    },
  },
]
</script>

<template>
  <UCard class="w-full">
    <div class="flex flex-wrap items-center justify-between gap-2 mb-3">
      <div>
        <h3 class="text-base font-semibold text-highlighted">
          {{ activeTab === 'channels' ? 'Active Asset & Job Channels' : 'Recent Dispatched Job Cards' }}
        </h3>
        <p class="text-xs text-toned">
          {{
            activeTab === 'channels'
              ? 'Live #asset-* & #job-* operations channels, alerts, and quick jump'
              : 'Job card dispatches routed to #asset-* or standalone #job-* channels'
          }}
        </p>
      </div>
      <div class="flex items-center gap-1.5">
        <UButton
          size="xs"
          :variant="activeTab === 'channels' ? 'solid' : 'outline'"
          @click="activeTab = 'channels'"
        >
          Channels ({{ activeChannels.length }})
        </UButton>
        <UButton
          size="xs"
          :variant="activeTab === 'jobs' ? 'solid' : 'outline'"
          @click="activeTab = 'jobs'"
        >
          Job Cards ({{ jobCards.length }})
        </UButton>
        <UButton
          :to="activeTab === 'channels' ? '/operations' : '/job-cards'"
          variant="ghost"
          size="xs"
          trailing-icon="i-lucide-arrow-right"
        >
          Open
        </UButton>
      </div>
    </div>

    <template v-if="activeTab === 'channels'">
      <UTable
        v-if="activeChannels.length > 0"
        :columns="channelColumns"
        :data="activeChannels"
        :ui="{ root: 'bg-transparent dark:bg-transparent !border-hidden dark:border-hidden' }"
      />
      <div v-else class="py-8 text-center text-sm text-toned">
        No active channels match the current filters.
      </div>
    </template>
    <template v-else>
      <UTable
        v-if="jobCards.length > 0"
        :columns="jobColumns"
        :data="jobCards"
        :ui="{ root: 'bg-transparent dark:bg-transparent !border-hidden dark:border-hidden' }"
      />
      <div v-else class="py-8 text-center text-sm text-toned">
        No job cards match the current filters.
      </div>
    </template>
  </UCard>
</template>
