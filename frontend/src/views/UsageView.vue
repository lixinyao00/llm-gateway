<template>
  <AppShell>
    <div class="page">
      <div class="page-head">
        <div>
          <h1 class="page-title">用量统计</h1>
          <p class="page-sub">按 Key、模型或用户筛选已记录的请求，概览与明细同步更新。</p>
        </div>
        <button class="btn" type="button" :disabled="loading" @click="refreshAll">刷新</button>
      </div>

      <!-- 计费与口径说明 -->
      <div class="card" style="margin-bottom: 16px">
        <div class="card-head">
          <h2 class="card-title">计费说明</h2>
          <span class="muted small">额度与费用均以微元（1 元 = 1,000,000 微元）计算</span>
        </div>
        <div class="card-body">
          <ul class="note-list">
            <li>
              <strong>单价：</strong>输入与输出 Token 分别按每 Token {{ priceMicros }} 微元计费；例如 1,000 Token = {{ exampleYuan }}。
            </li>
            <li>
              <strong>双限额：</strong>每次调用同时受「账号总额度」与「子 Key 额度上限」限制，任一余额不足即拒绝。
            </li>
            <li>
              <strong>预扣与结算：</strong>请求前按输入大小与输出上限预扣额度（未传 <code>max_tokens</code> 时默认 {{ defaultMaxTokens }}；额度不足时可调小 <code>max_tokens</code> 后重试），结束后按上游返回的实际 usage 结算，多退少补。
            </li>
            <li>
              <strong>估算：</strong>上游未返回 usage 时按预扣额度估算计费，日志费用旁会标注「估算」，实际 Token 也会显示为「—」。
            </li>
            <li>
              <strong>余额与日志：</strong>账户与 Key 的已用/剩余额度包含在途预扣；下方日志与概览为异步落库的已记录请求，刚结束的请求可能稍后出现，两者口径可能短暂不同。
            </li>
            <li>
              <strong>拒绝口径：</strong>鉴权失败（401）、输入不合法（400/413）、模型不允许或不存在（403/404）、限流（429）以及预扣时额度不足（429）均在上游调用前拒绝，不计费、不写入日志；到达上游后的失败会记录日志，成功率按已记录调用统计。
            </li>
          </ul>
        </div>
      </div>

      <div class="stat-grid">
        <div class="stat">
          <div class="stat-label">调用次数</div>
          <div class="stat-value">{{ fmtNumber(overview?.callCount) }}</div>
        </div>
        <div class="stat">
          <div class="stat-label">总 Token 数</div>
          <div class="stat-value">{{ fmtNumber(overview?.totalTokens) }}</div>
        </div>
        <div class="stat">
          <div class="stat-label">总费用</div>
          <div class="stat-value">{{ fmtMicros(overview?.totalCostMicros) }}</div>
        </div>
        <div class="stat">
          <div class="stat-label">成功率</div>
          <div class="stat-value">{{ fmtPercent(overview?.successRate) }}</div>
        </div>
        <div class="stat">
          <div class="stat-label">平均延迟</div>
          <div class="stat-value">{{ fmtMs(overview?.avgLatencyMs) }}</div>
        </div>
      </div>

      <div v-if="error" class="alert alert-error" style="margin-bottom: 14px">{{ error }}</div>

      <div class="card">
        <div class="toolbar">
          <template v-if="!isAdmin">
            <label for="f-key">Key</label>
            <select id="f-key" v-model="filters.keyId" class="select select-sm" style="max-width: 220px" @change="search">
              <option value="">全部 Key</option>
              <option v-for="opt in keySelectOptions" :key="opt.value" :value="String(opt.value)">{{ opt.label }}</option>
            </select>
          </template>
          <template v-if="isAdmin">
            <label for="f-key-id">Key</label>
            <input
              id="f-key-id"
              v-model.trim="filters.keyId"
              class="input input-sm"
              style="width: 84px"
              type="number"
              min="1"
              placeholder="Key ID"
              list="usage-key-options"
              @keyup.enter="search"
            />
            <select
              class="select select-sm"
              style="max-width: 200px"
              aria-label="按 Key 名称选择"
              :value="''"
              @change="pickKey($event)"
            >
              <option value="">按 Key 名称选择…</option>
              <option v-for="opt in keySelectOptions" :key="opt.value" :value="opt.value">{{ opt.label }}</option>
            </select>
            <datalist id="usage-key-options">
              <option v-for="opt in keySelectOptions" :key="opt.value" :value="opt.value">{{ opt.label }}</option>
            </datalist>
          </template>
          <label for="f-model">模型</label>
          <input
            id="f-model"
            v-model.trim="filters.model"
            class="input input-sm"
            style="width: 180px"
            type="text"
            list="usage-model-options"
            placeholder="全部模型"
            @keyup.enter="search"
          />
          <datalist id="usage-model-options">
            <option v-for="m in modelFilterOptions" :key="m" :value="m"></option>
          </datalist>
          <template v-if="isAdmin">
            <label for="f-user">用户 ID</label>
            <input id="f-user" v-model.trim="filters.userId" class="input input-sm" style="width: 96px" type="number" min="1" placeholder="全部" @keyup.enter="search" />
          </template>
          <button class="btn btn-sm btn-primary" type="button" @click="search">查询</button>
          <button class="btn btn-sm btn-ghost" type="button" @click="resetFilters">重置</button>
          <div class="toolbar-spacer"></div>
          <label for="f-size">每页</label>
          <select id="f-size" v-model.number="page.size" class="select select-sm" @change="changeSize">
            <option :value="10">10</option>
            <option :value="20">20</option>
            <option :value="50">50</option>
            <option :value="100">100</option>
          </select>
        </div>
        <div v-if="keysError" class="small muted" style="padding: 8px 18px 0">
          Key 名称列表加载失败（{{ keysError }}），可点击刷新重试；已撤销或已过期的 Key 仍可按历史记录筛选。
          <template v-if="isAdmin">管理员可直接在 Key ID 中输入编号。</template>
        </div>

        <div class="table-wrap">
          <table class="table">
            <thead>
              <tr>
                <th>时间</th>
                <th>请求 ID</th>
                <th v-if="isAdmin">用户</th>
                <th>Key</th>
                <th v-if="isAdmin">渠道</th>
                <th>模型</th>
                <th class="num">输入 Token</th>
                <th class="num">输出 Token</th>
                <th class="num">费用</th>
                <th class="num">延迟</th>
                <th>状态</th>
                <th>流式</th>
                <th>错误信息</th>
              </tr>
            </thead>
            <tbody>
              <tr v-if="loading && !items.length">
                <td :colspan="isAdmin ? 13 : 11" class="empty"><span class="spinner"></span> 加载中…</td>
              </tr>
              <tr v-else-if="!items.length">
                <td :colspan="isAdmin ? 13 : 11" class="empty">暂无日志记录。</td>
              </tr>
              <tr v-for="log in items" :key="log.requestId">
                <td class="nowrap muted small">{{ fmtTime(log.createdAt) }}</td>
                <td class="mono ellipsis" :title="log.requestId">{{ log.requestId }}</td>
                <td v-if="isAdmin">
                  <span class="badge badge-neutral plain">{{ log.userId ?? '—' }}</span>
                </td>
                <td class="nowrap">
                  <span class="muted">#{{ log.keyId ?? '—' }}</span>
                  <span v-if="keyNameOf(log.keyId)" class="small"> {{ keyNameOf(log.keyId) }}</span>
                </td>
                <td v-if="isAdmin" class="muted">#{{ log.channelId ?? '—' }}</td>
                <td><span class="tag">{{ log.model || '—' }}</span></td>
                <td class="num">{{ fmtLogTokens(log.promptTokens, log.estimatedCharge) }}</td>
                <td class="num">{{ fmtLogTokens(log.completionTokens, log.estimatedCharge) }}</td>
                <td class="num nowrap">
                  {{ fmtMicros(log.costMicros) }}
                  <span v-if="log.estimatedCharge" class="badge badge-warn plain" style="margin-left: 4px" title="上游未返回实际 usage，费用按预扣额度估算">估算</span>
                </td>
                <td class="num nowrap">{{ fmtMs(log.latencyMs) }}</td>
                <td>
                  <span class="badge" :class="statusClass(log.httpStatus)">{{ log.httpStatus ?? '—' }}</span>
                </td>
                <td>
                  <span class="badge plain" :class="log.streamMode ? 'badge-info' : 'badge-neutral'">
                    {{ log.streamMode ? '流式' : '非流式' }}
                  </span>
                </td>
                <td class="error-cell" :title="logErrorTitle(log)">
                  <span v-if="log.errorMsg" :class="{ 'text-danger': isErrorStatus(log.httpStatus) }">{{ logErrorText(log) }}</span>
                  <span v-else class="muted">—</span>
                </td>
              </tr>
            </tbody>
          </table>
        </div>

        <div class="pager">
          <span>共 {{ total }} 条，第 {{ page.page }} / {{ totalPages }} 页</span>
          <div class="pager-btns">
            <button class="btn btn-sm" type="button" :disabled="page.page <= 1 || loading" @click="go(page.page - 1)">上一页</button>
            <button class="btn btn-sm" type="button" :disabled="page.page >= totalPages || loading" @click="go(page.page + 1)">下一页</button>
          </div>
        </div>
      </div>
    </div>
  </AppShell>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import AppShell from '../components/AppShell.vue'
import { statsApi, keysApi } from '../api'
import { auth, isAdmin } from '../stores/auth'
import {
  fmtMicros,
  fmtMs,
  fmtNumber,
  fmtPercent,
  fmtTime,
  fmtTokens,
} from '../utils/format'
import {
  FALLBACK_MAX_OUTPUT_TOKENS,
  gatewayDefaultMaxOutputTokens,
  gatewayModels,
  gatewayTokenPriceMicros,
} from '../utils/gateway'

const overview = ref(null)
const items = ref([])
const total = ref(0)
const loading = ref(false)
const error = ref('')

const keys = ref([])
const keysError = ref('')

const filters = reactive({ keyId: '', model: '', userId: '' })
// 已应用的筛选条件（点击查询/回车后生效），分页、刷新、概览与日志共用同一份快照
const applied = reactive({ keyId: '', model: '', userId: '' })
const page = reactive({ page: 1, size: 20 })

const totalPages = computed(() => Math.max(1, Math.ceil(total.value / page.size)))
const catalogModels = computed(() => gatewayModels(auth.user))

const priceMicros = computed(() => gatewayTokenPriceMicros(auth.user))
const defaultMaxTokens = computed(() => gatewayDefaultMaxOutputTokens(auth.user) || FALLBACK_MAX_OUTPUT_TOKENS)

function compactYuan(micros) {
  const n = Math.round(Number(micros) || 0)
  const abs = Math.abs(n)
  const yuan = Math.floor(abs / 1_000_000)
  let frac = String(abs % 1_000_000).padStart(6, '0').replace(/0+$/, '')
  if (!frac) frac = '0'
  return `${n < 0 ? '-' : ''}¥${yuan}.${frac}`
}

const exampleYuan = computed(() => compactYuan(1000 * priceMicros.value))

const keyMap = computed(() => {
  const map = new Map()
  for (const k of keys.value) map.set(Number(k.id), k)
  return map
})

function keyOptionLabel(k) {
  const name = k.keyName ? `${k.keyName}` : '未命名'
  const status = String(k.effectiveStatus || k.status || '').toUpperCase()
  let suffix = ''
  if (status === 'REVOKED') suffix = '（已撤销）'
  else if (status === 'EXPIRED') suffix = '（已过期）'
  else if (k.expiresAt && new Date(k.expiresAt).getTime() <= Date.now()) suffix = '（已过期）'
  return `#${k.id} ${name}${suffix}`
}

const keySelectOptions = computed(() => {
  let list = keys.value
  if (isAdmin.value && applied.userId) {
    const uid = String(applied.userId)
    list = list.filter((k) => String(k.userId) === uid)
  }
  const options = list.map((k) => ({ value: String(k.id), label: keyOptionLabel(k) }))
  // 当前已选中的 Key 即使不在筛选后的列表里也保留，避免下拉显示为空
  const selected = applied.keyId ? String(applied.keyId) : filters.keyId ? String(filters.keyId) : ''
  if (selected && !options.some((o) => o.value === selected)) {
    const known = keyMap.value.get(Number(selected))
    options.unshift({
      value: selected,
      label: known ? keyOptionLabel(known) : `#${selected}（不在当前列表）`,
    })
  }
  return options
})

function pickKey(event) {
  const value = event.target.value
  if (!value) return
  filters.keyId = value
  search()
}

function keyNameOf(keyId) {
  if (keyId === null || keyId === undefined) return ''
  const k = keyMap.value.get(Number(keyId))
  return k?.keyName || ''
}

// 估算费用时缺失的 Token 不应显示为真实 0；真实 0 场景（非估算）保留 0
function fmtLogTokens(value, estimated) {
  if (value === null || value === undefined || value === '') return '—'
  const n = Number(value)
  if (Number.isNaN(n)) return String(value)
  if (estimated && n === 0) return '—'
  return fmtTokens(value)
}

// 当前页日志能对上目录时给出模型筛选项；对不上（如历史模型）仍可手动输入
const modelFilterOptions = computed(() => {
  const ids = new Set(catalogModels.value.map((m) => m.id))
  for (const log of items.value) if (log?.model) ids.add(log.model)
  return Array.from(ids)
})

const LOG_ERRORS = {
  'API key RPM limit exceeded': '已达 API Key 的 RPM 限流上限',
  'User or API key quota exhausted': '预扣失败：账号或 API Key 额度不足',
  'Actual usage exceeds available quota': '实际用量超出可用额度（已按剩余额度结算）',
  'Upstream channel rejected its credentials': '上游渠道凭据被拒绝，请联系管理员检查渠道密钥',
  'Upstream rejected the request': '上游拒绝了请求（输入不合法或不被模型支持）',
  'Upstream stream interrupted': '上游流式响应中断',
  'Client disconnected or timed out': '客户端断开连接或请求超时',
  'Upstream usage missing, charged estimate': '上游未返回 usage，已按估算计费',
  'Gateway timed out': '网关请求超时',
  'Gateway temporarily unavailable': '网关暂时不可用',
  'Quota settlement temporarily unavailable': '额度结算暂时不可用',
  'Reservation recovered after request deadline': '请求超时，预扣额度已按估算恢复结算',
  'Upstream workers are busy': '上游处理繁忙，请稍后重试',
  'No healthy upstream channel responded': '没有可用的上游渠道响应',
}

function logErrorText(log) {
  const raw = String(log?.errorMsg ?? '').trim()
  if (!raw) return ''
  if (LOG_ERRORS[raw]) return LOG_ERRORS[raw]
  if (/[一-鿿]/.test(raw)) return raw
  return raw
}

function logErrorTitle(log) {
  const raw = String(log?.errorMsg ?? '').trim()
  if (!raw) return ''
  const translated = logErrorText(log)
  return translated === raw ? raw : `${translated}\n原始信息：${raw}`
}

function isErrorStatus(code) {
  const n = Number(code)
  return !!n && n >= 400
}

let requestSeq = 0
let keysSeq = 0

function statusClass(code) {
  const n = Number(code)
  if (!n) return 'badge-neutral'
  if (n >= 200 && n < 400) return 'badge-success'
  if (n >= 500) return 'badge-danger'
  return 'badge-warn'
}

function filterParams() {
  const params = {}
  if (applied.keyId) params.keyId = applied.keyId
  if (applied.model) params.model = applied.model
  if (applied.userId) params.userId = applied.userId
  return params
}

function snapshotFilters() {
  applied.keyId = filters.keyId
  applied.model = filters.model
  applied.userId = filters.userId
}

async function loadKeyOptions() {
  const seq = ++keysSeq
  keysError.value = ''
  try {
    const res = await keysApi.list()
    if (seq !== keysSeq) return
    keys.value = Array.isArray(res) ? res : res?.items || []
  } catch (e) {
    if (seq !== keysSeq) return
    keysError.value = e?.message || '加载失败'
  }
}

async function loadAll(requestedPage = page.page) {
  const seq = ++requestSeq
  const params = filterParams()
  error.value = ''
  loading.value = true
  try {
    const [summary, logs] = await Promise.allSettled([
      statsApi.overview(params),
      statsApi.logs({ ...params, page: requestedPage, size: page.size }),
    ])
    if (seq !== requestSeq) return
    overview.value = summary.status === 'fulfilled' ? summary.value : null
    if (logs.status === 'fulfilled') {
      const res = logs.value
      items.value = res?.items || []
      total.value = res?.total || 0
      page.page = res?.page ?? requestedPage
      if (res?.size) page.size = res.size
    } else {
      items.value = []
      total.value = 0
      page.page = 1
      error.value = logs.reason?.message || '加载日志失败'
    }
    if (summary.status === 'rejected' && !error.value) {
      error.value = summary.reason?.message || '加载概览失败'
    }
  } finally {
    if (seq === requestSeq) loading.value = false
  }
}

function search() {
  snapshotFilters()
  loadAll(1)
}

function changeSize() {
  loadAll(1)
}

function resetFilters() {
  filters.keyId = ''
  filters.model = ''
  filters.userId = ''
  snapshotFilters()
  loadAll(1)
}

function go(p) {
  if (p < 1 || p > totalPages.value) return
  loadAll(p)
}

function refreshAll() {
  loadKeyOptions()
  loadAll()
}

onMounted(() => {
  snapshotFilters()
  loadKeyOptions()
  loadAll()
})
</script>
