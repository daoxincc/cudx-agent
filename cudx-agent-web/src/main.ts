import { createApp } from 'vue'
import { createPinia } from 'pinia'
import 'element-plus/theme-chalk/base.css'
import 'element-plus/theme-chalk/dark/css-vars.css'
import 'element-plus/es/components/message/style/css'
import 'element-plus/es/components/message-box/style/css'
import 'element-plus/es/components/notification/style/css'
import 'element-plus/es/components/loading/style/css'
import './styles/theme.css'
import './styles/global.css'
import './styles/utilities.css'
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
  app.component('AuthPermission', AuthPermission)
  app.mount('#app')
}

void bootstrap()
