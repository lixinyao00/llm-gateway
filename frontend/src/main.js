import { createApp } from 'vue'
import App from './App.vue'
import router from './router'
import { fetchMe, logout } from './stores/auth'
import { setUnauthorizedHandler } from './api/http'
import './styles.css'

setUnauthorizedHandler(() => {
  logout()
  if (router.currentRoute.value.path !== '/login') router.push('/login')
})

fetchMe().then(() => {
  createApp(App).use(router).mount('#app')
})
