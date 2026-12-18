// https://nuxt.com/docs/api/configuration/nuxt-config
export default defineNuxtConfig({
  devtools: { enabled: false },

  modules: ['@nuxt/ui', '@nuxt/eslint', 'nuxt-charts', '@nuxthub/core'],

  css: ['~/assets/css/main.css'],

  app: {
    head: {
      link: [
        { rel: 'preconnect', href: 'https://fonts.googleapis.com' },
        { rel: 'preconnect', href: 'https://fonts.gstatic.com', crossorigin: '' },
        {
          rel: 'stylesheet',
          href: 'https://fonts.googleapis.com/css2?family=Montserrat:ital,wght@0,300..800;1,300..800&display=swap',
        },
      ],
    },
  },

  future: {
    compatibilityVersion: 4
  },

  compatibilityDate: '2024-11-27',

  colorMode: {
    storage: 'localStorage',
    preference: 'light',
  },

  hub: {
    // Enable NuxtHub features as needed
    // database: true,  // Enable D1 database
    // kv: true,        // Enable KV storage
    // blob: true,      // Enable R2 blob storage
    // cache: true,     // Enable cache
  },

  routeRules: {
    '/products/create': { redirect: '/asset-builder' },
    '/products/*/edit': { redirect: '/asset-builder' },
    '/orders': { redirect: '/job-cards' },
    '/orders/**': { redirect: '/job-cards' },
  },

  nitro: {
    preset: process.env.NITRO_PRESET || 'cloudflare-pages',
  },

  runtimeConfig: {
    purveyorApiBaseUrl: process.env.PURVEYOR_API_BASE_URL || 'https://backend.devartist.art',
    purveyorAdminApiKey: process.env.PURVEYOR_ADMIN_API_KEY || 'purveyor-admin-key',
    public: {
      dashboardBaseUrl: process.env.NUXT_PUBLIC_DASHBOARD_BASE_URL || 'https://dashboard.devartist.art',
      backendBaseUrl: process.env.NUXT_PUBLIC_BACKEND_BASE_URL || 'https://backend.devartist.art',
    },
  },
})
