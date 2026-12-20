<script setup lang="ts">
const searchQuery = ref("");
const mobileNavOpen = ref(false);
const closeMobileNav = () => { mobileNavOpen.value = false; };
</script>

<template>
  <NuxtLayout>
    <UApp
      :toaster="{
        position: 'bottom-right',
      }"
    >
      <div class="h-auto min-h-full flex bg-elevated dark:bg-default">
        <LayoutSidebar :mobile-open="mobileNavOpen" @close-mobile="closeMobileNav" />
        <button v-if="mobileNavOpen" type="button" aria-label="Close navigation" class="fixed inset-0 z-30 bg-black/50 md:hidden" @click="closeMobileNav" />

        <div class="w-full">
          <div
            class="flex min-h-14 items-center gap-2 border-b border-default bg-inverted px-3 py-2 dark:bg-default fixed left-0 top-0 right-0 z-20 md:px-4"
          >
            <div class="flex items-center justify-between gap-2">
              <UButton class="md:hidden" icon="i-lucide-menu" variant="ghost" aria-label="Open navigation" :aria-expanded="mobileNavOpen" @click="mobileNavOpen = true" />
              <!-- Logo -->
              <NuxtLink to="/" class="flex items-center justify-start gap-1">
                <div
                  class="rounded flex items-center justify-center w-9 h-9 p-1 rounded-full"
                >
                  <img src="/logo.png" alt="Purveyor Ops logo" >
                </div>
                <h1
                  class="text-lg tracking-tight font-semibold text-inverted dark:text-default"
                >
                  <span class="truncate">Purveyor Ops</span>
                </h1>
              </NuxtLink>

              <UIcon name="i-lucide-chevrons-up-down" />
            </div>

            <UInput
              v-model="searchQuery"
              variant="none"
              class="ml-auto w-10 shrink-0 rounded-lg bg-neutral-800 sm:w-full sm:max-w-lg"
              size="md"
              icon="i-lucide-search"
              placeholder="Search dashboard..."
              aria-label="Search dashboard"
              :ui="{ leadingIcon: 'size-4' }"
            />
            <div class="ml-1 md:mx-2">
              <UButton icon="i-lucide-bell" aria-label="Notifications" class="text-inverted dark:text-default" variant="ghost" />
            </div>
          </div>
          <div class="min-h-full h-auto px-2 pb-8 pt-16 sm:px-0 md:pl-64 md:pt-13.5">
            <NuxtPage />
          </div>
        </div>
      </div>
    </UApp>
  </NuxtLayout>
</template>
