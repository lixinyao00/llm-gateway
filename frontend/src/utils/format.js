export function fmtMicros(v) {
  if (v === null || v === undefined || v === '') return '—'
  const n = Number(v)
  if (Number.isNaN(n)) return String(v)
  // 保留微元精度：先取整到最接近的微元，再精确拆分整数元与小数部分，避免浮点误差
  const micros = Math.round(n)
  const sign = micros < 0 ? '-' : ''
  const abs = Math.abs(micros)
  const yuan = Math.floor(abs / 1_000_000)
  const frac = String(abs % 1_000_000).padStart(6, '0')
  return `${sign}¥${yuan}.${frac}`
}

export function fmtNumber(v) {
  if (v === null || v === undefined || v === '') return '—'
  const n = Number(v)
  if (Number.isNaN(n)) return String(v)
  return n.toLocaleString('zh-CN')
}

export function fmtPercent(v, digits = 1) {
  if (v === null || v === undefined || v === '') return '—'
  const n = Number(v)
  if (Number.isNaN(n)) return String(v)
  return `${(n * 100).toFixed(digits)}%`
}

export function fmtMs(v) {
  if (v === null || v === undefined || v === '') return '—'
  const n = Number(v)
  if (Number.isNaN(n)) return String(v)
  return `${Math.round(n)} ms`
}

export function fmtTime(v) {
  if (!v) return '—'
  const d = new Date(v)
  if (Number.isNaN(d.getTime())) return String(v)
  const p = (x) => String(x).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}

// 输入 ¥ 金额 → micros
export function yuanToMicros(yuan) {
  if (yuan === '' || yuan === null || yuan === undefined) return null
  const n = Number(yuan)
  if (Number.isNaN(n)) return null
  return Math.round(n * 1_000_000)
}

export function microsToYuan(v) {
  if (v === null || v === undefined || v === '') return ''
  const n = Number(v)
  if (Number.isNaN(n)) return ''
  return String(Number((n / 1_000_000).toFixed(6)))
}

// ISO-8601 ⇄ datetime-local
export function isoToLocalInput(iso) {
  if (!iso) return ''
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return ''
  const p = (x) => String(x).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}T${p(d.getHours())}:${p(d.getMinutes())}`
}

export function localInputToIso(v) {
  if (!v) return ''
  const d = new Date(v)
  if (Number.isNaN(d.getTime())) return ''
  return d.toISOString()
}

export function parseModels(text) {
  return String(text || '')
    .split(',')
    .map((s) => s.trim())
    .filter(Boolean)
}

// 模型列表规范化：兼容中文逗号/顿号、换行与空白，去重保序
export function parseModelList(text) {
  const seen = new Set()
  const result = []
  for (const raw of String(text || '').split(/[,，、\n\r]+/)) {
    const s = raw.trim()
    if (!s || seen.has(s)) continue
    seen.add(s)
    result.push(s)
  }
  return result
}

export function hasChineseComma(text) {
  return /[，、]/.test(String(text || ''))
}

export function formatMicrosPlain(v) {
  const n = Number(v)
  if (!Number.isFinite(n)) return ''
  const micros = Math.round(n)
  const sign = micros < 0 ? '-' : ''
  const abs = Math.abs(micros)
  const yuan = Math.floor(abs / 1_000_000)
  const frac = String(abs % 1_000_000).padStart(6, '0')
  return `${sign}${yuan}.${frac}`
}

export function utf8ByteLength(text) {
  if (typeof TextEncoder !== 'undefined') return new TextEncoder().encode(String(text || '')).length
  return unescape(encodeURIComponent(String(text || ''))).length
}

// 日志中的 Token：缺失显示 —，真实 0 保留为 0
export function fmtTokens(v) {
  if (v === null || v === undefined || v === '') return '—'
  const n = Number(v)
  if (Number.isNaN(n)) return String(v)
  return n.toLocaleString('zh-CN')
}
