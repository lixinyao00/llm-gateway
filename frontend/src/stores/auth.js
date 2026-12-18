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
  } catch {
    setToken('')
    auth.user = null
  }
  auth.loaded = true
  return auth.user
}

export function logout() {
  setToken('')
  auth.user = null
}
