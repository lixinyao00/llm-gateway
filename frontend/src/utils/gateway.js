// 网关接入与计费配置来自 GET /api/auth/me 的 gateway 字段。
export const FALLBACK_BASE_PATH = '/v1'
export const FALLBACK_TOKEN_PRICE_MICROS = 1
export const FALLBACK_MAX_OUTPUT_TOKENS = 1024

export function normalizeBasePath(raw) {
  let path = typeof raw === 'string' && raw.trim() ? raw.trim() : FALLBACK_BASE_PATH
  if (!path.startsWith('/')) path = '/' + path
  if (path.length > 1) path = path.replace(/\/+$/, '')
  return path || FALLBACK_BASE_PATH
}

export function gatewayBasePath(user) {
  return normalizeBasePath(user?.gateway?.basePath)
}

export function gatewayBaseUrl(user) {
  const path = gatewayBasePath(user)
  const origin = typeof window !== 'undefined' ? window.location.origin : ''
  return `${origin}${path === '/' ? '' : path}`
}

export function gatewayTokenPriceMicros(user) {
  const n = Number(user?.gateway?.tokenPriceMicros)
  return Number.isFinite(n) && n >= 0 ? Math.round(n) : FALLBACK_TOKEN_PRICE_MICROS
}

export function gatewayDefaultMaxOutputTokens(user) {
  const n = Number(user?.gateway?.defaultMaxOutputTokens)
  return Number.isFinite(n) && n > 0 ? Math.round(n) : FALLBACK_MAX_OUTPUT_TOKENS
}

export const FALLBACK_PRICE_MICROS_PER_MILLION = 1_000_000

function normalizePriceMicros(raw) {
  if (raw === null || raw === undefined || raw === '') return FALLBACK_PRICE_MICROS_PER_MILLION
  const n = Number(raw)
  return Number.isFinite(n) && n >= 0 ? Math.round(n) : FALLBACK_PRICE_MICROS_PER_MILLION
}

export function gatewayModels(user) {
  const list = Array.isArray(user?.gateway?.models) ? user.gateway.models : []
  const seen = new Set()
  const result = []
  for (const item of list) {
    if (!item || typeof item.id !== 'string') continue
    const id = item.id.trim()
    if (!id || seen.has(id)) continue
    seen.add(id)
    result.push({
      id,
      status: String(item.status || '').toUpperCase(),
      inputMicrosPerMillion: normalizePriceMicros(item.inputMicrosPerMillion),
      cachedInputMicrosPerMillion: normalizePriceMicros(item.cachedInputMicrosPerMillion),
      outputMicrosPerMillion: normalizePriceMicros(item.outputMicrosPerMillion),
      customPricing: !!item.customPricing,
    })
  }
  return result
}

export function availableGatewayModels(user) {
  return gatewayModels(user).filter((m) => m.status === 'AVAILABLE')
}

export function modelStatusLabel(status) {
  const s = String(status || '').toUpperCase()
  if (s === 'AVAILABLE') return '可用'
  if (s === 'UNAVAILABLE') return '暂不可用'
  if (s === 'DISABLED') return '已禁用'
  return '未知状态'
}

export const KEY_PLACEHOLDER = '<YOUR_API_KEY>'
export const MODEL_PLACEHOLDER = '<YOUR_MODEL>'

// 最小 curl 示例只使用占位符，不包含明文 Key
export function buildCurlExample(baseUrl) {
  return [
    `curl ${baseUrl}/chat/completions \\`,
    `  -H "Authorization: Bearer ${KEY_PLACEHOLDER}" \\`,
    `  -H "Content-Type: application/json" \\`,
    `  -d '{"model":"${MODEL_PLACEHOLDER}","messages":[{"role":"user","content":"你好"}],"max_tokens":128}'`,
  ].join('\n')
}
