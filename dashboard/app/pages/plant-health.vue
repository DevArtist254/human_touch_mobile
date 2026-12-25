<script setup lang="ts">
const route = useRoute();

const targetQuery: Record<string, string> = {
  tab: "ro-health",
};
if (typeof route.query.assetId === "string" && route.query.assetId.trim()) {
  targetQuery.assetId = route.query.assetId.trim();
}

await navigateTo(
  {
    path: "/analytics",
    query: targetQuery,
  },
  { replace: true },
);
</script>

<template>
  <div class="p-8 text-sm text-muted">
    Redirecting to RO &amp; Asset Analytics...
  </div>
</template>
