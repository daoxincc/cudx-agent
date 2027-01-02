import { fileURLToPath, URL } from 'node:url'
import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'
import Components from 'unplugin-vue-components/vite'
import { ElementPlusResolver } from 'unplugin-vue-components/resolvers'

const FALLBACK_PROXY_TARGET = 'http://localhost:8090'

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), '')
  const proxyTarget = env.VITE_API_PROXY_TARGET || FALLBACK_PROXY_TARGET
  const proxyOptions = {
    target: proxyTarget,
    changeOrigin: true,
    secure: proxyTarget.startsWith('https://'),
    cookieDomainRewrite: ''
  }

  return {
    plugins: [
      vue(),
      Components({
        // 仅按需解析 Element Plus 组件与指令，保持项目自定义组件显式导入
        dirs: [],
        dts: false,
        resolvers: [
          ElementPlusResolver({
            importStyle: process.env.VITEST ? false : 'css',
            directives: true
          })
        ]
      })
    ],
    resolve: {
      alias: {
        '@': fileURLToPath(new URL('./src', import.meta.url))
      }
    },
    build: {
      rollupOptions: {
        output: {
          manualChunks(id) {
            if (!id.includes('node_modules')) {
              return undefined
            }
            if (
              id.includes('/vue/') ||
              id.includes('/@vue/') ||
              id.includes('/vue-router/') ||
              id.includes('/pinia/') ||
              id.includes('/vue-i18n/') ||
              id.includes('/@intlify/') ||
              id.includes('/@vueuse/')
            ) {
              return 'vendor-vue'
            }
            if (id.includes('/axios/')) {
              return 'vendor-http'
            }
            return undefined
          }
        }
      }
    },
    server: {
      port: 5173,
      proxy: {
        '/api': proxyOptions,
        '/oauth2': proxyOptions,
        '/.well-known': proxyOptions,
        '/userinfo': proxyOptions
      }
    }
  }
})
