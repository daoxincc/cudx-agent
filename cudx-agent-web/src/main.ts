import { createApp } from 'vue'
import { createPinia } from 'pinia'
import ElementPlus from 'element-plus'
import 'element-plus/dist/index.css'
import './styles/global.css'
import ElementPlusX from 'vue-element-plus-x'
import App from './App.vue'
import { router } from './router'
import AuthPermission from './components/AuthPermission.vue'

const app = createApp(App)
app.use(createPinia())
app.use(router)
app.use(ElementPlus)
app.use(ElementPlusX)
app.component('AuthPermission', AuthPermission)
app.mount('#app')
