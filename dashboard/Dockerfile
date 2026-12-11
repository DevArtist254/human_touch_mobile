# Stage 1: Build Nuxt 4 dashboard for Node server runtime
FROM node:22-slim AS builder

WORKDIR /app

ENV CI=true

COPY package.json package-lock.json* ./
RUN npm install --legacy-peer-deps --no-audit --no-fund

COPY . .

ENV NITRO_PRESET=node-server
RUN npm run build

# Stage 2: Minimal production runtime
FROM node:22-slim AS runner

WORKDIR /app

ENV NODE_ENV=production \
    HOST=0.0.0.0 \
    PORT=3000

COPY --from=builder /app/.output ./.output

EXPOSE 3000

CMD ["node", ".output/server/index.mjs"]
