<template>
  <div class="login-wrap">
    <div class="login-card">
      <div class="login-brand">
        <div class="brand-mark">G</div>
        <div>
          <div style="font-weight: 650; font-size: 15px">LLM Gateway</div>
          <div class="muted small">模型路由与计费控制台</div>
        </div>
      </div>

      <h1 class="login-title">{{ mode === 'login' ? '欢迎回来' : '创建账号' }}</h1>
      <p class="login-sub">
        {{ mode === 'login' ? '登录以管理你的 API Key 与用量。' : '注册一个账号，立即开始调用模型。' }}
      </p>

      <div class="tabs" role="tablist">
        <button type="button" :class="{ active: mode === 'login' }" @click="switchMode('login')">登录</button>
        <button type="button" :class="{ active: mode === 'register' }" @click="switchMode('register')">注册</button>
      </div>

      <form class="login-form" @submit.prevent="submit" novalidate>
        <div class="field">
          <label for="username">用户名</label>
          <input
            id="username"
            v-model="form.username"
            class="input"
            type="text"
            autocomplete="username"
            :placeholder="mode === 'register' ? '3–40 位字母、数字、点、下划线或连字符' : '请输入用户名'"
            required
            @blur="touched.username = true"
          />
          <template v-if="mode === 'register'">
            <span class="hint">3–40 位 ASCII 字母、数字、点（.）、下划线（_）或连字符（-）；提交时自动去除首尾空格并转为小写。</span>
            <span v-if="showUsernameIssue" class="hint" style="color: var(--danger)">{{ usernameIssue }}</span>
          </template>
        </div>
        <div class="field">
          <label for="password">密码</label>
          <input
            id="password"
            v-model="form.password"
            class="input"
            type="password"
            :autocomplete="mode === 'login' ? 'current-password' : 'new-password'"
            :placeholder="mode === 'register' ? '至少 8 个字符' : '请输入密码'"
            required
            @blur="touched.password = true"
          />
          <template v-if="mode === 'register'">
            <span class="hint">至少 8 个字符，且 UTF-8 编码不超过 72 字节（1 个中文字符约占 3 字节）。</span>
            <span v-if="showPasswordIssue" class="hint" style="color: var(--danger)">{{ passwordIssue }}</span>
          </template>
        </div>
        <div v-if="mode === 'register'" class="field">
          <label for="confirm">确认密码</label>
          <input
            id="confirm"
            v-model="form.confirm"
            class="input"
            type="password"
            autocomplete="new-password"
            placeholder="请再次输入密码"
            required
            @blur="touched.confirm = true"
          />
          <span v-if="showConfirmIssue" class="hint" style="color: var(--danger)">{{ confirmIssue }}</span>
        </div>

        <div v-if="error" class="alert alert-error">{{ error }}</div>
        <div v-if="notice" class="alert alert-success">{{ notice }}</div>

        <button class="btn btn-primary" type="submit" :disabled="loading">
          <span v-if="loading" class="spinner"></span>
          {{ loading ? '请稍候…' : mode === 'login' ? '登录' : '注册并登录' }}
        </button>
      </form>
    </div>
  </div>
</template>

<script setup>
import { computed, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { login, register } from '../stores/auth'
import { utf8ByteLength } from '../utils/format'

const USERNAME_PATTERN = /^[a-z0-9_.-]{3,40}$/

const router = useRouter()
const route = useRoute()

const mode = ref('login')
const loading = ref(false)
const error = ref('')
const notice = ref('')
const submitted = ref(false)
const touched = reactive({ username: false, password: false, confirm: false })
const form = reactive({ username: '', password: '', confirm: '' })

function normalizeUsername(value) {
  return String(value ?? '').trim().toLowerCase()
}

const usernameIssue = computed(() => {
  const name = normalizeUsername(form.username)
  if (!name) return '请输入用户名'
  if (!USERNAME_PATTERN.test(name)) {
    return '用户名需为 3–40 位 ASCII 字母、数字、点（.）、下划线（_）或连字符（-）'
  }
  return ''
})

const passwordIssue = computed(() => {
  const pwd = String(form.password ?? '')
  if (!pwd) return '请输入密码'
  if (pwd.length < 8) return '密码至少需要 8 个字符'
  const bytes = utf8ByteLength(pwd)
  if (bytes > 72) return `密码 UTF-8 编码为 ${bytes} 字节，不能超过 72 字节`
  return ''
})

const confirmIssue = computed(() => {
  if (!form.confirm) return '请再次输入密码'
  if (form.confirm !== form.password) return '两次输入的密码不一致'
  return ''
})

const showUsernameIssue = computed(() => (submitted.value || touched.username) && !!usernameIssue.value)
const showPasswordIssue = computed(() => (submitted.value || touched.password) && !!passwordIssue.value)
const showConfirmIssue = computed(() => (submitted.value || touched.confirm) && !!confirmIssue.value)

function switchMode(next) {
  mode.value = next
  error.value = ''
  notice.value = ''
  submitted.value = false
  touched.username = touched.password = touched.confirm = false
  form.password = ''
  form.confirm = ''
}

function goNext() {
  const redirect = typeof route.query.redirect === 'string' && route.query.redirect.startsWith('/')
    ? route.query.redirect
    : '/keys'
  router.replace(redirect)
}

async function submit() {
  error.value = ''
  notice.value = ''
  submitted.value = true

  if (mode.value === 'register') {
    const username = normalizeUsername(form.username)
    if (usernameIssue.value) {
      error.value = usernameIssue.value
      return
    }
    if (passwordIssue.value) {
      error.value = passwordIssue.value
      return
    }
    if (confirmIssue.value) {
      error.value = confirmIssue.value
      return
    }
    form.username = username
    loading.value = true
    try {
      await register(username, form.password)
      // 注册接口不返回 token，自动登录进入控制台
      try {
        await login(username, form.password)
        goNext()
      } catch {
        mode.value = 'login'
        submitted.value = false
        form.password = ''
        form.confirm = ''
        notice.value = '注册成功，请登录。'
      }
    } catch (e) {
      error.value = e.message || '注册失败'
    } finally {
      loading.value = false
    }
    return
  }

  if (!normalizeUsername(form.username) || !form.password) {
    error.value = '请输入用户名和密码'
    return
  }
  const username = normalizeUsername(form.username)
  form.username = username
  loading.value = true
  try {
    await login(username, form.password)
    goNext()
  } catch (e) {
    error.value = e.message || '登录失败'
  } finally {
    loading.value = false
  }
}
</script>
