<template>
  <AppShell>
    <div class="page">
      <div class="page-head">
        <div>
          <h1 class="page-title">管理后台</h1>
          <p class="page-sub">管理上游渠道、用户配额与渠道健康状态。</p>
        </div>
      </div>

      <div class="tabs" style="max-width: 360px; margin-bottom: 20px">
        <button type="button" :class="{ active: tab === 'channels' }" @click="switchTab('channels')">渠道</button>
        <button type="button" :class="{ active: tab === 'users' }" @click="switchTab('users')">用户</button>
        <button type="button" :class="{ active: tab === 'health' }" @click="switchTab('health')">渠道健康</button>
      </div>

      <div v-if="error" class="alert alert-error" style="margin-bottom: 14px">{{ error }}</div>

      <!-- ================= 渠道 ================= -->
      <div v-if="tab === 'channels'" class="card">
        <div class="card-head">
          <h2 class="card-title">渠道列表</h2>
          <div style="display: flex; gap: 8px">
            <button class="btn btn-sm" type="button" :disabled="loading" @click="loadChannels">刷新</button>
            <button class="btn btn-sm btn-primary" type="button" @click="openCreateChannel">+ 新建渠道</button>
          </div>
        </div>
        <div class="table-wrap">
          <table class="table">
            <thead>
              <tr>
                <th>ID</th>
                <th>名称</th>
                <th>Provider</th>
                <th>Base URL</th>
                <th>API Key</th>
                <th>模型</th>
                <th class="num">权重</th>
                <th>状态</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-if="loading && !channels.length">
                <td colspan="9" class="empty"><span class="spinner"></span> 加载中…</td>
              </tr>
              <tr v-else-if="!channels.length">
                <td colspan="9" class="empty">暂无渠道。</td>
              </tr>
              <tr v-for="c in channels" :key="c.id">
                <td class="muted">#{{ c.id }}</td>
                <td>{{ c.name }}</td>
                <td><span class="tag">{{ c.provider }}</span></td>
                <td class="mono ellipsis" :title="c.baseUrl">{{ c.baseUrl }}</td>
                <td class="mono muted">{{ c.apiKey || '—' }}</td>
                <td>
                  <template v-if="parseModels(c.models).length">
                    <span v-for="m in parseModels(c.models)" :key="m" class="tag">{{ m }}</span>
                  </template>
                  <span v-else class="muted">—</span>
                </td>
                <td class="num">{{ c.weight ?? '—' }}</td>
                <td>
                  <span class="badge" :class="c.status === 'ENABLED' ? 'badge-success' : 'badge-neutral'">
                    {{ c.status === 'ENABLED' ? '启用' : '禁用' }}
                  </span>
                </td>
                <td>
                  <div class="actions">
                    <button class="btn-link" type="button" @click="openEditChannel(c)">编辑</button>
                    <button
                      class="btn-link"
                      :class="c.status === 'ENABLED' ? 'danger' : ''"
                      type="button"
                      :disabled="busyId === 'ch-' + c.id"
                      @click="toggleChannel(c)"
                    >{{ c.status === 'ENABLED' ? '禁用' : '启用' }}</button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>

      <!-- ================= 用户 ================= -->
      <div v-else-if="tab === 'users'" class="card">
        <div class="card-head">
          <h2 class="card-title">用户列表</h2>
          <button class="btn btn-sm" type="button" :disabled="loading" @click="loadUsers">刷新</button>
        </div>
        <div class="table-wrap">
          <table class="table">
            <thead>
              <tr>
                <th>ID</th>
                <th>用户名</th>
                <th>角色</th>
                <th>状态</th>
                <th class="num">已用 / 配额</th>
                <th class="num">剩余额度</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-if="loading && !users.length">
                <td colspan="7" class="empty"><span class="spinner"></span> 加载中…</td>
              </tr>
              <tr v-else-if="!users.length">
                <td colspan="7" class="empty">暂无用户。</td>
              </tr>
              <tr v-for="u in users" :key="u.id">
                <td class="muted">#{{ u.id }}</td>
                <td>{{ u.username }}</td>
                <td>
                  <span class="badge plain" :class="u.role === 'ADMIN' ? 'badge-info' : 'badge-neutral'">
                    {{ u.role === 'ADMIN' ? '管理员' : '用户' }}
                  </span>
                </td>
                <td>
                  <span class="badge" :class="userStatusClass(u.status)">{{ userStatusLabel(u.status) }}</span>
                </td>
                <td class="num nowrap">
                  {{ fmtMicros(u.quotaUsedMicros) }}
                  <span class="muted">/ {{ u.quotaLimitMicros == null ? '不限' : fmtMicros(u.quotaLimitMicros) }}</span>
                </td>
                <td class="num nowrap">{{ u.remainingMicros == null ? '—' : fmtMicros(u.remainingMicros) }}</td>
                <td>
                  <div class="actions">
                    <button class="btn-link" type="button" @click="openQuota(u)">调整配额</button>
                    <button
                      class="btn-link"
                      :class="u.status === 'ACTIVE' ? 'danger' : ''"
                      type="button"
                      :disabled="busyId === 'u-' + u.id || u.id === auth.user?.id"
                      :title="u.id === auth.user?.id ? '不能修改自己的状态' : ''"
                      @click="toggleUser(u)"
                    >{{ u.status === 'ACTIVE' ? '禁用' : '启用' }}</button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>

      <!-- ================= 渠道健康 ================= -->
      <div v-else class="card">
        <div class="card-head">
          <h2 class="card-title">渠道健康状态</h2>
          <button class="btn btn-sm" type="button" :disabled="loading" @click="loadHealth">刷新</button>
        </div>
        <div class="small muted" style="padding: 10px 18px 0">
          健康状态区分：未启用（渠道已禁用）· 正常（CLOSED）· 熔断（OPEN，暂停路由）· 半开（HALF_OPEN，放行探测请求）。
        </div>
        <div class="table-wrap">
          <table class="table">
            <thead>
              <tr>
                <th>ID</th>
                <th>名称</th>
                <th>健康状态</th>
                <th class="num">连续失败次数</th>
              </tr>
            </thead>
            <tbody>
              <tr v-if="loading && !health.length">
                <td colspan="4" class="empty"><span class="spinner"></span> 加载中…</td>
              </tr>
              <tr v-else-if="!health.length">
                <td colspan="4" class="empty">暂无健康数据。</td>
              </tr>
              <tr v-for="h in health" :key="h.id">
                <td class="muted">#{{ h.id }}</td>
                <td>{{ h.name || '—' }}</td>
                <td>
                  <span class="badge" :class="healthClass(h)">{{ healthLabel(h) }}</span>
                </td>
                <td class="num">{{ h.failures ?? 0 }}</td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </div>

    <!-- 渠道表单 -->
    <Modal v-if="showChannelForm" :title="editingChannel ? '编辑渠道' : '新建渠道'" @close="closeChannelForm">
      <form class="login-form" style="gap: 14px" @submit.prevent="saveChannel">
        <div class="row-2">
          <div class="field">
            <label for="ch-name">名称</label>
            <input id="ch-name" v-model.trim="channelForm.name" class="input" type="text" placeholder="例如：OpenAI 主通道" required />
          </div>
          <div class="field">
            <label for="ch-provider">Provider</label>
            <input id="ch-provider" v-model.trim="channelForm.provider" class="input" type="text" placeholder="openai" required />
          </div>
        </div>
        <div class="field">
          <label for="ch-url">Base URL</label>
          <input id="ch-url" v-model.trim="channelForm.baseUrl" class="input" type="url" placeholder="https://api.openai.com" required />
        </div>
        <div class="field">
          <label for="ch-key">API Key</label>
          <input
            id="ch-key"
            v-model.trim="channelForm.apiKey"
            class="input"
            type="password"
            autocomplete="new-password"
            :placeholder="editingChannel ? (clearApiKey ? '保存后将清除原密钥' : '留空表示不修改') : '可选，Mock / Ollama 等可留空'"
            :disabled="!!editingChannel && clearApiKey"
          />
          <template v-if="editingChannel">
            <label v-if="hasOriginalKey" class="small" style="display: inline-flex; align-items: center; gap: 6px; margin-top: 4px; cursor: pointer">
              <input type="checkbox" :checked="clearApiKey" @change="toggleClearApiKey($event.target.checked)" />
              <span>清除原密钥</span>
            </label>
            <span v-if="clearApiKey" class="hint">保存后将移除原有密钥（该渠道将以无密钥方式调用上游）。</span>
            <span v-else-if="originChanged" class="hint" style="color: var(--danger, #c0392b)">
              Base URL 的源（协议 / 主机 / 端口）已变更，请填写新的 API Key 或勾选「清除原密钥」。
            </span>
            <span v-else class="hint">留空将保留原有密钥。</span>
          </template>
          <span v-else class="hint">无需鉴权的上游（如 Mock / Ollama）可留空，服务端将不发送上游鉴权头。</span>
        </div>
        <div class="field">
          <label for="ch-models">模型</label>
          <input id="ch-models" v-model.trim="channelForm.models" class="input" type="text" placeholder="gpt-4o,gpt-4o-mini" required />
          <span class="hint">多个模型用英文逗号分隔。</span>
        </div>
        <div class="row-2">
          <div class="field">
            <label for="ch-weight">权重</label>
            <input id="ch-weight" v-model="channelForm.weight" class="input" type="number" min="1" max="1000" step="1" placeholder="1" />
          </div>
          <div class="field">
            <label for="ch-status">状态</label>
            <select id="ch-status" v-model="channelForm.status" class="select">
              <option value="ENABLED">启用</option>
              <option value="DISABLED">禁用</option>
            </select>
          </div>
        </div>

        <div v-if="formError" class="alert alert-error">{{ formError }}</div>

        <div class="modal-foot" style="margin: 6px -20px -20px; padding: 14px 20px">
          <button class="btn" type="button" @click="closeChannelForm">取消</button>
          <button class="btn btn-primary" type="submit" :disabled="saving">
            <span v-if="saving" class="spinner"></span>
            {{ saving ? '保存中…' : editingChannel ? '保存修改' : '创建' }}
          </button>
        </div>
      </form>
    </Modal>

    <!-- 配额表单 -->
    <Modal v-if="quotaUser" :title="`调整配额 · ${quotaUser.username}`" @close="quotaUser = null">
      <form class="login-form" style="gap: 14px" @submit.prevent="saveQuota">
        <dl class="kv-list">
          <dt>已用额度</dt>
          <dd>{{ fmtMicros(quotaUser.quotaUsedMicros) }}</dd>
          <dt>当前上限</dt>
          <dd>{{ quotaUser.quotaLimitMicros == null ? '不限' : fmtMicros(quotaUser.quotaLimitMicros) }}</dd>
        </dl>
        <div class="field">
          <label for="q-limit">配额上限（micros）</label>
          <input id="q-limit" v-model="quotaForm.quotaLimitMicros" class="input" type="number" min="0" step="1" required />
          <span class="hint">≈ {{ fmtMicros(quotaForm.quotaLimitMicros) }} · 1 元 = 1,000,000 micros</span>
        </div>
        <div v-if="formError" class="alert alert-error">{{ formError }}</div>
        <div class="modal-foot" style="margin: 6px -20px -20px; padding: 14px 20px">
          <button class="btn" type="button" @click="quotaUser = null">取消</button>
          <button class="btn btn-primary" type="submit" :disabled="saving">
            <span v-if="saving" class="spinner"></span>
            {{ saving ? '保存中…' : '保存' }}
          </button>
        </div>
      </form>
    </Modal>
  </AppShell>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import AppShell from '../components/AppShell.vue'
import Modal from '../components/Modal.vue'
import { adminApi } from '../api'
import { auth, fetchMe } from '../stores/auth'
import { fmtMicros, parseModels } from '../utils/format'

const tab = ref('channels')
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const formError = ref('')
const busyId = ref(null)

const channels = ref([])
const users = ref([])
const health = ref([])

const showChannelForm = ref(false)
const editingChannel = ref(null)
const channelForm = reactive({ name: '', provider: '', baseUrl: '', apiKey: '', models: '', weight: '', status: 'ENABLED' })
const clearApiKey = ref(false)

function urlOrigin(url) {
  try {
    return new URL(String(url || '').trim()).origin
  } catch {
    return ''
  }
}

const hasOriginalKey = computed(() => !!(editingChannel.value && editingChannel.value.apiKey))
const originChanged = computed(() => {
  const orig = editingChannel.value
  if (!orig || !hasOriginalKey.value) return false
  const before = urlOrigin(orig.baseUrl)
  const after = urlOrigin(channelForm.baseUrl)
  return !before || !after || before !== after
})

function toggleClearApiKey(checked) {
  clearApiKey.value = !!checked
  if (checked) channelForm.apiKey = ''
  formError.value = ''
}

const quotaUser = ref(null)
const quotaForm = reactive({ quotaLimitMicros: '' })

// 健康状态：enabled=false 表示渠道被禁用；否则按熔断器 state（CLOSED|OPEN|HALF_OPEN）区分正常/熔断/半开
function healthKind(h) {
  if (!h) return 'UNKNOWN'
  const state = String(h.state || '').toUpperCase()
  if (h.enabled === false) return 'DISABLED'
  if (state === 'CLOSED') return 'CLOSED'
  if (state === 'OPEN') return 'OPEN'
  if (state === 'HALF_OPEN') return 'HALF_OPEN'
  if (state === 'HEALTHY' || state === 'UP' || state === 'OK') return 'CLOSED'
  if (state === 'UNHEALTHY' || state === 'DOWN' || state === 'FAILED') return 'OPEN'
  if (state === 'DEGRADED' || state === 'WARNING') return 'HALF_OPEN'
  return 'UNKNOWN'
}

function healthLabel(h) {
  const kind = healthKind(h)
  if (kind === 'DISABLED') return '禁用'
  if (kind === 'CLOSED') return '正常'
  if (kind === 'OPEN') return '熔断'
  if (kind === 'HALF_OPEN') return '半开'
  return h?.state || '未知'
}

function healthClass(h) {
  const kind = healthKind(h)
  if (kind === 'DISABLED') return 'badge-neutral'
  if (kind === 'CLOSED') return 'badge-success'
  if (kind === 'OPEN') return 'badge-danger'
  if (kind === 'HALF_OPEN') return 'badge-warn'
  return 'badge-neutral'
}

function userStatusLabel(status) {
  const s = String(status || '').toUpperCase()
  if (s === 'ACTIVE' || s === 'ENABLED') return '正常'
  if (s === 'DISABLED' || s === 'BANNED' || s === 'INACTIVE') return '禁用'
  return status || '未知'
}

function userStatusClass(status) {
  const s = String(status || '').toUpperCase()
  if (s === 'ACTIVE' || s === 'ENABLED') return 'badge-success'
  if (s === 'DISABLED' || s === 'BANNED' || s === 'INACTIVE') return 'badge-danger'
  return 'badge-neutral'
}

async function loadChannels() {
  loading.value = true
  error.value = ''
  try {
    const res = await adminApi.channels()
    channels.value = Array.isArray(res) ? res : res?.items || []
  } catch (e) {
    error.value = e.message || '加载渠道失败'
  } finally {
    loading.value = false
  }
}

async function loadUsers() {
  loading.value = true
  error.value = ''
  try {
    const res = await adminApi.users()
    users.value = Array.isArray(res) ? res : res?.items || []
  } catch (e) {
    error.value = e.message || '加载用户失败'
  } finally {
    loading.value = false
  }
}

async function loadHealth() {
  loading.value = true
  error.value = ''
  try {
    const res = await adminApi.health()
    health.value = Array.isArray(res) ? res : res?.items || []
  } catch (e) {
    error.value = e.message || '加载健康状态失败'
  } finally {
    loading.value = false
  }
}

function switchTab(next) {
  tab.value = next
  error.value = ''
  if (next === 'channels') loadChannels()
  else if (next === 'users') loadUsers()
  else loadHealth()
}

function resetChannelForm() {
  channelForm.name = ''
  channelForm.provider = ''
  channelForm.baseUrl = ''
  channelForm.apiKey = ''
  channelForm.models = ''
  channelForm.weight = ''
  channelForm.status = 'ENABLED'
  clearApiKey.value = false
  formError.value = ''
}

function openCreateChannel() {
  resetChannelForm()
  editingChannel.value = null
  showChannelForm.value = true
}

function openEditChannel(c) {
  resetChannelForm()
  editingChannel.value = c
  channelForm.name = c.name || ''
  channelForm.provider = c.provider || ''
  channelForm.baseUrl = c.baseUrl || ''
  channelForm.apiKey = ''
  channelForm.models = c.models || ''
  channelForm.weight = c.weight ?? ''
  channelForm.status = c.status || 'ENABLED'
  showChannelForm.value = true
}

function closeChannelForm() {
  if (saving.value) return
  showChannelForm.value = false
  editingChannel.value = null
}

async function saveChannel() {
  formError.value = ''
  if (!channelForm.name || !channelForm.provider || !channelForm.baseUrl || !channelForm.models) {
    formError.value = '请填写完整的渠道信息'
    return
  }
  const editing = editingChannel.value
  const newKey = channelForm.apiKey
  const clearing = !!editing && hasOriginalKey.value && clearApiKey.value
  if (editing && clearing && newKey) {
    formError.value = '不能同时清除原密钥和设置新密钥，请二选一'
    return
  }
  if (editing && hasOriginalKey.value && !clearing && !newKey && originChanged.value) {
    formError.value = 'Base URL 的源（协议 / 主机 / 端口）已变更，请填写新的 API Key 或勾选「清除原密钥」'
    return
  }
  saving.value = true
  try {
    const payload = {
      name: channelForm.name,
      provider: channelForm.provider,
      baseUrl: channelForm.baseUrl,
      models: channelForm.models,
      weight: channelForm.weight === '' ? 1 : Number(channelForm.weight),
      status: channelForm.status,
    }
    if (clearing) {
      // 明确清除：发送 clearApiKey，且不携带 apiKey
      payload.clearApiKey = true
    } else if (newKey) {
      payload.apiKey = newKey
    }
    // 新建或编辑留空且未清除时省略 apiKey：新建为空（如 Mock / Ollama），编辑为保留原密钥
    if (editing) {
      await adminApi.updateChannel(editing.id, payload)
    } else {
      await adminApi.createChannel(payload)
    }
    showChannelForm.value = false
    editingChannel.value = null
    await loadChannels()
  } catch (e) {
    formError.value = e.message || '保存失败'
  } finally {
    saving.value = false
  }
}

async function toggleChannel(c) {
  const next = c.status === 'ENABLED' ? 'DISABLED' : 'ENABLED'
  busyId.value = 'ch-' + c.id
  error.value = ''
  try {
    await adminApi.setChannelStatus(c.id, next)
    await loadChannels()
  } catch (e) {
    error.value = e.message || '操作失败'
  } finally {
    busyId.value = null
  }
}

function openQuota(u) {
  formError.value = ''
  quotaUser.value = u
  quotaForm.quotaLimitMicros = u.quotaLimitMicros ?? ''
}

async function saveQuota() {
  if (!quotaUser.value) return
  formError.value = ''
  const n = Number(quotaForm.quotaLimitMicros)
  if (quotaForm.quotaLimitMicros === '' || Number.isNaN(n) || n < 0) {
    formError.value = '请输入有效的配额上限'
    return
  }
  const savedUserId = quotaUser.value.id
  saving.value = true
  try {
    await adminApi.setUserQuota(quotaUser.value.id, Math.round(n))
    quotaUser.value = null
    await loadUsers()
    // 管理员给自己改额度后，刷新当前登录用户信息（导航/Key 页的额度显示）
    if (auth.user && auth.user.id === savedUserId) await fetchMe()
  } catch (e) {
    formError.value = e.message || '保存失败'
  } finally {
    saving.value = false
  }
}

async function toggleUser(u) {
  const next = u.status === 'ACTIVE' ? 'DISABLED' : 'ACTIVE'
  busyId.value = 'u-' + u.id
  error.value = ''
  try {
    await adminApi.setUserStatus(u.id, next)
    await loadUsers()
  } catch (e) {
    error.value = e.message || '操作失败'
  } finally {
    busyId.value = null
  }
}

onMounted(loadChannels)
</script>
