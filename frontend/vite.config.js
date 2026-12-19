import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { resolve } from 'node:path'

const root = import.meta.dirname
const outDir = process.env.VITE_BUILD_DIR
  ? resolve(root, process.env.VITE_BUILD_DIR)
  : resolve(root, '../src/main/resources/static')

export default defineConfig({
  plugins: [vue()],
  server: {
    port: 5173,
    proxy: {
      '/api': { target: 'http://localhost:8080', changeOrigin: true },
      '/v1': { target: 'http://localhost:8080', changeOrigin: true },
      '/anthropic': { target: 'http://localhost:8080', changeOrigin: true },
    },
  },
  build: {
    outDir,
    emptyOutDir: true,
  },
})
