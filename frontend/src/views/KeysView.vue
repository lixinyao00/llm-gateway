<template>
  <AppShell>
    <div class="page">
      <div class="page-head">
        <div>
          <h1 class="page-title">API Key</h1>
          <p class="page-sub">创建与管理访问网关的密钥、模型范围与配额。</p>
          <div v-if="auth.user" class="small" style="margin-top: 6px">
            <span class="muted">个人剩余额度：</span>
            <strong>{{ fmtMicros(auth.user.remainingMicros) }}</strong>
            <span class="muted">
              / 总额度 {{ fmtMicros(auth.user.quotaLimitMicros) }}（已用 {{ fmtMicros(auth.user.quotaUsedMicros) }}）
            </span>
          </div>
        </div>
        <button class="btn btn-primary" type="button" @click="openCreate">+ 新建 API Key</button>
      </div>

      <div v-if="error" class="alert alert-error" style="margin-bottom: 14px">{{ error }}</div>

      <div class="card">
        <div class="toolbar">
          <template v-if="isAdmin">
            <label for="filter-user">筛选用户</label>
            <input
              id="filter-user"
              v-model.trim="filterUserId"
              class="input input-sm"
              style="width: 140px"
              type="number"
              min="1"
              placeholder="用户 ID"
              @keyup.enter="reload"
            />
            <button class="btn btn-sm" type="button" @click="reload">查询</button>
            <button v-if="filterUserId" class="btn btn-sm btn-ghost" type="button" @click="clearFilter">清除</button>
            <span v-if="filterUserId" class="badge badge-info plain">仅显示用户 #{{ filterUserId }}</span>
          </template>
          <div class="toolbar-spacer"></div>
          <span class="muted small">共 {{ keys.length }} 个密钥</span>
          <button class="btn btn-sm" type="button" :disabled="loading" @click="reload">刷新</button>
        </div>

        <div class="table-wrap">
          <table class="table">
            <thead>
              <tr>
                <th>ID</th>
                <th v-if="isAdmin">用户</th>
                <th>名称</th>
                <th>密钥前缀</th>
                <th>允许模型</th>
                <th class="num">RPM 限制</th>
                <th class="num">已用 / 配额</th>
                <th>过期时间</th>
                <th>状态</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-if="loading && !keys.length">
                <td :colspan="isAdmin ? 10 : 9" class="empty"><span class="spinner"></span> 加载中…</td>
              </tr>
              <tr v-else-if="!keys.length">
                <td :colspan="isAdmin ? 10 : 9" class="empty">暂无 API Key，点击右上角新建。</td>
              </tr>
              <tr v-for="k in keys" :key="k.id">
                <td class="muted">#{{ k.id }}</td>
                <td v-if="isAdmin">
                  <span class="badge badge-neutral plain">用户 #{{ k.userId }}</span>
                </td>
                <td>{{ k.keyName || '—' }}</td>
                <td class="mono nowrap">{{ k.keyPrefix }}…</td>
                <td>
                  <template v-if="parseModels(k.allowedModels).length">
                    <span v-for="m in parseModels(k.allowedModels)" :key="m" class="tag">{{ m }}</span>
                  </template>
                  <span v-else class="badge badge-success plain">全部模型</span>
                </td>
                <td class="num">{{ k.rpmLimit ?? '不限' }}</td>
                <td class="num nowrap">
                  {{ fmtMicros(k.quotaUsedMicros) }}
                  <span class="muted">/ {{ k.quotaLimitMicros == null ? '不限' : fmtMicros(k.quotaLimitMicros) }}</span>
                </td>
                <td class="nowrap">{{ k.expiresAt ? fmtTime(k.expiresAt) : '永不过期' }}</td>
                <td>
                  <span class="badge" :class="k.status === 'ACTIVE' ? 'badge-success' : 'badge-danger'">
                    {{ k.status === 'ACTIVE' ? '启用' : '已撤销' }}
                  </span>
                </td>
                <td>
                  <div class="actions">
                    <button class="btn-link" type="button" @click="openEdit(k)">编辑</button>
                    <button
                      v-if="k.status === 'ACTIVE'"
                      class="btn-link danger"
                      type="button"
                      :disabled="busyId === k.id"
                      @click="revoke(k)"
                    >撤销</button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </div>

    <!-- 新建 / 编辑 -->
    <Modal v-if="showForm" :title="editing ? '编辑 API Key' : '新建 API Key'" @close="closeForm">
      <form id="key-form" class="login-form" style="gap: 14px" @submit.prevent="save">
        <div class="field">
          <label for="key-name">名称</label>
          <input id="key-name" v-model.trim="form.keyName" class="input" type="text" placeholder="例如：生产环境" required />
        </div>
        <div class="field">
          <label for="key-models">允许的模型</label>
          <input
            id="key-models"
            v-model.trim="form.allowedModels"
            class="input"
            type="text"
            placeholder="gpt-4o,claude-sonnet-4"
          />
          <span class="hint">多个模型用英文逗号分隔；留空表示允许全部模型。</span>
        </div>
        <div class="row-2">
          <div class="field">
            <label for="key-rpm">RPM 限制</label>
            <input id="key-rpm" v-model="form.rpmLimit" class="input" type="number" min="1" step="1" placeholder="默认 60" />
            <span class="hint">{{ editing ? '留空将还原为默认 60 RPM。' : '留空使用服务端默认 60 RPM。' }}</span>
          </div>
          <div class="field">
            <label for="key-quota">配额上限（micros）</label>
            <input id="key-quota" v-model="form.quotaLimitMicros" class="input" type="number" min="0" placeholder="按用户总额度" />
            <span class="hint">{{ form.quotaLimitMicros !== '' ? '≈ ' + fmtMicros(form.quotaLimitMicros) : '1 元 = 1,000,000 micros' }}</span>
          </div>
        </div>
        <div class="field">
          <label for="key-expires">过期时间（可选）</label>
          <input id="key-expires" v-model="form.expiresAt" class="input" type="datetime-local" />
          <span class="hint">留空表示永不过期。</span>
        </div>

        <div v-if="formError" class="alert alert-error">{{ formError }}</div>

        <div class="modal-foot" style="margin: 6px -20px -20px; padding: 14px 20px">
          <button class="btn" type="button" @click="closeForm">取消</button>
          <button class="btn btn-primary" type="submit" :disabled="saving">
            <span v-if="saving" class="spinner"></span>
            {{ saving ? '保存中…' : editing ? '保存修改' : '创建' }}
          </button>
        </div>
      </form>
    </Modal>

    <!-- 新建成功后展示密钥 -->
    <Modal v-if="created" title="API Key 已创建" @close="created = null">
      <div class="alert alert-info">请立即复制并妥善保存完整密钥，关闭后将不再显示。</div>
      <dl class="kv-list">
        <dt>名称</dt>
        <dd>{{ created?.keyName }}</dd>
        <dt>前缀</dt>
        <dd class="mono">{{ created?.keyPrefix }}…</dd>
      </dl>
      <div class="secret-box">{{ created?.apiKey }}</div>
      <template #footer>
        <button class="btn" type="button" @click="copyKey">{{ copied ? '已复制' : '复制密钥' }}</button>
        <button class="btn btn-primary" type="button" @click="created = null">完成</button>
      </template>
    </Modal>
  </AppShell>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import AppShell from '../components/AppShell.vue'
import Modal from '../components/Modal.vue'
import { keysApi } from '../api'
import { auth, isAdmin, refreshMe } from '../stores/auth'
import { fmtMicros, fmtTime, isoToLocalInput, localInputToIso, parseModels } from '../utils/format'

const DEFAULT_RPM = 60

const keys = ref([])
const loading = ref(false)
const error = ref('')
const filterUserId = ref('')
const busyId = ref(null)

const editing = ref(null)
const showForm = ref(false)
const saving = ref(false)
const formError = ref('')
const form = reactive({ keyName: '', allowedModels: '', rpmLimit: '', quotaLimitMicros: '', expiresAt: '' })

const created = ref(null)
const copied = ref(false)

async function load() {
  loading.value = true
  error.value = ''
  try {
    const params = {}
    if (isAdmin.value && filterUserId.value) params.userId = filterUserId.value
    const res = await keysApi.list(params)
    keys.value = Array.isArray(res) ? res : res?.items || []
  } catch (e) {
    error.value = e.message || '加载失败'
  } finally {
    loading.value = false
  }
}

// 刷新密钥列表与个人额度（单独拉取 /api/auth/me 以获取最新个人剩余额度）
function reload() {
  load()
  refreshMe()
}

function clearFilter() {
  filterUserId.value = ''
  load()
}

function resetForm() {
  form.keyName = ''
  form.allowedModels = ''
  form.rpmLimit = ''
  form.quotaLimitMicros = ''
  form.expiresAt = ''
  formError.value = ''
}

function openCreate() {
  resetForm()
  editing.value = null
  showForm.value = true
}

function openEdit(k) {
  resetForm()
  editing.value = k
  form.keyName = k.keyName || ''
  form.allowedModels = k.allowedModels || ''
  form.rpmLimit = k.rpmLimit ?? ''
  form.quotaLimitMicros = k.quotaLimitMicros ?? ''
  form.expiresAt = isoToLocalInput(k.expiresAt)
  showForm.value = true
}

function closeForm() {
  if (saving.value) return
  showForm.value = false
  editing.value = null
}

async function save() {
  formError.value = ''
  if (!form.keyName) {
    formError.value = '请输入名称'
    return
  }
  if (form.expiresAt && Number.isNaN(new Date(form.expiresAt).getTime())) {
    formError.value = '过期时间格式不正确'
    return
  }
  const rpmText = String(form.rpmLimit ?? '').trim()
  if (rpmText !== '') {
    const rpm = Number(rpmText)
    if (!Number.isInteger(rpm) || rpm < 1) {
      formError.value = 'RPM 限制需为不小于 1 的整数，或留空使用默认 60'
      return
    }
  }
  const quotaText = String(form.quotaLimitMicros ?? '').trim()
  if (quotaText !== '') {
    const quota = Number(quotaText)
    if (!Number.isInteger(quota) || quota < 0) {
      formError.value = '配额上限需为不小于 0 的整数（micros），或留空使用默认额度'
      return
    }
  }

  saving.value = true
  try {
    if (editing.value) {
      const orig = editing.value
      const patch = {}
      if (form.keyName !== (orig.keyName || '')) patch.keyName = form.keyName
      if (form.allowedModels !== (orig.allowedModels || '')) patch.allowedModels = form.allowedModels
      if (rpmText === '') {
        // 留空视为还原默认 60 RPM；不能发送非法 null
        if (orig.rpmLimit !== DEFAULT_RPM) patch.rpmLimit = DEFAULT_RPM
      } else if (Number(rpmText) !== orig.rpmLimit) {
        patch.rpmLimit = Number(rpmText)
      }
      if (quotaText === '') {
        if (orig.quotaLimitMicros != null) {
          // 配额上限留空表示不单独限制（回退为按用户总额度），发送 null
          patch.quotaLimitMicros = null
        }
      } else if (String(Number(quotaText)) !== String(orig.quotaLimitMicros ?? '')) {
        patch.quotaLimitMicros = Number(quotaText)
      }
      const nextExpires = localInputToIso(form.expiresAt)
      const prevExpires = orig.expiresAt ? new Date(orig.expiresAt).toISOString() : ''
      if (nextExpires !== prevExpires) {
        patch.expiresAt = nextExpires || null
      }
      if (Object.keys(patch).length) await keysApi.update(orig.id, patch)
    } else {
      const payload = {
        keyName: form.keyName,
        allowedModels: form.allowedModels,
        quotaLimitMicros: quotaText === '' ? null : Number(quotaText),
        expiresAt: form.expiresAt ? localInputToIso(form.expiresAt) : null,
      }
      // 新建时 RPM 留空不发送，使用服务端默认 60
      if (rpmText !== '') payload.rpmLimit = Number(rpmText)
      const res = await keysApi.create(payload)
      copied.value = false
      created.value = { ...res, keyName: form.keyName }
    }
    showForm.value = false
    editing.value = null
    await load()
    refreshMe()
  } catch (e) {
    formError.value = e.message || '保存失败'
  } finally {
    saving.value = false
  }
}

async function revoke(k) {
  if (!window.confirm(`确定撤销 API Key「${k.keyName || k.keyPrefix}」吗？撤销后无法恢复。`)) return
  busyId.value = k.id
  error.value = ''
  try {
    await keysApi.revoke(k.id)
    await load()
  } catch (e) {
    error.value = e.message || '撤销失败'
  } finally {
    busyId.value = null
  }
}

async function copyKey() {
  if (!created.value?.apiKey) return
  try {
    await navigator.clipboard.writeText(created.value.apiKey)
    copied.value = true
  } catch {
    copied.value = false
  }
}

onMounted(reload)
</script>
