import { api } from './http'

// ---- 认证 ----
export const authApi = {
  register: (username, password) => api.post('/api/auth/register', { username, password }),
  login: (username, password) => api.post('/api/auth/login', { username, password }),
  me: () => api.get('/api/auth/me'),
}

// ---- API Key ----
export const keysApi = {
  list: (params) => api.get('/api/keys', params),
  create: (payload) => api.post('/api/keys', payload),
  update: (id, patch) => api.put(`/api/keys/${id}`, patch),
  revoke: (id) => api.post(`/api/keys/${id}/revoke`),
}

// ---- 统计与日志 ----
export const statsApi = {
  overview: (params) => api.get('/api/stats/overview', params),
  logs: (params) => api.get('/api/logs', params),
}

// ---- 管理 ----
export const adminApi = {
  channels: () => api.get('/api/admin/channels'),
  createChannel: (payload) => api.post('/api/admin/channels', payload),
  updateChannel: (id, payload) => api.put(`/api/admin/channels/${id}`, payload),
  setChannelStatus: (id, status) => api.put(`/api/admin/channels/${id}/status`, { status }),
  users: () => api.get('/api/admin/users'),
  setUserQuota: (id, quotaLimitMicros) =>
    api.put(`/api/admin/users/${id}/quota`, { quotaLimitMicros }),
  setUserStatus: (id, status) => api.put(`/api/admin/users/${id}/status`, { status }),
  health: () => api.get('/api/admin/health/channels'),
  pricing: () => api.get('/api/admin/pricing'),
  savePricing: (payload) => api.put('/api/admin/pricing', payload),
  deletePricing: (model) => api.del('/api/admin/pricing', { model }),
}
