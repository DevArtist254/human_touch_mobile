<script setup lang="ts">
interface JobCard {
  id: number;
  asset: string;
  client: string;
  location: string;
  status: "Draft" | "In progress" | "Awaiting signature" | "Invoiced";
  date: string;
  technician: string;
  workDone: number;
  parts: number;
  total: number;
  progress: number;
}

const searchQuery = ref("");
const statusFilter = ref("All statuses");
const jobCards: JobCard[] = [
  { id: 264, asset: "RO DIALYSIS 1000LPH", client: "AAR HOSPITAL", location: "Nairobi / Kiambu Road", status: "Awaiting signature", date: "12 May 2026", technician: "Alex Mwangi", workDone: 20500, parts: 7700, total: 66800, progress: 92 },
  { id: 263, asset: "RO 1000 LPH", client: "ICETIC TALA", location: "Machakos / Tala", status: "In progress", date: "10 May 2026", technician: "Brian Otieno", workDone: 18000, parts: 4500, total: 45200, progress: 68 },
  { id: 262, asset: "UF 40M3/H", client: "RUIRU WATER", location: "Kiambu / Ruiru", status: "Invoiced", date: "06 May 2026", technician: "Mary Wanjiku", workDone: 25000, parts: 12400, total: 61400, progress: 100 },
  { id: 261, asset: "MILK ATM", client: "KAREN DAIRY CO-OP", location: "Nairobi / Karen", status: "Draft", date: "02 May 2026", technician: "Peter Kamau", workDone: 0, parts: 0, total: 0, progress: 18 },
  { id: 260, asset: "IRON REMOVAL PLANT", client: "ATHI SPRINGS", location: "Machakos", status: "Awaiting signature", date: "28 Apr 2026", technician: "Alex Mwangi", workDone: 16000, parts: 3200, total: 39200, progress: 88 },
];

const filteredJobs = computed(() => jobCards.filter((job) => {
  const haystack = `${job.id} ${job.asset} ${job.client} ${job.location} ${job.technician}`.toLowerCase();
  return haystack.includes(searchQuery.value.toLowerCase()) && (statusFilter.value === "All statuses" || job.status === statusFilter.value);
}));

const money = (value: number) => `KES ${value.toLocaleString("en-KE")}`;
const statusClass = (status: JobCard["status"]) => ({
  Draft: "status-muted",
  "In progress": "status-blue",
  "Awaiting signature": "status-amber",
  Invoiced: "status-teal",
}[status]);
</script>

<template>
  <div class="job-page min-h-full bg-[#0d192c] px-4 py-5 text-slate-100 md:px-8">
    <header class="mb-5 flex flex-col gap-4 border-b border-[#263b59] pb-5 lg:flex-row lg:items-end lg:justify-between">
      <div><p class="eyebrow">Service operations</p><h1 class="mt-1 text-2xl font-semibold tracking-tight">Created job cards</h1><p class="mt-1 text-sm text-slate-400">Track field work, billable items, signatures, and ERPNext invoicing.</p></div>
      <div class="flex flex-wrap gap-2"><UInput v-model="searchQuery" icon="i-lucide-search" placeholder="Search job cards" class="w-64" :ui="{ base: 'bg-[#111f34] ring-[#304764]' }" /><USelect v-model="statusFilter" :items="['All statuses', 'Draft', 'In progress', 'Awaiting signature', 'Invoiced']" class="w-44" /><UButton icon="i-lucide-plus" label="New job card" color="primary" /></div>
    </header>

    <div class="mb-6 grid gap-3 sm:grid-cols-2 xl:grid-cols-4"><div class="summary-card"><span>Open job cards</span><strong>{{ jobCards.filter((job) => job.status !== 'Invoiced').length }}</strong><small>Needs follow-up</small></div><div class="summary-card"><span>Awaiting signatures</span><strong>{{ jobCards.filter((job) => job.status === 'Awaiting signature').length }}</strong><small class="text-amber-300">Client action</small></div><div class="summary-card"><span>Work completed</span><strong>{{ money(jobCards.reduce((sum, job) => sum + job.workDone, 0)) }}</strong><small>Current period</small></div><div class="summary-card"><span>Billable total</span><strong class="text-teal-300">{{ money(jobCards.reduce((sum, job) => sum + job.total, 0)) }}</strong><small>All created cards</small></div></div>

    <div class="space-y-3"><article v-for="job in filteredJobs" :key="job.id" class="job-card" @click="navigateTo(`/orders/${job.id}`)"><div class="flex flex-col gap-4 lg:flex-row lg:items-center"><div class="min-w-0 flex-1"><div class="flex flex-wrap items-center gap-2"><span class="job-number">Billable job card #{{ job.id }}</span><span class="status-pill" :class="statusClass(job.status)">{{ job.status }}</span></div><h2 class="mt-2 truncate text-base font-semibold">{{ job.asset }}</h2><p class="mt-1 text-xs text-slate-400">{{ job.client }} · {{ job.location }}</p></div><div class="grid grid-cols-2 gap-x-8 gap-y-2 text-xs sm:grid-cols-4"><span class="meta"><small>Service date</small>{{ job.date }}</span><span class="meta"><small>Technician</small>{{ job.technician }}</span><span class="meta"><small>Work done</small>{{ money(job.workDone) }}</span><span class="meta"><small>Grand total</small><b class="text-teal-300">{{ money(job.total) }}</b></span></div><UButton icon="i-lucide-chevron-right" variant="ghost" color="neutral" /></div><div class="mt-4 grid gap-4 border-t border-[#2a405e] pt-4 md:grid-cols-[1fr_auto] md:items-center"><div><div class="mb-2 flex justify-between text-[11px] text-slate-400"><span>Job completion <b class="text-slate-200">{{ job.progress }}%</b></span><span>{{ job.parts ? `${money(job.parts)} parts` : "No parts added" }}</span></div><div class="h-1.5 overflow-hidden rounded-full bg-[#263b59]"><div class="h-full rounded-full bg-teal-400" :style="{ width: `${job.progress}%` }" /></div></div><div class="flex items-center gap-4 text-[11px] text-slate-400"><span><UIcon name="i-lucide-list-checks" class="mr-1" />{{ job.workDone ? "Work items added" : "Work items pending" }}</span><span><UIcon name="i-lucide-pen-line" class="mr-1" />{{ job.status === "Awaiting signature" ? "Signature pending" : "Technician signed" }}</span></div></div></article><div v-if="!filteredJobs.length" class="rounded-lg border border-dashed border-[#304764] p-10 text-center text-slate-400">No job cards match your filters.</div></div>
  </div>
</template>

<style scoped>
.job-page { margin: -0.5rem -1rem -2rem; }.eyebrow { color: #31d6c2; font-size: 10px; font-weight: 700; letter-spacing: .1em; text-transform: uppercase; }.summary-card { border: 1px solid #263b59; border-radius: .6rem; background: #13243b; padding: .8rem 1rem; }.summary-card span, .summary-card small { display: block; color: #91a6bf; font-size: 11px; }.summary-card strong { display: block; margin: .25rem 0; font-size: 1.15rem; }.job-card { cursor: pointer; border: 1px solid #2b4668; border-radius: .65rem; background: #13243b; padding: 1rem; transition: border-color .15s, background .15s; }.job-card:hover { border-color: #22cbb8; background: #172b45; }.job-number { color: #d9e5f2; font-size: 13px; font-weight: 700; }.status-pill { border-radius: 999px; padding: .22rem .55rem; font-size: 10px; }.status-muted { background: #28384d; color: #b8c7d8; }.status-blue { background: #173e63; color: #70c6ff; }.status-amber { background: #513d1c; color: #ffd36a; }.status-teal { background: #124e50; color: #58e5cb; }.meta { color: #d8e3ef; }.meta small { display: block; margin-bottom: .2rem; color: #7f97b0; font-size: 10px; }.meta b { font-weight: 600; }@media (max-width: 800px) { .job-page { margin: -0.5rem -.5rem -2rem; } }
</style>
