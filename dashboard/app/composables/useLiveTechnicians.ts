export interface LiveTechnicianSelectItem {
  id: string
  username: string
  fullName: string
  role: string
  isActive: boolean
  label: string
  value: string
}

export function useLiveTechnicians() {
  const technicians = ref<LiveTechnicianSelectItem[]>([])
  const loading = ref(false)

  const activeTechnicians = computed(() => technicians.value.filter(t => t.isActive))
  const defaultTechnicianId = computed(() => activeTechnicians.value[0]?.id || technicians.value[0]?.id || '')

  async function fetchTechnicians() {
    loading.value = true
    try {
      const res = await $fetch<{ accounts?: Record<string, any>[] }>('/api/users')
      const accounts = Array.isArray(res?.accounts) ? res.accounts : []
      technicians.value = accounts
        .map((a: any) => {
          const id = String(a.technician_id || a.username || '').trim()
          const fullName = String(a.full_name || a.username || id).trim()
          const username = String(a.username || id).trim()
          const role = String(a.role || 'Technician')
          return {
            id,
            username,
            fullName,
            role,
            isActive: Boolean(a.is_active ?? true),
            label: `${fullName} (${id})`,
            value: id,
          }
        })
        .filter(t => t.id.length > 0)
    } catch {
      technicians.value = []
    } finally {
      loading.value = false
    }
  }

  onMounted(() => {
    void fetchTechnicians()
  })

  return {
    technicians,
    activeTechnicians,
    defaultTechnicianId,
    loading,
    fetchTechnicians,
  }
}
