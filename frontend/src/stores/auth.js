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
  const token = getToken()
  if (!token) {
    auth.user = null
    auth.loaded = true
    return null
  }
  try {
    const me = await authApi.me()
    if (getToken() === token) auth.user = me
  } catch (e) {
    if (e?.status === 401 && getToken() === token) logout()
  }
  auth.loaded = true
  return auth.user
}

export function logout() {
  setToken('')
  auth.user = null
}
