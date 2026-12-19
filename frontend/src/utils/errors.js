// 控制台后端错误信息中文化。未命中的信息保持原文，避免丢失编号或异常详情。
const FIELD_LABELS = {
  username: '用户名',
  password: '密码',
  keyName: '名称',
  allowedModels: '允许的模型',
  rpmLimit: 'RPM 限制',
  quotaLimitMicros: '额度上限',
  inputMicrosPerMillion: '输入单价',
  cachedInputMicrosPerMillion: '缓存读取单价',
  outputMicrosPerMillion: '输出单价',
  expiresAt: '过期时间',
  name: '名称',
  provider: 'Provider',
  baseUrl: 'Base URL',
  apiKey: 'API Key',
  models: '模型列表',
  weight: '权重',
  status: '状态',
  userId: '用户 ID',
  keyId: 'Key ID',
  model: '模型',
  page: '页码',
  size: '每页条数',
}

const EXACT = {
  // 认证
  'Username is already registered': '用户名已被注册',
  'Invalid username or password': '用户名或密码错误',
  'Username must be 3–40 ASCII letters, digits, dots, underscores or hyphens':
    '用户名需为 3–40 位 ASCII 字母、数字、点（.）、下划线（_）或连字符（-）',
  'Password must be at least 8 characters and at most 72 UTF-8 bytes':
    '密码至少 8 个字符，且 UTF-8 编码不超过 72 字节',
  // 通用
  'Invalid request parameters': '请求参数无效',
  'Access denied': '没有权限执行此操作',
  'Storage temporarily unavailable': '存储服务暂时不可用，请稍后重试',
  'Failed to read request': '请求内容读取失败',
  'Required request body is missing': '请求内容缺失',
  // API Key
  'API key not found': 'API Key 不存在',
  'Invalid API key status': 'API Key 状态无效',
  'Revocation is permanent': '已撤销的 API Key 无法恢复',
  'Limit is below recorded quota usage': '额度上限不能低于已用或在途预扣额度',
  'Key name must be 1–80 characters': '名称长度需为 1–80 个字符',
  'expiresAt must be an ISO-8601 instant': '过期时间格式不正确',
  'Expiration must be in the future': '过期时间必须晚于当前时间',
  "Reduce this API key's limit to the current account quota first": '请先将子 Key 额度降至当前账号额度以内',
  'Model list is too long': '模型列表过长',
  'Invalid model name': '模型名称无效（不能包含空白或控制字符，且不超过 128 个字符）',
  // 用户与渠道管理
  'User not found': '用户不存在',
  'Invalid user status': '用户状态无效',
  'Cannot disable the current administrator': '不能禁用当前登录的管理员账号',
  'Limit is below used or reserved quota': '额度上限不能低于已用或在途预扣额度',
  'Channel not found': '渠道不存在',
  'baseUrl must be an HTTP(S) URL without credentials, query or fragment':
    'Base URL 需为不含凭据、查询参数或片段的 HTTP(S) 地址',
  'At least one model must be configured': '至少需要配置一个模型',
  'Choose either a replacement API key or clearApiKey': '不能同时填写新 API Key 并勾选清除原密钥',
  'Channel API key must contain visible ASCII without spaces': '渠道 API Key 只能包含可见 ASCII 字符且不能含空格',
  'Invalid channel status': '渠道状态无效',
  'Changing the channel origin requires a new API key or explicit clearance':
    'Base URL 的源已变更，请填写新的 API Key 或勾选清除原密钥',
  // 用量日志
  'page must be positive and size must be between 1 and 100': '页码需为正整数，每页条数需在 1–100 之间',
}

function fieldLabel(field) {
  return FIELD_LABELS[field] || field
}

function translateValidation(message) {
  let m = message.match(/^(\w+) must not be blank$/)
  if (m) return `请填写${fieldLabel(m[1])}`
  m = message.match(/^(\w+) must not be null$/)
  if (m) return `缺少必填项：${fieldLabel(m[1])}`
  m = message.match(/^(\w+) must be a string$/)
  if (m) return `${fieldLabel(m[1])}格式不正确`
  m = message.match(/^(\w+) size must be between (\d+) and (\d+)$/)
  if (m) return `${fieldLabel(m[1])}长度需在 ${m[2]}–${m[3]} 个字符之间`
  m = message.match(/^(\w+) must be greater than or equal to (-?\d+)$/)
  if (m) return `${fieldLabel(m[1])}不能小于 ${m[2]}`
  m = message.match(/^(\w+) must be less than or equal to (-?\d+)$/)
  if (m) return `${fieldLabel(m[1])}不能大于 ${m[2]}`
  m = message.match(/^(\w+) must be an integer in \[(-?\d+), (-?\d+)\]$/)
  if (m) return `${fieldLabel(m[1])}需为 ${m[2]}–${m[3]} 之间的整数`
  return null
}

export function translateApiError(message, status) {
  const raw = typeof message === 'string' ? message.trim() : ''
  if (!raw) return status ? `请求失败（HTTP ${status}）` : '请求失败'
  // 已是中文的信息直接返回
  if (/[一-鿿]/.test(raw)) return raw
  if (EXACT[raw]) return EXACT[raw]
  if (raw.startsWith('Models are not configured: ')) return `未配置以下模型：${raw.slice(27)}`

  // 降额阻塞等带 Key 编号的信息：保留后缀中的编号与详情
  let m = raw.match(/^Limit is below (?:an )?existing API key limits?(?:\(s\))?(.*)$/i)
  if (m) {
    let rest = (m[1] || '').trim()
    rest = rest.replace(/^[:：,;\s]+/, '').trim()
    if (rest.startsWith('(') && rest.endsWith(')')) rest = rest.slice(1, -1).trim()
    rest = rest.replace(/\bkey\b/gi, 'Key')
    return rest
      ? `新额度低于已有 API Key 的额度上限（${rest}）`
      : '新额度低于已有 API Key 的额度上限，请先调低对应 API Key 的配额'
  }

  const validation = translateValidation(raw)
  if (validation) return validation

  if (/^JSON parse error/i.test(raw)) return `请求内容格式错误（${raw}）`
  return raw
}

function extractMessage(data, text) {
  if (data && typeof data === 'object') {
    if (typeof data.message === 'string' && data.message.trim()) return data.message.trim()
    if (data.error && typeof data.error === 'object' && typeof data.error.message === 'string' && data.error.message.trim()) {
      return data.error.message.trim()
    }
    if (typeof data.error === 'string' && data.error.trim()) return data.error.trim()
    if (typeof data.detail === 'string' && data.detail.trim()) return data.detail.trim()
    if (Array.isArray(data.errors) && data.errors.length) {
      const parts = data.errors
        .map((e) => (typeof e === 'string' ? e : e?.defaultMessage || e?.message || ''))
        .filter(Boolean)
      if (parts.length) return parts.join('；')
    }
  }
  if (typeof data === 'string' && data.trim()) return data.trim()
  if (typeof text === 'string') {
    const t = text.trim()
    if (t && !t.startsWith('<') && t.length <= 300) return t
  }
  return ''
}

export function buildApiError(res, data, text) {
  const rawMessage = extractMessage(data, text) || `请求失败（HTTP ${res.status}）`
  const message = translateApiError(rawMessage, res.status)
  const err = new Error(message)
  err.status = res.status
  err.rawMessage = rawMessage
  if (data && typeof data === 'object') {
    if (data.code) err.code = data.code
    if (data.message !== undefined) err.data = data
  }
  return err
}
