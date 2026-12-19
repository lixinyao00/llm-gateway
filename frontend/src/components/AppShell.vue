<template>
  <div class="shell">
    <aside class="sidebar" :class="{ open: menuOpen }">
      <div class="brand">
        <div class="brand-mark">G</div>
        <div>
          <div class="brand-name">LLM Gateway</div>
          <div class="brand-sub">模型路由与计费控制台</div>
        </div>
      </div>

      <nav class="nav">
        <div class="nav-section">控制台</div>
        <RouterLink to="/keys" class="nav-item" active-class="active" @click="menuOpen = false">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M21 2l-2 2m-7.61 7.61a5.5 5.5 0 1 1-7.778 7.778 5.5 5.5 0 0 1 7.777-7.777zm0 0L15.5 7.5m0 0l3 3L22 7l-3-3m-3.5 3.5L19 4"/></svg>
          <span>API Key</span>
        </RouterLink>
        <RouterLink to="/usage" class="nav-item" active-class="active" @click="menuOpen = false">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M3 3v18h18"/><path d="M7 15l4-4 3 3 5-6"/></svg>
          <span>用量统计</span>
        </RouterLink>

        <template v-if="isAdmin">
          <div class="nav-section">管理员</div>
          <RouterLink to="/admin" class="nav-item" active-class="active" @click="menuOpen = false">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M12 2l8 4v6c0 5-3.5 8.5-8 10-4.5-1.5-8-5-8-10V6l8-4z"/><path d="M9 12l2 2 4-4"/></svg>
            <span>管理后台</span>
            <span class="nav-badge">ADMIN</span>
          </RouterLink>
        </template>
      </nav>

      <div class="sidebar-foot">
        <div class="user-card">
          <div class="user-box">
            <div class="avatar">{{ initial }}</div>
            <div style="min-width: 0">
              <div class="user-name">{{ auth.user?.username || '—' }}</div>
              <div class="user-role">{{ isAdmin ? '管理员' : '普通用户' }}</div>
            </div>
          </div>
        </div>
        <button class="logout-btn" type="button" @click="onLogout">退出登录</button>
      </div>
    </aside>

    <div v-if="menuOpen" class="modal-mask" style="padding: 0; background: rgba(17,22,32,0.3); z-index: 45" @click="menuOpen = false"></div>

    <div class="main">
      <div class="mobile-bar">
        <button class="btn btn-sm" type="button" @click="menuOpen = !menuOpen">☰ 菜单</button>
        <span class="muted small">{{ auth.user?.username }}</span>
      </div>
      <slot />
    </div>
  </div>
</template>

<script setup>
import { computed, ref } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import { auth, isAdmin, logout } from '../stores/auth'

const router = useRouter()
const menuOpen = ref(false)

const initial = computed(() => (auth.user?.username || '?').slice(0, 1))

function onLogout() {
  logout()
  router.push('/login')
}
</script>
