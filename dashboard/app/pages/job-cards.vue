<script setup lang="ts">
type ChecklistItem = { id: string; label: string; required: boolean; checked: boolean }
type JobStatus = 'Assigned' | 'Accepted' | 'En Route' | 'Arrived' | 'Pre-Site Checklist' | 'In Progress' | 'Post-Site Checklist' | 'Billing & Sign-Off' | 'Completed'
type JobCard = {
  id: string; number: string; client: string; site: string; asset: string; system: string
  type: string; urgency: string; scheduled: string; status: JobStatus
  pre: ChecklistItem[]; post: ChecklistItem[]
}

const statusSteps: JobStatus[] = ['Assigned', 'Accepted', 'En Route', 'Arrived', 'Pre-Site Checklist', 'In Progress', 'Post-Site Checklist', 'Billing & Sign-Off', 'Completed']
const defaultPre = (system: string): ChecklistItem[] => [
  ['ppe', 'PPE and electrical lockout safety verified'],
  ['access', 'Site access and plant-room clearance confirmed'],
  ['utilities', 'Power supply and water feed confirmed'],
  ['tools', 'Service tools, meters and spare parts ready'],
  ['system', `${system} pre-service condition recorded`],
].map(([id, label]) => ({ id: `pre-${id}`, label, required: true, checked: false }))
const defaultPost = (system: string): ChecklistItem[] => [
  ['leaks', 'Zero leaks under operating pressure'],
  ['panel', 'Control panel closed and alarms cleared'],
  ['clean', 'Work area cleaned and spent parts removed'],
  ['handover', 'Operator briefed on restored parameters'],
  ['verification', `${system} output verified against target`],
].map(([id, label]) => ({ id: `post-${id}`, label, required: true, checked: false }))

const jobs = ref<JobCard[]>([
  { id: '1', number: 'JC-20261210-001', client: 'Highlands Dairy Ltd', site: 'Limuru Bottling Plant', asset: 'RO-PLANT-01', system: 'RO Plant', type: 'Quarterly Preventive', urgency: 'High', scheduled: 'Today, 09:00', status: 'Assigned', pre: defaultPre('RO Plant'), post: defaultPost('RO Plant') },
  { id: '2', number: 'JC-20261210-002', client: 'Highlands Dairy Ltd', site: 'Nairobi Depot', asset: 'MILK-ATM-07', system: 'Milk ATM', type: 'Fault / Complaint', urgency: 'Critical', scheduled: 'Today, 11:30', status: 'In Progress', pre: defaultPre('Milk ATM'), post: defaultPost('Milk ATM') },
])
const selectedId = ref('1')
const showBuilder = ref(false)
const search = ref('')
const selected = computed(() => jobs.value.find(job => job.id === selectedId.value))
const filteredJobs = computed(() => jobs.value.filter(job => `${job.number} ${job.client} ${job.site} ${job.asset}`.toLowerCase().includes(search.value.toLowerCase())))

const form = reactive({ client: '', site: '', asset: '', system: 'RO Plant', type: 'Quarterly Preventive', urgency: 'Normal', scheduled: '' })
function resetForm() { Object.assign(form, { client: '', site: '', asset: '', system: 'RO Plant', type: 'Quarterly Preventive', urgency: 'Normal', scheduled: '' }) }
function createJobCard() {
  if (!form.client || !form.site || !form.asset) return
  const id = crypto.randomUUID()
  const card: JobCard = { id, number: `JC-${new Date().toISOString().slice(0, 10).replaceAll('-', '')}-${jobs.value.length + 1}` , client: form.client, site: form.site, asset: form.asset, system: form.system, type: form.type, urgency: form.urgency, scheduled: form.scheduled || 'Unscheduled', status: 'Assigned', pre: defaultPre(form.system), post: defaultPost(form.system) }
  jobs.value.unshift(card); selectedId.value = id; showBuilder.value = false; resetForm()
}
function toggleRequired(list: ChecklistItem[], item: ChecklistItem) { item.required = !item.required; item.checked = false }
function toggleChecked(item: ChecklistItem) { item.checked = !item.checked }
function advance(job: JobCard) {
  const index = statusSteps.indexOf(job.status)
  if (job.status === 'Pre-Site Checklist' && !job.pre.filter(item => item.required).every(item => item.checked)) return
  if (job.status === 'Post-Site Checklist' && !job.post.filter(item => item.required).every(item => item.checked)) return
  if (index < statusSteps.length - 1) job.status = statusSteps[index + 1]
}
function requiredComplete(items: ChecklistItem[]) { return items.filter(item => item.required).every(item => item.checked) }
</script>

<template>
  <section class="space-y-6 p-4 md:p-8">
    <div class="flex flex-col justify-between gap-4 md:flex-row md:items-center">
      <div><h1 class="text-2xl font-bold">Job Cards</h1><p class="text-muted">Create, dispatch and complete field-service work in order.</p></div>
      <UButton icon="i-lucide-plus" @click="showBuilder = true">Build Job Card</UButton>
    </div>

    <div class="grid grid-cols-2 gap-3 md:grid-cols-4">
      <UCard><p class="text-muted text-sm">Assigned</p><p class="text-2xl font-bold">{{ jobs.filter(j => j.status === 'Assigned').length }}</p></UCard>
      <UCard><p class="text-muted text-sm">In progress</p><p class="text-2xl font-bold">{{ jobs.filter(j => !['Assigned', 'Completed'].includes(j.status)).length }}</p></UCard>
      <UCard><p class="text-muted text-sm">Checklist gates</p><p class="text-2xl font-bold">{{ jobs.filter(j => ['Pre-Site Checklist', 'Post-Site Checklist'].includes(j.status)).length }}</p></UCard>
      <UCard><p class="text-muted text-sm">Completed</p><p class="text-2xl font-bold">{{ jobs.filter(j => j.status === 'Completed').length }}</p></UCard>
    </div>

    <div class="grid gap-6 lg:grid-cols-[360px_1fr]">
      <UCard>
        <div class="mb-4 flex items-center justify-between"><h2 class="font-semibold">Field-service queue</h2><UBadge>{{ jobs.length }}</UBadge></div>
        <UInput v-model="search" icon="i-lucide-search" placeholder="Search job, client, site or asset" class="mb-4" />
        <div class="space-y-2">
          <button v-for="job in filteredJobs" :key="job.id" class="w-full rounded-lg border p-3 text-left hover:bg-elevated" :class="selectedId === job.id ? 'border-primary bg-elevated' : 'border-default'" @click="selectedId = job.id">
            <div class="flex justify-between gap-2"><span class="font-semibold">{{ job.number }}</span><UBadge :color="job.urgency === 'Critical' ? 'error' : job.urgency === 'High' ? 'warning' : 'neutral'" variant="subtle">{{ job.urgency }}</UBadge></div>
            <p class="text-sm">{{ job.client }} · {{ job.asset }}</p><p class="text-muted text-xs">{{ job.status }} · {{ job.scheduled }}</p>
          </button>
        </div>
      </UCard>

      <UCard v-if="selected">
        <div class="flex flex-col justify-between gap-3 md:flex-row"><div><p class="text-muted text-sm">{{ selected.number }}</p><h2 class="text-xl font-bold">{{ selected.client }} · {{ selected.asset }}</h2><p class="text-muted">{{ selected.site }} · {{ selected.system }} · {{ selected.type }}</p></div><UBadge size="lg">{{ selected.status }}</UBadge></div>
        <div class="my-6 grid grid-cols-3 gap-2 md:grid-cols-9"><div v-for="(step, index) in statusSteps" :key="step" class="text-center"><div class="mx-auto mb-1 h-2 rounded" :class="statusSteps.indexOf(selected.status) >= index ? 'bg-primary' : 'bg-accented'"></div><span class="text-muted text-[10px]">{{ index + 1 }}. {{ step }}</span></div></div>
        <div class="mb-6 flex justify-end"><UButton :disabled="selected.status === 'Completed' || (selected.status === 'Pre-Site Checklist' && !requiredComplete(selected.pre)) || (selected.status === 'Post-Site Checklist' && !requiredComplete(selected.post))" @click="advance(selected)">{{ selected.status === 'Billing & Sign-Off' ? 'Complete & Sign Off' : 'Next Step' }}</UButton></div>

        <div class="grid gap-4 md:grid-cols-2">
          <UCard><template #header><div class="flex justify-between"><h3 class="font-semibold">Pre-site checklist</h3><UBadge :color="requiredComplete(selected.pre) ? 'success' : 'warning'">{{ selected.pre.filter(i => i.checked).length }}/{{ selected.pre.length }}</UBadge></div></template><div class="space-y-2"><label v-for="item in selected.pre" :key="item.id" class="flex items-start gap-2 text-sm"><UCheckbox :model-value="item.checked" @update:model-value="toggleChecked(item)" /><span :class="item.checked ? 'line-through text-muted' : ''">{{ item.label }} <span v-if="item.required" class="text-error">*</span></span><UButton class="ml-auto" size="xs" variant="ghost" @click="toggleRequired(selected.pre, item)">{{ item.required ? 'Optional' : 'Required' }}</UButton></label></div></UCard>
          <UCard><template #header><div class="flex justify-between"><h3 class="font-semibold">Post-site checklist</h3><UBadge :color="requiredComplete(selected.post) ? 'success' : 'warning'">{{ selected.post.filter(i => i.checked).length }}/{{ selected.post.length }}</UBadge></div></template><div class="space-y-2"><label v-for="item in selected.post" :key="item.id" class="flex items-start gap-2 text-sm"><UCheckbox :model-value="item.checked" @update:model-value="toggleChecked(item)" /><span :class="item.checked ? 'line-through text-muted' : ''">{{ item.label }} <span v-if="item.required" class="text-error">*</span></span><UButton class="ml-auto" size="xs" variant="ghost" @click="toggleRequired(selected.post, item)">{{ item.required ? 'Optional' : 'Required' }}</UButton></label></div></UCard>
        </div>
      </UCard>
    </div>

    <UModal v-model:open="showBuilder"><template #content><UCard><template #header><h2 class="text-lg font-semibold">Build a Job Card</h2></template><div class="grid gap-4 md:grid-cols-2"><UInput v-model="form.client" placeholder="Client name" /><UInput v-model="form.site" placeholder="Site name" /><UInput v-model="form.asset" placeholder="Asset ID" /><UInput v-model="form.scheduled" placeholder="Scheduled time" /><UInput v-model="form.system" placeholder="System type" /><USelect v-model="form.type" :items="['Quarterly Preventive', 'Fault / Complaint', 'Installation / Commissioning', 'Other']" /><USelect v-model="form.urgency" :items="['Low', 'Normal', 'High', 'Critical']" /></div><template #footer><div class="flex justify-end gap-2"><UButton variant="ghost" @click="showBuilder = false">Cancel</UButton><UButton :disabled="!form.client || !form.site || !form.asset" @click="createJobCard">Create Job Card</UButton></div></template></UCard></template></UModal>
  </section>
</template>
