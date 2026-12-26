import { createApp } from 'vue'
import { createPinia } from 'pinia'
import ElementPlus from 'element-plus'
import 'element-plus/dist/index.css'
import 'element-plus/theme-chalk/dark/css-vars.css'
import './styles/theme.css'
import './styles/global.css'
import './styles/utilities.css'
import ElementPlusX from 'vue-element-plus-x'
import App from './App.vue'
import { router } from './router'
import { i18n, initAppLocale } from './locales'
import AuthPermission from './components/AuthPermission.vue'
import { installGlobalErrorHandler } from './api/errorHandler'

async function bootstrap() {
  await initAppLocale()
  const app = createApp(App)
  installGlobalErrorHandler(app)
  app.use(createPinia())
  app.use(i18n)
  app.use(router)
  app.use(ElementPlus)
  app.use(ElementPlusX)
  app.component('AuthPermission', AuthPermission)
  app.mount('#app')
}

void bootstrap()
