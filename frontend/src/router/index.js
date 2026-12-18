import { createRouter, createWebHistory } from 'vue-router'
import { auth } from '../stores/auth'

const routes = [
  { path: '/', redirect: '/keys' },
  {
    path: '/login',
    name: 'login',
    component: () => import('../views/LoginView.vue'),
    meta: { public: true, title: '登录' },
  },
  {
    path: '/keys',
    name: 'keys',
    component: () => import('../views/KeysView.vue'),
    meta: { title: 'API Key' },
  },
  {
    path: '/usage',
    name: 'usage',
    component: () => import('../views/UsageView.vue'),
    meta: { title: '用量统计' },
  },
  {
    path: '/admin',
    name: 'admin',
    component: () => import('../views/AdminView.vue'),
    meta: { title: '管理后台', admin: true },
  },
  { path: '/:pathMatch(.*)*', redirect: '/keys' },
]

const router = createRouter({
  history: createWebHistory(),
  routes,
})

router.beforeEach((to) => {
  const loggedIn = !!auth.user
  if (!to.meta.public && !loggedIn) {
    return { path: '/login', query: to.fullPath !== '/keys' ? { redirect: to.fullPath } : {} }
  }
  if (to.path === '/login' && loggedIn) return { path: '/keys' }
  if (to.meta.admin && auth.user?.role !== 'ADMIN') return { path: '/keys' }
  return true
})

export default router
