# syntax=docker/dockerfile:1
# ==============================================================================
# Teacher-AI 前端全量容器镜像（Node 22 生产构建 + Nginx 1.27 SPA & SSE 反向代理）
# ==============================================================================

FROM node:22-alpine AS builder
WORKDIR /app

COPY package.json package-lock.json ./
RUN npm ci

COPY . .
ARG VITE_ALLOW_DEMO_AUTH=true
ENV VITE_ALLOW_DEMO_AUTH=${VITE_ALLOW_DEMO_AUTH}
RUN npm run build

FROM nginx:1.27-alpine AS runtime
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=builder /app/dist /usr/share/nginx/html

EXPOSE 80
HEALTHCHECK --interval=15s --timeout=3s --start-period=5s --retries=5 \
  CMD wget -qO- http://127.0.0.1:80/ > /dev/null || exit 1
