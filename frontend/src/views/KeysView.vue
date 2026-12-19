<template>
  <AppShell>
    <div class="page">
      <div class="page-head">
        <div>
          <h1 class="page-title">API Key</h1>
          <p class="page-sub">创建与管理访问网关的密钥、模型范围与配额。</p>
        </div>
        <button class="btn btn-primary" type="button" @click="openCreate">+ 新建 API Key</button>
      </div>

      <div class="stat-grid" style="margin-bottom: 18px">
        <div class="stat stat-accent">
          <div class="stat-label">个人剩余额度</div>
          <div class="stat-value">{{ fmtMicros(auth.user?.remainingMicros) }}</div>
          <div class="stat-sub">
            总额度 {{ fmtMicros(auth.user?.quotaLimitMicros) }} · 已用 {{ fmtMicros(auth.user?.quotaUsedMicros) }}
          </div>
          <div class="progress-track" :title="`已使用 ${quotaUsagePercent}%`">
            <div class="progress-fill" :style="{ width: `${quotaUsagePercent}%` }"></div>
          </div>
        </div>
        <div class="stat">
          <div class="stat-label">有效 API Key</div>
          <div class="stat-value">
            {{ activeKeyCount }}<span class="muted" style="font-size: 15px; font-weight: 500"> / {{ keys.length }}</span>
          </div>
          <div class="stat-sub">每个子 Key 可独立设置模型范围、RPM 与额度上限</div>
        </div>
        <div class="stat">
          <div class="stat-label">可用模型</div>
          <div class="stat-value">
            {{ availableModels.length }}<span class="muted" style="font-size: 15px; font-weight: 500"> / {{ catalogModels.length }}</span>
          </div>
          <div class="stat-sub">{{ pricingSummaryText }}</div>
        </div>
      </div>

      <!-- 接入信息：Base URL 与最小 curl 示例（仅占位符，不含明文 Key） -->
      <div class="card" style="margin-bottom: 18px">
        <div class="card-head">
          <h2 class="card-title">接入信息</h2>
          <span class="muted small">调用需要你的 API Key 与模型 ID（Model）</span>
        </div>
        <div class="card-body" style="display: flex; flex-direction: column; gap: 16px">
          <div class="connect-grid">
            <div class="field">
              <div class="field-head">
                <label for="gateway-base-url">Base URL</label>
                <button class="btn btn-sm" type="button" @click="copyBaseUrl">{{ baseCopied ? '已复制' : '复制 Base URL' }}</button>
              </div>
              <input id="gateway-base-url" class="input mono" type="text" readonly :value="baseUrl" style="background: #f8fafd" />
              <span class="hint">在 OpenAI 兼容客户端填写以上地址。用子 Key 调用 <code>GET {{ basePath }}/models</code> 可以查询它实际可用的模型。</span>
            </div>
            <div class="field">
              <div class="field-head">
                <label for="gateway-curl">最小 curl 示例</label>
                <button class="btn btn-sm" type="button" @click="copyCurl">{{ curlCopied ? '已复制' : '复制示例' }}</button>
              </div>
              <pre id="gateway-curl" class="code-box">{{ curlExample }}</pre>
              <span class="hint">
                请将 <code>{{ KEY_PLACEHOLDER }}</code> 替换为你的 API Key，将 <code>{{ MODEL_PLACEHOLDER }}</code> 替换为可用模型 ID，例如
                <template v-if="availableModels.length">
                  <span v-for="m in availableModels.slice(0, 3)" :key="m.id" class="tag">{{ m.id }}</span>
                </template>
                <template v-else>具体模型名</template>
              </span>
            </div>
          </div>
          <div class="section-divider"></div>
          <div>
            <div class="small muted" style="margin-bottom: 8px; font-weight: 500">模型目录与价格（元 / 百万 Token）</div>
            <div v-if="!catalogModels.length" class="alert alert-error">
              网关尚未配置任何可用模型，请联系管理员在渠道中添加模型后再签发或调用。
            </div>
            <div v-else-if="!availableModels.length" class="alert alert-warn">
              当前所有模型均暂不可用（已禁用或上游不可用），新请求将无法成功，请等待管理员恢复渠道或模型。
            </div>
            <div v-if="catalogModels.length" class="inner-table-wrap">
              <table class="table">
                <thead>
                  <tr>
                    <th>模型</th>
                    <th>状态</th>
                    <th class="num">输入 (¥/1M)</th>
                    <th class="num">缓存读取 (¥/1M)</th>
                    <th class="num">输出 (¥/1M)</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="m in catalogModels" :key="m.id">
                    <td>
                      <span class="tag" :class="{ 'tag-off': m.status !== 'AVAILABLE' }">{{ m.id }}</span>
                      <span v-if="isFreePricing(m)" class="badge badge-success plain" style="margin-left: 4px">免费</span>
                      <span v-else-if="!m.customPricing" class="badge badge-neutral plain" style="margin-left: 4px">默认价</span>
                    </td>
                    <td>
                      <span
                        class="badge plain"
                        :class="m.status === 'AVAILABLE' ? 'badge-success' : m.status === 'UNAVAILABLE' ? 'badge-warn' : 'badge-neutral'"
                      >{{ modelStatusLabel(m.status) }}</span>
                    </td>
                    <td class="num mono nowrap">{{ fmtPricePer1M(m.inputMicrosPerMillion) }}</td>
                    <td class="num mono nowrap">{{ fmtPricePer1M(m.cachedInputMicrosPerMillion) }}</td>
                    <td class="num mono nowrap">{{ fmtPricePer1M(m.outputMicrosPerMillion) }}</td>
                  </tr>
                </tbody>
              </table>
            </div>
          </div>
        </div>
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
                <th>当前可用模型</th>
                <th class="num">RPM 限制</th>
                <th class="num">已用 / 上限</th>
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
                  <template v-if="keyModelView(k).models.length">
                    <span v-for="m in keyModelView(k).models" :key="m" class="tag">{{ m }}</span>
                  </template>
                  <span v-else-if="keyModelView(k).all && availableModels.length" class="badge badge-success plain">全部模型</span>
                  <span v-else class="badge badge-warn plain">无可用模型</span>
                  <div v-if="keyModelView(k).unavailableCount" class="muted small" style="margin-top: 2px">
                    另含 {{ keyModelView(k).unavailableCount }} 个暂不可用或未列出的模型
                  </div>
                </td>
                <td class="num">{{ k.rpmLimit ?? '不限' }}</td>
                <td class="num nowrap">
                  {{ fmtMicros(k.quotaUsedMicros) }}
                  <span class="muted">/ {{ k.quotaLimitMicros == null ? '按账号总额度' : fmtMicros(k.quotaLimitMicros) }}</span>
                </td>
                <td class="nowrap">
                  <span :class="{ 'text-danger': effectiveStatusOf(k) === 'EXPIRED' }">
                    {{ k.expiresAt ? fmtTime(k.expiresAt) : '永不过期' }}
                  </span>
                </td>
                <td>
                  <span class="badge" :class="keyStatusClass(effectiveStatusOf(k))">
                    {{ keyStatusLabel(effectiveStatusOf(k)) }}
                  </span>
                </td>
                <td>
                  <div class="actions">
                    <button class="btn-link" type="button" @click="openEdit(k)">编辑</button>
                    <button
                      v-if="effectiveStatusOf(k) === 'ACTIVE'"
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
      <form id="key-form" class="form-stack" @submit.prevent="save">
        <div class="field">
          <label for="key-name">名称</label>
          <input id="key-name" v-model.trim="form.keyName" class="input" type="text" placeholder="例如：生产环境" required />
        </div>

        <div class="field">
          <label for="key-models">允许的模型</label>
          <div v-if="!catalogModels.length" class="alert alert-error">
            网关尚未配置任何模型，请联系管理员添加渠道后再设置模型范围。
          </div>
          <div v-else-if="!availableModels.length" class="alert alert-warn">
            当前没有可用模型（全部禁用或不可用）；仍可保存模型授权，但恢复前调用不会成功。
          </div>
          <div v-if="availableModels.length" class="chip-list">
            <button
              v-for="m in availableModels"
              :key="m.id"
              type="button"
              class="chip"
              :class="{ active: selectedModels.includes(m.id) }"
              :title="selectedModels.includes(m.id) ? '点击取消选择' : '点击加入授权'"
              @click="toggleModel(m.id)"
            >{{ m.id }}</button>
            <button v-if="selectedModels.length" type="button" class="btn-link small" @click="clearModels">清空（允许全部）</button>
          </div>
          <div v-if="unavailableCatalogModels.length" class="muted small">
            目录中暂不可用：
            <span v-for="m in unavailableCatalogModels" :key="m.id" class="tag tag-off">{{ m.id }} · {{ modelStatusLabel(m.status) }}</span>
          </div>
          <input
            id="key-models"
            v-model="form.allowedModels"
            class="input mono"
            type="text"
            :placeholder="availableModels.length ? '从上方选择，或手动输入模型 ID' : '暂无可用模型，可手动输入模型 ID'"
          />
          <span class="hint">
            多个模型用英文逗号分隔；留空表示允许全部模型。支持中文逗号/顿号输入，保存时会自动规范化为英文逗号并去重。
          </span>
          <span v-if="hasChineseComma(form.allowedModels)" class="hint" style="color: var(--warn)">
            检测到中文逗号或顿号，保存时会自动替换为英文逗号。
          </span>
          <span v-if="editing && preservedLegacyModels.length" class="hint">
            该 Key 已授权的以下模型不在当前可用目录中：{{ preservedLegacyModels.join('、') }}；未手动移除前会保留。
          </span>
        </div>

        <div class="row-2">
          <div class="field">
            <label for="key-rpm">RPM 限制</label>
            <input id="key-rpm" v-model="form.rpmLimit" class="input" type="number" min="1" step="1" placeholder="默认 60" />
            <span class="hint">{{ editing ? '留空将还原为默认 60 RPM。' : '留空使用服务端默认 60 RPM。' }}</span>
          </div>
          <div class="field">
            <label for="key-quota">额度上限（元，¥）</label>
            <input id="key-quota" v-model.trim="form.quotaLimitYuan" class="input mono" type="text" inputmode="decimal" :placeholder="quotaPlaceholder" />
            <span class="hint" v-if="form.quotaLimitYuan !== '' && !quotaFormatInvalid">
              = {{ fmtMicros(quotaParsedMicros) }}
            </span>
            <span class="hint" v-else-if="form.quotaLimitYuan !== '' && quotaFormatInvalid" style="color: var(--danger)">
              请输入 0–1,000,000 之间的数字（最多 6 位小数）。
            </span>
            <span class="hint">
              <template v-if="ownQuotaLimit != null">
                留空将按当前账号总额度 {{ fmtMicros(ownQuotaLimit) }} 设定为一个固定上限；之后账号提额时不会自动跟随，需要手动修改该 Key 的上限。
              </template>
              <template v-else>
                留空将按该 Key 所属账号当前总额度设定为一个固定上限；之后提额需要手动修改。
              </template>
            </span>
            <span v-if="ownQuotaLimit != null" class="hint">自身 Key 的上限不能超过你当前的账号总额度。</span>
            <span v-else-if="isAdmin && editing" class="hint">上限由后端按该用户额度与约束校验。</span>
          </div>
        </div>
        <div class="field">
          <label for="key-expires">过期时间（本地时间，可选）</label>
          <input id="key-expires" v-model="form.expiresAt" class="input" type="datetime-local" />
          <span class="hint">留空表示永不过期。</span>
          <span v-if="expiryPastWarning" class="alert alert-error" style="padding: 6px 10px">
            {{
              expiryTouched
                ? '所选过期时间早于当前时间：保存后该 Key 将立即处于「已过期」状态，无法调用。请改为未来时间或留空。'
                : '该 Key 已过期（过期时间早于当前时间）。修改其他字段可以正常保存；如需恢复使用，请将过期时间改为未来时间。'
            }}
          </span>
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
    <Modal v-if="created" title="API Key 已签发" @close="created = null">
      <div class="alert alert-info">请立即复制并妥善保存完整密钥，关闭后将不再显示。</div>
      <dl class="kv-list">
        <dt>名称</dt>
        <dd>{{ created.keyName }}</dd>
        <dt>前缀</dt>
        <dd class="mono">{{ created.keyPrefix }}…</dd>
      </dl>
      <div class="secret-box">{{ created.apiKey }}</div>
      <div class="copy-row">
        <button class="btn btn-sm" type="button" @click="copyKey">{{ copied ? '已复制密钥' : '复制密钥' }}</button>
      </div>

      <div class="field">
        <label>Base URL</label>
        <div class="copy-row">
          <input class="input mono" type="text" readonly :value="baseUrl" />
          <button class="btn btn-sm" type="button" @click="copyBaseUrl">{{ baseCopied ? '已复制' : '复制' }}</button>
        </div>
      </div>
      <div class="field">
        <label>最小 curl 示例（占位符）</label>
        <pre class="code-box">{{ curlExample }}</pre>
        <span class="hint">
          示例不含明文 Key：请将 <code>{{ KEY_PLACEHOLDER }}</code> 替换为上方刚签发的 Key，将 <code>{{ MODEL_PLACEHOLDER }}</code> 替换为模型 ID。
          <template v-if="createdModelView?.models.length">
            当前该 Key 可用：<span v-for="m in createdModelView.models.slice(0, 4)" :key="m" class="tag">{{ m }}</span>
            <template v-if="createdModelView.models.length > 4"> 等 {{ createdModelView.models.length }} 个模型</template>
          </template>
          <template v-else>
            当前该 Key 暂无可调用模型（所选模型暂不可用、未启用对应渠道或已过期）。
          </template>
        </span>
        <div class="copy-row" style="justify-content: flex-start">
          <button class="btn btn-sm" type="button" @click="copyCurl">{{ curlCopied ? '已复制' : '复制示例' }}</button>
        </div>
      </div>
      <template #footer>
        <button class="btn btn-primary" type="button" @click="created = null">完成</button>
      </template>
    </Modal>
  </AppShell>
</template>

<script setup>
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import AppShell from '../components/AppShell.vue'
import Modal from '../components/Modal.vue'
import { keysApi } from '../api'
import { auth, isAdmin, fetchMe } from '../stores/auth'
import {
  fmtMicros,
  fmtPricePer1M,
  fmtTime,
  hasChineseComma,
  isFreePricing,
  isoToLocalInput,
  localInputToIso,
  microsToYuanInput,
  parseModelList,
  parseModels,
  yuanInputToMicros,
} from '../utils/format'
import {
  KEY_PLACEHOLDER,
  MODEL_PLACEHOLDER,
  availableGatewayModels,
  buildCurlExample,
  gatewayBasePath,
  gatewayBaseUrl,
  gatewayModels,
  modelStatusLabel,
} from '../utils/gateway'
import { copyText } from '../utils/clipboard'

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
const form = reactive({ keyName: '', allowedModels: '', rpmLimit: '', quotaLimitYuan: '', expiresAt: '' })
// 打开编辑时的原始值，用于保留未修改字段（尤其是已过期 Key 的过期时间与已有模型授权）
const original = reactive({ allowedModels: '', expiresAt: '', expiresLocal: '', quotaLimitMicros: null, rpmLimit: DEFAULT_RPM, keyName: '' })

const created = ref(null)
const copied = ref(false)
const baseCopied = ref(false)
const curlCopied = ref(false)
const nowTick = ref(Date.now())

const baseUrl = computed(() => gatewayBaseUrl(auth.user))
const basePath = computed(() => gatewayBasePath(auth.user))
const curlExample = computed(() => buildCurlExample(baseUrl.value))
const catalogModels = computed(() => gatewayModels(auth.user))
const availableModels = computed(() => availableGatewayModels(auth.user))
const availableIds = computed(() => new Set(availableModels.value.map((m) => m.id)))
const unavailableCatalogModels = computed(() =>
  catalogModels.value.filter((m) => m.status !== 'AVAILABLE'),
)
const createdModelView = computed(() => (created.value ? keyModelView(created.value) : null))
const activeKeyCount = computed(() => keys.value.filter((k) => effectiveStatusOf(k) === 'ACTIVE').length)
const quotaUsagePercent = computed(() => {
  const limit = Number(auth.user?.quotaLimitMicros || 0)
  const used = Number(auth.user?.quotaUsedMicros || 0)
  if (!Number.isFinite(limit) || limit <= 0) return 0
  return Math.min(100, Math.max(0, Math.round((used / limit) * 100)))
})
const pricingSummaryText = computed(() => {
  if (!catalogModels.value.length) return '暂未配置任何模型'
  const freeCount = catalogModels.value.filter((m) => isFreePricing(m)).length
  const customCount = catalogModels.value.filter((m) => m.customPricing).length
  const parts = []
  if (customCount) parts.push(`${customCount} 个已设官方价`)
  if (freeCount) parts.push(`${freeCount} 个免费`)
  return parts.length ? parts.join(' · ') : '当前模型均使用默认兜底价'
})

// 当前登录用户的额度上限；管理员编辑他人 Key 时不使用该值约束
const ownQuotaLimit = computed(() => {
  if (!auth.user) return null
  if (editing.value && editing.value.userId !== auth.user.id) return null
  const n = Number(auth.user.quotaLimitMicros)
  return Number.isFinite(n) ? n : null
})

const quotaPlaceholder = computed(() =>
  ownQuotaLimit.value != null ? `当前账号总额度 ${microsToYuanInput(ownQuotaLimit.value)} 元` : '按所属账号总额度',
)

const quotaParsedMicros = computed(() => yuanInputToMicros(form.quotaLimitYuan))

const quotaFormatInvalid = computed(() => {
  const text = String(form.quotaLimitYuan ?? '').trim()
  if (text === '') return true
  return quotaParsedMicros.value === null
})

const selectedModels = computed(() => parseModelList(form.allowedModels))

const preservedLegacyModels = computed(() => {
  if (!editing.value) return []
  return parseModelList(original.allowedModels).filter((m) => !availableIds.value.has(m))
})

const expiryTouched = computed(() => {
  if (!editing.value) return true
  return form.expiresAt !== original.expiresLocal
})

const expiryIsPast = computed(() => {
  if (!form.expiresAt) return false
  const d = new Date(form.expiresAt)
  if (Number.isNaN(d.getTime())) return false
  return d.getTime() <= nowTick.value
})

// 已过期 Key 未修改过期时间时只提示不阻止；新建或主动改为过去时间时阻止提交
const expiryPastWarning = computed(() => expiryIsPast.value)
const expiryBlocksSubmit = computed(() => expiryIsPast.value && expiryTouched.value)

function effectiveStatusOf(k) {
  const status = k.effectiveStatus || k.status
  if (status === 'REVOKED' || status === 'EXPIRED') return status
  if (k.expiresAt && new Date(k.expiresAt).getTime() <= nowTick.value) return 'EXPIRED'
  return 'ACTIVE'
}

function keyStatusLabel(status) {
  if (status === 'ACTIVE') return '启用'
  if (status === 'EXPIRED') return '已过期'
  if (status === 'REVOKED') return '已撤销'
  return status || '未知'
}

function keyStatusClass(status) {
  if (status === 'ACTIVE') return 'badge-success'
  if (status === 'EXPIRED') return 'badge-warn'
  if (status === 'REVOKED') return 'badge-danger'
  return 'badge-neutral'
}

// 按 Key 的授权范围与当前可用目录求交集
function keyModelView(k) {
  if (effectiveStatusOf(k) !== 'ACTIVE') return { all: false, models: [], unavailableCount: 0 }
  const allowed = parseModels(k.allowedModels)
  const available = availableIds.value
  if (!allowed.length) {
    return {
      all: true,
      models: availableModels.value.map((m) => m.id),
      unavailableCount: 0,
    }
  }
  const effective = allowed.filter((m) => available.has(m))
  const unavailableCount = allowed.length - effective.length
  return { all: false, models: effective, unavailableCount }
}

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

// 刷新密钥列表与个人额度（单独拉取 /api/auth/me 以获取最新个人剩余额度与模型目录）
function reload() {
  load()
  fetchMe()
}

function clearFilter() {
  filterUserId.value = ''
  load()
}

function resetForm() {
  form.keyName = ''
  form.allowedModels = ''
  form.rpmLimit = ''
  form.quotaLimitYuan = ''
  form.expiresAt = ''
  formError.value = ''
  original.allowedModels = ''
  original.expiresAt = ''
  original.expiresLocal = ''
  original.quotaLimitMicros = null
  original.rpmLimit = DEFAULT_RPM
  original.keyName = ''
}

function openCreate() {
  resetForm()
  nowTick.value = Date.now()
  editing.value = null
  showForm.value = true
}

function openEdit(k) {
  resetForm()
  nowTick.value = Date.now()
  editing.value = k
  form.keyName = k.keyName || ''
  form.allowedModels = k.allowedModels || ''
  form.rpmLimit = k.rpmLimit ?? ''
  form.quotaLimitYuan = microsToYuanInput(k.quotaLimitMicros)
  form.expiresAt = isoToLocalInput(k.expiresAt)
  original.allowedModels = k.allowedModels || ''
  original.expiresAt = k.expiresAt || ''
  original.expiresLocal = form.expiresAt
  original.quotaLimitMicros = k.quotaLimitMicros ?? null
  original.rpmLimit = k.rpmLimit ?? DEFAULT_RPM
  original.keyName = k.keyName || ''
  showForm.value = true
}

function closeForm() {
  if (saving.value) return
  showForm.value = false
  editing.value = null
}

function toggleModel(id) {
  const list = parseModelList(form.allowedModels)
  const index = list.indexOf(id)
  if (index >= 0) list.splice(index, 1)
  else list.push(id)
  form.allowedModels = list.join(',')
}

function clearModels() {
  form.allowedModels = ''
}

async function save() {
  formError.value = ''
  nowTick.value = Date.now()
  const trimmedName = String(form.keyName ?? '').trim()
  form.keyName = trimmedName
  if (!trimmedName) {
    formError.value = '请输入名称'
    return
  }
  if (form.keyName.length > 80) {
    formError.value = '名称长度需为 1–80 个字符'
    return
  }
  if (form.expiresAt && Number.isNaN(new Date(form.expiresAt).getTime())) {
    formError.value = '过期时间格式不正确'
    return
  }
  if (expiryBlocksSubmit.value) {
    formError.value = '过期时间不能早于当前时间；请选择未来时间或留空表示永不过期'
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
  const quotaText = String(form.quotaLimitYuan ?? '').trim()
  const parsedQuota = quotaText === '' ? null : yuanInputToMicros(quotaText)
  if (quotaText !== '') {
    if (parsedQuota === null) {
      formError.value = '额度上限需为 0–1,000,000 之间的数字（元，最多 6 位小数），或留空按当前账号总额度设置'
      return
    }
    const quota = parsedQuota
    const quotaUnchanged =
      editing.value != null &&
      editing.value.quotaLimitMicros != null &&
      quota === Number(editing.value.quotaLimitMicros)
    const remainsInactive =
      editing.value != null &&
      (effectiveStatusOf(editing.value) === 'REVOKED' ||
        (effectiveStatusOf(editing.value) === 'EXPIRED' && !expiryTouched.value))
    if (ownQuotaLimit.value != null && quota > ownQuotaLimit.value && !(quotaUnchanged && remainsInactive)) {
      formError.value = `额度上限不能超过当前账号总额度 ${fmtMicros(ownQuotaLimit.value)}`
      return
    }
  }

  const normalizedModels = parseModelList(form.allowedModels).join(',')
  form.allowedModels = normalizedModels

  saving.value = true
  try {
    if (editing.value) {
      const orig = editing.value
      const patch = {}
      if (form.keyName !== (orig.keyName || '')) patch.keyName = form.keyName
      if (normalizedModels !== parseModelList(original.allowedModels).join(',')) {
        patch.allowedModels = normalizedModels
      }
      if (rpmText === '') {
        // 留空视为还原默认 60 RPM；不能发送非法 null
        if (orig.rpmLimit !== DEFAULT_RPM) patch.rpmLimit = DEFAULT_RPM
      } else if (Number(rpmText) !== orig.rpmLimit) {
        patch.rpmLimit = Number(rpmText)
      }
      if (quotaText === '') {
        // 留空：按当前账号总额度设定固定上限（后端将 null 解析为所属用户总额度）
        if (orig.quotaLimitMicros != null) patch.quotaLimitMicros = null
      } else if (parsedQuota !== Number(orig.quotaLimitMicros)) {
        patch.quotaLimitMicros = parsedQuota
      }
      if (expiryTouched.value) {
        const nextExpires = localInputToIso(form.expiresAt)
        if (nextExpires) patch.expiresAt = nextExpires
        else if (original.expiresAt) patch.expiresAt = null
      }
      if (Object.keys(patch).length) await keysApi.update(orig.id, patch)
    } else {
      const payload = {
        keyName: form.keyName,
        allowedModels: normalizedModels,
        quotaLimitMicros: quotaText === '' ? null : parsedQuota,
        expiresAt: form.expiresAt ? localInputToIso(form.expiresAt) : null,
      }
      // 新建时 RPM 留空不发送，使用服务端默认 60
      if (rpmText !== '') payload.rpmLimit = Number(rpmText)
      const res = await keysApi.create(payload)
      copied.value = false
      baseCopied.value = false
      curlCopied.value = false
      created.value = {
        ...res,
        keyName: form.keyName,
        allowedModels: normalizedModels,
        status: 'ACTIVE',
        expiresAt: payload.expiresAt,
      }
    }
    showForm.value = false
    editing.value = null
    await load()
    fetchMe()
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
  copied.value = await copyText(created.value.apiKey)
}

async function copyBaseUrl() {
  baseCopied.value = await copyText(baseUrl.value)
}

async function copyCurl() {
  curlCopied.value = await copyText(curlExample.value)
}

let expiryTimer
onMounted(() => {
  reload()
  expiryTimer = window.setInterval(() => { nowTick.value = Date.now() }, 1000)
})
onUnmounted(() => window.clearInterval(expiryTimer))
</script>
