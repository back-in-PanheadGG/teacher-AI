import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { fileURLToPath } from 'node:url'
import { createHash } from 'node:crypto'

export default defineConfig(() => {
  const backendPort = process.env.TEACHER_AI_BACKEND_PORT
  const target = backendPort ? `http://127.0.0.1:${backendPort}` : 'http://localhost:8080'
  const proxy = { target, changeOrigin: true }
  const checkout = createHash('sha256').update(fileURLToPath(new URL('./', import.meta.url))).digest('hex')

  return {
    plugins: [vue(), {
      name: 'teacher-ai-demo',
      configureServer(server) {
        server.middlewares.use((request, response, next) => {
          if (request.url !== '/__teacher-ai-demo') return next()
          response.setHeader('Content-Type', 'application/json')
          response.end(JSON.stringify({ checkout, target }))
        })
      },
    }],
    build: {
      rolldownOptions: {
        output: {
          codeSplitting: {
            groups: [
              { name: 'vue-runtime', test: /node_modules[\\/](?:@vue|vue)[\\/]/ },
              { name: 'element-plus-icons', test: /node_modules[\\/]@element-plus[\\/]icons-vue[\\/]/ },
              { name: 'element-plus', test: /node_modules[\\/](?:element-plus|@element-plus|@floating-ui|@popperjs|async-validator|lodash-es|dayjs|normalize-wheel-es)[\\/]/ },
              { name: 'katex', test: /node_modules[\\/]katex[\\/]/ },
              { name: 'axios', test: /node_modules[\\/]axios[\\/]/ },
            ],
          },
        },
      },
    },
    server: {
      port: 5173,
      strictPort: true,
      proxy: { '/api': proxy, '/swagger-ui': proxy, '/v3': proxy },
    },
  }
})
