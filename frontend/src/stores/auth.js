import { reactive, computed } from 'vue'
import { authApi } from '../api'
import { getToken, setToken } from '../api/http'

export const auth = reactive({
  user: null,
  loaded: false,
})

export const isAdmin = computed(() => auth.user?.role === 'ADMIN')

export async function login(username, password) {
  const res = await authApi.login(username, password)
  setToken(res.token)
  auth.user = await authApi.me()
  auth.loaded = true
  return auth.user
}

export async function register(username, password) {
  const me = await authApi.register(username, password)
  auth.user = me
  auth.loaded = true
  return me
}

export async function fetchMe() {
  if (!getToken()) {
    auth.user = null
    auth.loaded = true
    return null
  }
  try {
    auth.user = await authApi.me()
  } catch (e) {
    // 只有明确的 401 才视为登录失效；网络抖动或 5xx 保留当前登录状态
    if (e?.status === 401) {
      setToken('')
      auth.user = null
    }
  }
  auth.loaded = true
  return auth.user
}

// 刷新当前用户信息（含个人剩余额度）；网络短错时静默保留现有状态
export async function refreshMe() {
  if (!getToken()) return null
  try {
    const me = await authApi.me()
    if (me) auth.user = me
    return me
  } catch (e) {
    if (e?.status === 401) {
      setToken('')
      auth.user = null
    }
    return null
  }
}

export function logout() {
  setToken('')
  auth.user = null
}
