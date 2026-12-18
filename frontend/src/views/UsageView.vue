<template>
  <AppShell>
    <div class="page">
      <div class="page-head">
        <div>
          <h1 class="page-title">用量统计</h1>
          <p class="page-sub">调用概览与请求日志，可按 Key、模型、用户筛选。</p>
        </div>
        <button class="btn" type="button" :disabled="loading" @click="refreshAll">刷新</button>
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
          <label for="f-key">Key ID</label>
          <input id="f-key" v-model.trim="filters.keyId" class="input input-sm" style="width: 96px" type="number" min="1" placeholder="全部" @keyup.enter="search" />
          <label for="f-model">模型</label>
          <input id="f-model" v-model.trim="filters.model" class="input input-sm" style="width: 180px" type="text" placeholder="全部模型" @keyup.enter="search" />
          <template v-if="isAdmin">
            <label for="f-user">用户 ID</label>
            <input id="f-user" v-model.trim="filters.userId" class="input input-sm" style="width: 96px" type="number" min="1" placeholder="全部" @keyup.enter="search" />
          </template>
          <button class="btn btn-sm btn-primary" type="button" @click="search">查询</button>
          <button class="btn btn-sm btn-ghost" type="button" @click="resetFilters">重置</button>
          <div class="toolbar-spacer"></div>
          <label for="f-size">每页</label>
          <select id="f-size" v-model.number="page.size" class="select select-sm" @change="search">
            <option :value="10">10</option>
            <option :value="20">20</option>
            <option :value="50">50</option>
            <option :value="100">100</option>
          </select>
        </div>

        <div class="table-wrap">
          <table class="table">
            <thead>
              <tr>
                <th>时间</th>
                <th>请求 ID</th>
                <th v-if="isAdmin">用户</th>
                <th>Key</th>
                <th>渠道</th>
                <th>模型</th>
                <th class="num">Prompt</th>
                <th class="num">Completion</th>
                <th class="num">费用</th>
                <th class="num">延迟</th>
                <th>状态</th>
                <th>流式</th>
                <th>错误信息</th>
              </tr>
            </thead>
            <tbody>
              <tr v-if="loading && !items.length">
                <td :colspan="isAdmin ? 13 : 12" class="empty"><span class="spinner"></span> 加载中…</td>
              </tr>
              <tr v-else-if="!items.length">
                <td :colspan="isAdmin ? 13 : 12" class="empty">暂无日志记录。</td>
              </tr>
              <tr v-for="log in items" :key="log.requestId">
                <td class="nowrap muted small">{{ fmtTime(log.createdAt) }}</td>
                <td class="mono ellipsis" :title="log.requestId">{{ log.requestId }}</td>
                <td v-if="isAdmin">
                  <span class="badge badge-neutral plain">{{ log.userId ?? '—' }}</span>
                </td>
                <td class="muted">#{{ log.keyId ?? '—' }}</td>
                <td class="muted">#{{ log.channelId ?? '—' }}</td>
                <td><span class="tag">{{ log.model || '—' }}</span></td>
                <td class="num">{{ fmtNumber(log.promptTokens) }}</td>
                <td class="num">{{ fmtNumber(log.completionTokens) }}</td>
                <td class="num nowrap">{{ fmtMicros(log.costMicros) }}</td>
                <td class="num nowrap">{{ fmtMs(log.latencyMs) }}</td>
                <td>
                  <span class="badge" :class="statusClass(log.httpStatus)">{{ log.httpStatus ?? '—' }}</span>
                </td>
                <td>
                  <span class="badge plain" :class="log.streamMode ? 'badge-info' : 'badge-neutral'">
                    {{ log.streamMode ? '流式' : '非流式' }}
                  </span>
                </td>
                <td class="ellipsis muted" :title="log.errorMsg || ''">{{ log.errorMsg || '—' }}</td>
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
import { statsApi } from '../api'
import { isAdmin } from '../stores/auth'
import { fmtMicros, fmtMs, fmtNumber, fmtPercent, fmtTime } from '../utils/format'

const overview = ref(null)
const items = ref([])
const total = ref(0)
const loading = ref(false)
const error = ref('')

const filters = reactive({ keyId: '', model: '', userId: '' })
const page = reactive({ page: 1, size: 20 })

const totalPages = computed(() => Math.max(1, Math.ceil(total.value / page.size)))

function statusClass(code) {
  const n = Number(code)
  if (!n) return 'badge-neutral'
  if (n >= 200 && n < 400) return 'badge-success'
  if (n >= 500) return 'badge-danger'
  return 'badge-warn'
}

async function loadOverview() {
  try {
    overview.value = await statsApi.overview()
  } catch (e) {
    error.value = e.message || '加载概览失败'
  }
}

async function loadLogs() {
  loading.value = true
  error.value = ''
  try {
    const params = { page: page.page, size: page.size }
    if (filters.keyId) params.keyId = filters.keyId
    if (filters.model) params.model = filters.model
    if (filters.userId) params.userId = filters.userId
    const res = await statsApi.logs(params)
    items.value = res?.items || []
    total.value = res?.total || 0
    if (res?.page) page.page = res.page
    if (res?.size) page.size = res.size
  } catch (e) {
    error.value = e.message || '加载日志失败'
  } finally {
    loading.value = false
  }
}

function search() {
  page.page = 1
  loadLogs()
}

function resetFilters() {
  filters.keyId = ''
  filters.model = ''
  filters.userId = ''
  page.page = 1
  loadLogs()
}

function go(p) {
  if (p < 1 || p > totalPages.value) return
  page.page = p
  loadLogs()
}

function refreshAll() {
  loadOverview()
  loadLogs()
}

onMounted(refreshAll)
</script>
