<template>
  <AppShell>
    <div class="page">
      <div class="page-head">
        <div>
          <h1 class="page-title">管理后台</h1>
          <p class="page-sub">管理上游渠道、用户配额与渠道健康状态。</p>
        </div>
      </div>

      <div class="tabs" style="max-width: 460px; margin-bottom: 20px">
        <button type="button" :class="{ active: tab === 'channels' }" @click="switchTab('channels')">渠道</button>
        <button type="button" :class="{ active: tab === 'pricing' }" @click="switchTab('pricing')">模型定价</button>
        <button type="button" :class="{ active: tab === 'users' }" @click="switchTab('users')">用户</button>
        <button type="button" :class="{ active: tab === 'health' }" @click="switchTab('health')">渠道健康</button>
      </div>

      <div v-if="error" class="alert alert-error" style="margin-bottom: 14px">{{ error }}</div>

      <div v-if="tab === 'channels' && unpricedModels.length" class="alert alert-info" style="margin-bottom: 14px; display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap">
        <span>
          刚保存的渠道中包含以下仍在使用默认兜底价（¥1 / 百万 Token）的模型：
          <span v-for="m in unpricedModels" :key="m" class="tag" style="margin-left: 4px">{{ m }}</span>
        </span>
        <div style="display: flex; gap: 8px">
          <button class="btn btn-sm btn-primary" type="button" @click="goToPricingTab">前往设置定价</button>
          <button class="btn btn-sm btn-ghost" type="button" @click="unpricedModels = []">忽略</button>
        </div>
      </div>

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

      <!-- ================= 模型定价 ================= -->
      <div v-else-if="tab === 'pricing'" class="card">
        <div class="card-head">
          <h2 class="card-title">模型定价（元 / 百万 Token）</h2>
          <div style="display: flex; gap: 8px">
            <button class="btn btn-sm" type="button" :disabled="loading" @click="loadPricing">刷新</button>
            <button class="btn btn-sm btn-primary" type="button" @click="openCreatePricing">+ 新增模型定价</button>
          </div>
        </div>
        <div class="small muted" style="padding: 10px 18px 0">
          按官方价格设置各模型单价（输入 / 缓存读取 / 输出，单位 <strong>¥ / 百万 Token</strong>），填 0 表示免费；未单独配置的模型沿用默认兜底价 ¥1 / 百万 Token。
        </div>
        <div class="table-wrap">
          <table class="table">
            <thead>
              <tr>
                <th>模型</th>
                <th>定价来源</th>
                <th class="num">输入价 (¥/1M)</th>
                <th class="num">缓存读取价 (¥/1M)</th>
                <th class="num">输出价 (¥/1M)</th>
                <th>更新时间</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-if="loading && !pricingRows.length">
                <td colspan="7" class="empty"><span class="spinner"></span> 加载中…</td>
              </tr>
              <tr v-else-if="!pricingRows.length">
                <td colspan="7" class="empty">暂无模型或自定义定价。</td>
              </tr>
              <tr v-for="p in pricingRows" :key="p.model">
                <td>
                  <span class="tag">{{ p.model }}</span>
                  <span
                    class="badge plain"
                    :class="catalogBadgeClass(p)"
                    style="margin-left: 6px"
                  >{{ catalogBadgeLabel(p) }}</span>
                </td>
                <td>
                  <span class="badge plain" :class="p.custom ? 'badge-info' : 'badge-neutral'">
                    {{ p.custom ? '自定义' : '默认兜底' }}
                  </span>
                  <span v-if="isFreePricing(p)" class="badge badge-success plain" style="margin-left: 4px">免费</span>
                </td>
                <td class="num mono nowrap">{{ fmtPricePer1M(p.inputMicrosPerMillion) }}</td>
                <td class="num mono nowrap">{{ fmtPricePer1M(p.cachedInputMicrosPerMillion) }}</td>
                <td class="num mono nowrap">{{ fmtPricePer1M(p.outputMicrosPerMillion) }}</td>
                <td class="nowrap small muted">{{ p.updatedAt ? fmtTime(p.updatedAt) : '—' }}</td>
                <td>
                  <div class="actions">
                    <button class="btn-link" type="button" @click="openEditPricing(p)">
                      {{ p.custom ? '编辑' : '设置定价' }}
                    </button>
                    <button
                      v-if="p.custom"
                      class="btn-link danger"
                      type="button"
                      :disabled="busyId === 'pr-' + p.model"
                      @click="resetPricing(p)"
                    >恢复默认</button>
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

    <!-- 模型定价表单 -->
    <Modal v-if="showPricingForm" :title="editingPricing ? `设置定价 · ${pricingForm.model}` : '新增模型定价'" @close="closePricingForm">
      <form class="login-form" style="gap: 14px" @submit.prevent="savePricing">
        <div class="field">
          <label for="pr-model">模型 ID</label>
          <input
            id="pr-model"
            v-model.trim="pricingForm.model"
            class="input mono"
            type="text"
            list="pricing-model-options"
            placeholder="例如：deepseek-chat"
            :readonly="editingPricing"
            required
          />
          <datalist id="pricing-model-options">
            <option v-for="m in pricingModelSuggestions" :key="m" :value="m"></option>
          </datalist>
          <span class="hint">与上游渠道配置的模型名保持一致。</span>
        </div>

        <div class="field">
          <span class="small muted">快捷填充（单位：¥ / 百万 Token）</span>
          <div class="chip-list">
            <button type="button" class="chip" @click="applyPricingPreset('0', '0', '0')">免费 (0 / 0 / 0)</button>
            <button type="button" class="chip" @click="applyPricingPreset('2', '0.2', '8')">DeepSeek 参考 (2 / 0.2 / 8)</button>
            <button type="button" class="chip" @click="applyPricingPreset('1', '0.5', '4')">轻量模型参考 (1 / 0.5 / 4)</button>
          </div>
        </div>

        <div class="row-2">
          <div class="field">
            <label for="pr-input">输入价（¥ / 1M）</label>
            <input id="pr-input" v-model.trim="pricingForm.inputYuan" class="input mono" type="text" inputmode="decimal" placeholder="例如：2" required />
          </div>
          <div class="field">
            <label for="pr-cached">缓存读取价（¥ / 1M）</label>
            <input id="pr-cached" v-model.trim="pricingForm.cachedInputYuan" class="input mono" type="text" inputmode="decimal" placeholder="例如：0.2" required />
          </div>
        </div>
        <div class="field">
          <label for="pr-output">输出价（¥ / 1M）</label>
          <input id="pr-output" v-model.trim="pricingForm.outputYuan" class="input mono" type="text" inputmode="decimal" placeholder="例如：8" required />
          <span class="hint">最多支持 6 位小数（精确到 1 微元 / 百万 Token）。填 0 表示免费。</span>
        </div>

        <div v-if="pricingPreview" class="alert alert-info" style="font-size: 12.5px">
          <div>
            <strong>试算预览：</strong>假设输入 10,000 Token（含 5,000 缓存读取）+ 输出 2,000 Token
          </div>
          <div class="mono" style="margin-top: 2px">
            预计费用：{{ fmtMicros(pricingPreview) }}（{{ pricingPreview.toLocaleString('zh-CN') }} 微元）
          </div>
        </div>

        <div v-if="formError" class="alert alert-error">{{ formError }}</div>

        <div class="modal-foot" style="margin: 6px -20px -20px; padding: 14px 20px">
          <button class="btn" type="button" @click="closePricingForm">取消</button>
          <button class="btn btn-primary" type="submit" :disabled="saving">
            <span v-if="saving" class="spinner"></span>
            {{ saving ? '保存中…' : '保存定价' }}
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
          <dt>当前剩余</dt>
          <dd>{{ quotaUser.remainingMicros == null ? '—' : fmtMicros(quotaUser.remainingMicros) }}</dd>
        </dl>

        <div class="tabs" style="max-width: 300px">
          <button type="button" :class="{ active: quotaForm.mode === 'delta' }" @click="setQuotaMode('delta')">追加 / 扣减（¥）</button>
          <button type="button" :class="{ active: quotaForm.mode === 'set' }" @click="setQuotaMode('set')">直接设为总额度（¥）</button>
        </div>

        <div v-if="quotaForm.mode === 'delta'" class="field">
          <label for="q-delta">变动金额（元，¥）</label>
          <div class="chip-list" style="margin-bottom: 4px">
            <button v-for="amt in [1, 10, 50, 100]" :key="amt" type="button" class="chip" @click="quotaForm.deltaYuan = `+${amt}`">+¥{{ amt }}</button>
          </div>
          <input id="q-delta" v-model.trim="quotaForm.deltaYuan" class="input mono" type="text" inputmode="decimal" placeholder="例如：10 或 -5" required />
          <span class="hint">正数为追加额度，负数为扣减额度；最多支持 6 位小数。</span>
        </div>

        <div v-else class="field">
          <label for="q-limit">新总额度（元，¥）</label>
          <input id="q-limit" v-model.trim="quotaForm.targetYuan" class="input mono" type="text" inputmode="decimal" placeholder="例如：100" required />
          <span class="hint">最多支持 6 位小数；单用户上限为 ¥1,000,000。</span>
        </div>

        <div v-if="quotaPreview.valid" class="alert alert-info" style="font-size: 12.5px">
          调整后总额度：<strong>{{ fmtMicros(quotaPreview.targetMicros) }}</strong>
          · 预计剩余：<strong>{{ fmtMicros(quotaPreview.remainingMicros) }}</strong>
        </div>
        <div v-else-if="quotaPreview.error" class="alert alert-error" style="font-size: 12.5px">
          {{ quotaPreview.error }}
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
import {
  MAX_QUOTA_MICROS,
  fmtMicros,
  fmtPricePer1M,
  fmtTime,
  isFreePricing,
  microsToYuanInput,
  parseModelList,
  parseModels,
  signedYuanInputToMicros,
  yuanInputToMicros,
} from '../utils/format'
import { modelStatusLabel } from '../utils/gateway'

const tab = ref('channels')
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const formError = ref('')
const busyId = ref(null)

const channels = ref([])
const pricingRows = ref([])
const unpricedModels = ref([])
const users = ref([])
const health = ref([])

const showPricingForm = ref(false)
const editingPricing = ref(false)
const pricingForm = reactive({ model: '', inputYuan: '', cachedInputYuan: '', outputYuan: '' })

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
const quotaForm = reactive({ mode: 'delta', deltaYuan: '+10', targetYuan: '' })

const pricingModelSuggestions = computed(() =>
  pricingRows.value.filter((p) => p.inCatalog).map((p) => p.model),
)

const pricingPreview = computed(() => {
  const input = yuanInputToMicros(pricingForm.inputYuan)
  const cached = yuanInputToMicros(pricingForm.cachedInputYuan)
  const output = yuanInputToMicros(pricingForm.outputYuan)
  if (input === null || cached === null || output === null) return null
  const scaled = 5000n * BigInt(input) + 5000n * BigInt(cached) + 2000n * BigInt(output)
  if (scaled <= 0n) return 0
  const micros = (scaled + 999_999n) / 1_000_000n
  return micros > BigInt(MAX_QUOTA_MICROS) ? MAX_QUOTA_MICROS : Number(micros)
})

const quotaPreview = computed(() => {
  if (!quotaUser.value) return { valid: false, error: '' }
  const currentLimit = Number(quotaUser.value.quotaLimitMicros || 0)
  const used = Number(quotaUser.value.quotaUsedMicros || 0)
  if (quotaForm.mode === 'delta') {
    if (!String(quotaForm.deltaYuan ?? '').trim()) return { valid: false, error: '' }
    const delta = signedYuanInputToMicros(quotaForm.deltaYuan)
    if (delta === null) return { valid: false, error: '请输入有效金额（例如 10 或 -5，最多 6 位小数）' }
    const target = currentLimit + delta
    if (target < 0) return { valid: false, error: '调整后总额度不能小于 0' }
    if (target > MAX_QUOTA_MICROS) return { valid: false, error: '调整后总额度不能超过 ¥1,000,000' }
    return { valid: true, targetMicros: target, remainingMicros: Math.max(0, target - used), error: '' }
  }
  if (!String(quotaForm.targetYuan ?? '').trim()) return { valid: false, error: '' }
  const target = yuanInputToMicros(quotaForm.targetYuan)
  if (target === null) return { valid: false, error: '请输入 0–1,000,000 之间的金额（最多 6 位小数）' }
  return { valid: true, targetMicros: target, remainingMicros: Math.max(0, target - used), error: '' }
})

function catalogBadgeLabel(p) {
  if (!p?.inCatalog) return '未挂渠道'
  return modelStatusLabel(p.status)
}

function catalogBadgeClass(p) {
  if (!p?.inCatalog) return 'badge-neutral'
  if (p.status === 'AVAILABLE') return 'badge-success'
  if (p.status === 'UNAVAILABLE') return 'badge-warn'
  return 'badge-neutral'
}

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

async function loadPricing() {
  loading.value = true
  error.value = ''
  try {
    const res = await adminApi.pricing()
    pricingRows.value = Array.isArray(res) ? res : res?.items || []
  } catch (e) {
    error.value = e.message || '加载模型定价失败'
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
  else if (next === 'pricing') loadPricing()
  else if (next === 'users') loadUsers()
  else loadHealth()
}

function goToPricingTab() {
  unpricedModels.value = []
  switchTab('pricing')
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
    try {
      const rows = await adminApi.pricing()
      pricingRows.value = Array.isArray(rows) ? rows : []
      const defaultModels = new Set(pricingRows.value.filter((p) => !p.custom).map((p) => p.model))
      unpricedModels.value = parseModelList(payload.models).filter((m) => defaultModels.has(m))
    } catch {
      unpricedModels.value = []
    }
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

function openCreatePricing() {
  formError.value = ''
  editingPricing.value = false
  pricingForm.model = ''
  pricingForm.inputYuan = ''
  pricingForm.cachedInputYuan = '0'
  pricingForm.outputYuan = ''
  showPricingForm.value = true
}

function openEditPricing(p) {
  formError.value = ''
  editingPricing.value = true
  pricingForm.model = p.model
  pricingForm.inputYuan = microsToYuanInput(p.inputMicrosPerMillion)
  pricingForm.cachedInputYuan = microsToYuanInput(p.cachedInputMicrosPerMillion)
  pricingForm.outputYuan = microsToYuanInput(p.outputMicrosPerMillion)
  showPricingForm.value = true
}

function closePricingForm() {
  if (saving.value) return
  showPricingForm.value = false
}

function applyPricingPreset(inputYuan, cachedYuan, outputYuan) {
  pricingForm.inputYuan = inputYuan
  pricingForm.cachedInputYuan = cachedYuan
  pricingForm.outputYuan = outputYuan
  formError.value = ''
}

async function savePricing() {
  formError.value = ''
  if (!pricingForm.model) {
    formError.value = '请输入模型 ID'
    return
  }
  const inputMicrosPerMillion = yuanInputToMicros(pricingForm.inputYuan)
  const cachedInputMicrosPerMillion = yuanInputToMicros(pricingForm.cachedInputYuan)
  const outputMicrosPerMillion = yuanInputToMicros(pricingForm.outputYuan)
  if (inputMicrosPerMillion === null || cachedInputMicrosPerMillion === null || outputMicrosPerMillion === null) {
    formError.value = '单价需为 0–1,000,000 之间的数字（最多 6 位小数）'
    return
  }
  saving.value = true
  try {
    await adminApi.savePricing({
      model: pricingForm.model,
      inputMicrosPerMillion,
      cachedInputMicrosPerMillion,
      outputMicrosPerMillion,
    })
    showPricingForm.value = false
    await loadPricing()
    await fetchMe()
  } catch (e) {
    formError.value = e.message || '保存定价失败'
  } finally {
    saving.value = false
  }
}

async function resetPricing(p) {
  if (!window.confirm(`确定将模型「${p.model}」恢复为默认兜底价（¥1 / 百万 Token）吗？`)) return
  busyId.value = 'pr-' + p.model
  error.value = ''
  try {
    await adminApi.deletePricing(p.model)
    await loadPricing()
    await fetchMe()
  } catch (e) {
    error.value = e.message || '恢复默认失败'
  } finally {
    busyId.value = null
  }
}

function setQuotaMode(mode) {
  quotaForm.mode = mode
  formError.value = ''
  if (mode === 'set' && quotaUser.value && quotaForm.targetYuan === '') {
    quotaForm.targetYuan = microsToYuanInput(quotaUser.value.quotaLimitMicros ?? 0)
  }
}

function openQuota(u) {
  formError.value = ''
  quotaUser.value = u
  quotaForm.mode = 'delta'
  quotaForm.deltaYuan = '+10'
  quotaForm.targetYuan = microsToYuanInput(u.quotaLimitMicros ?? 0)
}

async function saveQuota() {
  if (!quotaUser.value) return
  formError.value = ''
  if (!quotaPreview.value.valid) {
    formError.value = quotaPreview.value.error || '请输入有效的金额（元）'
    return
  }
  const savedUserId = quotaUser.value.id
  saving.value = true
  try {
    await adminApi.setUserQuota(quotaUser.value.id, quotaPreview.value.targetMicros)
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
