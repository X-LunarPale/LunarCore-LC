<script setup>
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessageBox } from 'element-plus'
import { coreMenus } from '../router'
import AppearanceControls from '../components/AppearanceControls.vue'
import GlassSurface from '../components/GlassSurface.vue'
import { useAuth } from '../stores/auth'
import { useApp } from '../stores/app'
import { socket, url } from '../api'
import { t } from '../i18n'
import { buildNavigation } from '../utils/navigation'

const auth = useAuth()
const app = useApp()
const route = useRoute()
const router = useRouter()
const logo = computed(() => url(app.info?.logoUrl || '/favicon.svg'))
const brandName = computed(() => app.info?.brand || 'LunarCore 琉月')
const wsOnline = ref(false)
const mobileViewport = window.matchMedia('(max-width: 899px)')
const narrow = ref(mobileViewport.matches)
const mobileOpen = ref(false)
const menuQuery = ref('')
const sidebar = ref()
const menuScroll = ref()
const menuToggle = ref()
const searchInput = ref()
const main = ref()
const sidebarToggle = ref()
const menuError = ref(false)
const menuLoading = ref(false)
const groupStorageKey = 'lc-nav-open-groups'

function readOpenGroups() {
  try {
    const value = JSON.parse(localStorage.getItem(groupStorageKey) || '["server"]')
    return Array.isArray(value) ? value.filter(id => typeof id === 'string') : []
  } catch { return [] }
}
const openGroups = ref(readOpenGroups())
const collapsed = computed(() => !narrow.value && app.collapsed)
const navigation = computed(() => buildNavigation(coreMenus, app.panels, permission => auth.can(permission), t))
const query = computed(() => menuQuery.value.trim().toLocaleLowerCase())
const groups = computed(() => {
  if (!query.value) return navigation.value
  const matches = buildNavigation(coreMenus, app.panels, permission => auth.can(permission), t, query.value)
  // Prefer direct aliases and titles while keeping related destinations together.
  function score(item) {
    const title = item.title.toLocaleLowerCase()
    if (item.to || title === query.value) return 0
    return title.startsWith(query.value) ? 1 : title.includes(query.value) ? 2 : 3
  }
  for (const group of matches) group.items.sort((a, b) => score(a) - score(b))
  return matches.sort((a, b) => score(a.items[0]) - score(b.items[0]))
})
const results = computed(() => query.value ? groups.value.flatMap(group => group.items) : [])
const selectionKey = ref('')
const selectedIndex = computed(() => Math.max(0, results.value.findIndex(item => item.key === selectionKey.value)))
const selected = computed(() => results.value[selectedIndex.value])
const active = computed(() => {
  if (route.name === 'panel') {
    const ban = route.params.ns === 'anticheat' && app.panels.find(panel => panel.namespace === 'ban')
    if (ban) return `/panel/${ban.namespace}/${ban.id}`
    return `/panel/${route.params.ns}/${route.params.id}`
  }
  return route.path || '/'
})
const activeGroup = computed(() => navigation.value.find(group => group.items.some(item => item.key === active.value))?.id)
const locationGroup = computed(() => navigation.value.find(group => group.id === activeGroup.value))
const locationTitle = computed(() => locationGroup.value?.items.find(item => item.key === active.value)?.title || t(route.meta.title))
const collapseLabel = computed(() => t(narrow.value ? '关闭导航' : collapsed.value ? '展开导航' : '收起导航'))
const connectionLabel = computed(() => t(wsOnline.value ? '实时连接正常' : '实时连接已断开（自动重连中）'))

function saveOpenGroups(value) {
  openGroups.value = value
  try { localStorage.setItem(groupStorageKey, JSON.stringify(value)) } catch { /* Storage may be unavailable. */ }
}
function groupOpen(id) {
  return collapsed.value || id === 'overview' || !!query.value || openGroups.value.includes(id)
}
function toggleGroup(id) {
  saveOpenGroups(openGroups.value.includes(id)
    ? openGroups.value.filter(value => value !== id)
    : [...openGroups.value, id])
}
watch(activeGroup, group => {
  if (group && group !== 'overview' && !openGroups.value.includes(group)) saveOpenGroups([...openGroups.value, group])
}, { immediate: true })

watch(query, () => {
  selectionKey.value = ''
  if (menuScroll.value) menuScroll.value.scrollTop = 0
})
watch([active, collapsed, query, selectedIndex], async () => {
  await nextTick()
  const item = menuScroll.value?.querySelector(query.value ? '.is-match' : '[aria-current="page"]')
  if (!item || !menuScroll.value) return
  const bounds = menuScroll.value.getBoundingClientRect()
  const rect = item.getBoundingClientRect()
  const delta = rect.top < bounds.top ? rect.top - bounds.top - 6
    : rect.bottom > bounds.bottom ? rect.bottom - bounds.bottom + 6 : 0
  if (delta) menuScroll.value.scrollTop += delta
}, { immediate: true, flush: 'post' })

watch(active, async () => {
  const nav = menuScroll.value
  if (!nav || app.reducedMotion || query.value) return
  const previous = nav.querySelector('[aria-current="page"]')
  if (!previous) return
  const top = previous.getBoundingClientRect().top
  await nextTick()
  const current = nav.querySelector('[aria-current="page"]')
  if (!current) return
  const offset = top - current.getBoundingClientRect().top
  current.style.setProperty('--indicator-offset', `${Math.max(-90, Math.min(offset, 90))}px`)
})

const dragOffset = ref(0)
const tipAnchor = ref(null)
let tipTimer
let tipReadyUntil = 0
function hideTip() {
  window.clearTimeout(tipTimer)
  if (tipAnchor.value) tipReadyUntil = performance.now() + 350
  tipAnchor.value = null
}
function revealTip(event) {
  const link = event.currentTarget
  if (!collapsed.value || event.pointerType === 'touch' || tipAnchor.value === link) return
  window.clearTimeout(tipTimer)
  if (event.type === 'focus' || performance.now() < tipReadyUntil) {
    tipAnchor.value = link
    return
  }
  // Postpone the label as long as the pointer is travelling across the rail.
  const speed = Math.hypot(event.movementX || 0, event.movementY || 0)
  tipTimer = window.setTimeout(() => { tipAnchor.value = link }, speed > 3 ? 180 : 100)
}
watch([collapsed, active], hideTip)
let touchOrigin
function startSwipe(event) {
  if (!mobileOpen.value || event.target.closest('input') || event.touches.length !== 1) return cancelSwipe()
  touchOrigin = event.touches[0]
}
function moveSwipe(event) {
  if (!touchOrigin) return
  const delta = event.touches[0].clientX - touchOrigin.clientX
  if (!dragOffset.value && Math.abs(event.touches[0].clientY - touchOrigin.clientY) > Math.abs(delta)) return cancelSwipe()
  if (delta < -8 || dragOffset.value) dragOffset.value = Math.min(0, delta)
}
function cancelSwipe() {
  touchOrigin = null
  dragOffset.value = 0
}
function endSwipe() {
  if (dragOffset.value < -sidebar.value.clientWidth * 0.28) closeMobile()
  cancelSwipe()
}
async function closeMobile() {
  mobileOpen.value = false
  await nextTick()
  menuToggle.value?.focus()
}
async function toggleMenu() {
  if (!narrow.value) {
    menuQuery.value = ''
    app.toggleCollapse()
    return
  }
  if (mobileOpen.value) return closeMobile()
  mobileOpen.value = true
  await nextTick()
  sidebarToggle.value?.focus({ preventScroll: true })
}
async function onSelect(key) {
  const wasMobile = narrow.value && mobileOpen.value
  const failure = route.fullPath === key ? null : await router.push(key)
  if (failure) return
  mobileOpen.value = false
  menuQuery.value = ''
  await nextTick()
  if (wasMobile) focusMain()
}
function focusMain() {
  main.value?.focus({ preventScroll: true })
}
function onNavigationClick(event, key) {
  if (event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return
  event.preventDefault()
  return onSelect(key)
}
function clearSearch() {
  menuQuery.value = ''
  searchInput.value?.focus()
}
function onSearchKey(event) {
  if (event.isComposing) return
  if (event.key === 'Escape' && menuQuery.value) {
    event.stopPropagation()
    event.preventDefault()
    return clearSearch()
  }
  if (!selected.value) return
  if (event.key === 'ArrowUp' || event.key === 'ArrowDown') {
    event.preventDefault()
    const count = results.value.length
    const next = (selectedIndex.value + (event.key === 'ArrowDown' ? 1 : -1) + count) % count
    selectionKey.value = results.value[next].key
  } else if (event.key === 'Enter') {
    event.preventDefault()
    onSelect(selected.value.to || selected.value.key)
  }
}
async function logout() {
  const confirmed = await ElMessageBox.confirm(t('确定要退出登录吗？'), t('退出'), { type: 'warning' }).then(() => true).catch(() => false)
  if (!confirmed) return
  await auth.logout()
  router.replace({ name: 'login' })
}
function onCommand(command) {
  if (command === 'profile') router.push({ name: 'profile' })
  else if (command === 'logout') logout()
  else if (command === 'refresh') refreshPanels(true)
}
function onViewportChange(event) {
  cancelSwipe()
  const focusInNavigation = sidebar.value?.contains(document.activeElement) || document.activeElement === menuToggle.value
  mobileOpen.value = false
  narrow.value = event.matches
  if (focusInNavigation) nextTick(() => (narrow.value ? menuToggle.value : sidebarToggle.value)?.focus())
}
function visibleFocusable(root) {
  if (!root) return []
  return [...root.querySelectorAll('button, input, a[href]')]
    .filter(element => !element.disabled && !element.closest('[inert]') && element.getClientRects().length)
}
function onNavigationKeydown(event) {
  if (!['ArrowUp', 'ArrowDown', 'Home', 'End'].includes(event.key) || event.target.tagName === 'INPUT') return
  const targets = visibleFocusable(event.currentTarget)
  const index = targets.indexOf(event.target)
  if (index < 0) return
  event.preventDefault()
  const next = event.key === 'Home' ? 0 : event.key === 'End' ? targets.length - 1
    : (index + (event.key === 'ArrowDown' ? 1 : -1) + targets.length) % targets.length
  targets[next]?.focus()
}
async function onKeydown(event) {
  if (event.isComposing) return
  if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'k' && !document.querySelector('.el-overlay:not([style*="display: none"])')) {
    event.preventDefault()
    if (narrow.value) mobileOpen.value = true
    else if (collapsed.value) app.toggleCollapse()
    await nextTick()
    searchInput.value?.focus()
    searchInput.value?.select()
    return
  }
  if (!narrow.value || !mobileOpen.value) return
  if (event.key === 'Escape') {
    event.preventDefault()
    closeMobile()
  } else if (event.key === 'Tab') {
    const targets = visibleFocusable(sidebar.value)
    const edge = event.shiftKey ? targets[0] : targets[targets.length - 1]
    if (document.activeElement === edge) {
      event.preventDefault()
      targets[event.shiftKey ? targets.length - 1 : 0]?.focus()
    }
  }
}
watch(() => route.fullPath, () => {
  mobileOpen.value = false
  if (main.value) main.value.scrollTop = 0
})

let offStatus
let panelRefresh
let refreshTimer
const refreshIcon = ref('')
async function refreshPanels(manual = false) {
  if (document.hidden || menuLoading.value) return
  if (manual) {
    window.clearTimeout(refreshTimer)
    refreshIcon.value = 'refresh-cw'
  }
  menuLoading.value = true
  try {
    await app.loadPanels()
    menuError.value = false
  } catch {
    menuError.value = true
  } finally {
    menuLoading.value = false
    if (manual && refreshIcon.value) {
      refreshIcon.value = menuError.value ? 'circle-alert' : 'circle-check'
      refreshTimer = window.setTimeout(() => { refreshIcon.value = '' }, 1800)
    }
  }
}
function refreshOnVisibility() {
  if (!document.hidden) refreshPanels()
}
onMounted(() => {
  app.loadInfo()
  refreshPanels()
  panelRefresh = window.setInterval(refreshPanels, 30000)
  document.addEventListener('visibilitychange', refreshOnVisibility)
  mobileViewport.addEventListener('change', onViewportChange)
  document.addEventListener('keydown', onKeydown)
  offStatus = socket.onStatus(value => { wsOnline.value = value })
  socket.connect()
})
onUnmounted(() => {
  hideTip()
  window.clearInterval(panelRefresh)
  window.clearTimeout(refreshTimer)
  refreshIcon.value = ''
  document.removeEventListener('visibilitychange', refreshOnVisibility)
  mobileViewport.removeEventListener('change', onViewportChange)
  document.removeEventListener('keydown', onKeydown)
  offStatus?.()
})
</script>

<template>
  <div class="app-shell" :class="{ 'navigation-collapsed': collapsed }">
    <a v-if="!mobileOpen" class="skip-link" href="#main-content" @click.prevent="focusMain">{{ t('跳到主要内容') }}</a>
    <Transition name="backdrop">
      <button v-if="narrow && mobileOpen" class="mobile-backdrop" :aria-label="t('关闭导航')" tabindex="-1" @click="closeMobile" />
    </Transition>
    <aside ref="sidebar" class="app-sidebar" data-lc-glass :class="{ 'mobile-open': mobileOpen, dragging: dragOffset }"
      :style="dragOffset ? { '--drag-offset': `${dragOffset}px` } : undefined"
      :inert="narrow && !mobileOpen || undefined" :aria-hidden="narrow && !mobileOpen || undefined"
      @touchstart.passive="startSwipe" @touchmove.passive="moveSwipe" @touchend="endSwipe" @touchcancel="cancelSwipe">
      <GlassSurface v-if="app.liquidGlassEnabled && (!narrow || mobileOpen)" />
      <div class="sidebar-heading">
        <button v-if="!collapsed" type="button" class="brand" :aria-label="t('返回仪表盘')" :title="brandName" @click="onSelect('/')">
          <img :src="logo" class="brand-logo" alt="" />
          <span class="brand-name">{{ brandName }}</span>
        </button>
        <button ref="sidebarToggle" type="button" class="lc-icon-button" :aria-label="collapseLabel" :title="collapseLabel" :aria-expanded="!collapsed" aria-controls="primary-navigation" @click="toggleMenu">
          <Icon v-if="narrow" name="x" :size="17" />
          <svg v-else class="fold-icon" width="19" height="19" viewBox="0 0 24 24" fill="none" stroke="currentColor"
            stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <rect x="2.5" y="3.5" width="19" height="17" rx="3" />
            <path d="M10 4v16" />
            <path d="m17 9-3 3 3 3" />
          </svg>
        </button>
      </div>
      <div v-if="!collapsed" class="navigation-search">
        <Icon name="search" :size="15" />
        <input ref="searchInput" v-model="menuQuery" role="searchbox" autocomplete="off" enterkeyhint="go"
          :aria-label="t('搜索管理功能')" :placeholder="t('搜索')" aria-controls="primary-navigation"
          aria-keyshortcuts="Control+k Meta+k" @keydown="onSearchKey" />
        <span class="search-count" role="status" aria-atomic="true">
          <template v-if="selected"><span class="search-caption">{{ selected.title }}</span>{{ selectedIndex + 1 }}/{{ results.length }}</template>
          <span v-else-if="query" class="search-caption">{{ t('未找到匹配的功能') }}</span>
        </span>
        <Transition name="search-key" mode="out-in">
          <button v-if="menuQuery" type="button" :aria-label="t('清除搜索')" @click="clearSearch"><Icon name="x" :size="14" /></button>
          <kbd v-else-if="!narrow">Ctrl K</kbd>
        </Transition>
      </div>
      <nav id="primary-navigation" ref="menuScroll" class="navigation" :aria-label="t('主导航')" @keydown="onNavigationKeydown" @scroll.passive="hideTip">
        <el-tooltip v-if="tipAnchor" :key="tipAnchor.href" :visible="true" virtual-triggering :virtual-ref="tipAnchor"
          :content="tipAnchor.getAttribute('aria-label')" effect="light" placement="right" :show-arrow="false" :enterable="false" />
        <TransitionGroup name="search-group">
        <section v-for="group in groups" :key="group.id" class="navigation-group" :class="{ 'overview-group': group.id === 'overview' }">
          <button v-if="group.id !== 'overview' && !collapsed" type="button" class="group-toggle" :disabled="!!query" :aria-expanded="groupOpen(group.id)" :aria-controls="`navigation-${group.id}`" @click="toggleGroup(group.id)">
            <Icon :name="group.icon" :size="15" /><span>{{ group.title }}</span><Icon v-if="!query" name="chevron-down" :size="13" :class="{ closed: !groupOpen(group.id) }" />
          </button>
          <span v-else-if="collapsed && group.id !== 'overview'" class="group-divider" :title="group.title" />
          <div :id="`navigation-${group.id}`" class="navigation-fold" :class="{ 'is-open': groupOpen(group.id) }" :inert="!groupOpen(group.id) || undefined">
            <ul class="navigation-items">
              <li v-for="item in group.items" :key="item.key">
                <a :href="router.resolve(item.to || item.key).href" class="navigation-link" :class="{ 'is-match': item.key === selected?.key }"
                  :aria-current="(item.to ? route.fullPath === item.to : item.key === active) ? 'page' : undefined"
                  :aria-label="collapsed ? item.title : undefined"
                  @pointerenter="revealTip" @pointermove="revealTip" @pointerleave="hideTip"
                  @focus="revealTip" @blur="hideTip" @keydown.esc="hideTip"
                  @click="event => onNavigationClick(event, item.to || item.key)">
                  <Icon :name="item.icon" :size="16" />
                  <span v-if="!collapsed">{{ item.title }}</span>
                  <kbd v-if="item.key === selected?.key && !narrow" aria-hidden="true">↵</kbd>
                </a>
              </li>
            </ul>
          </div>
        </section>
        </TransitionGroup>
        <div v-if="!groups.length" class="navigation-empty">{{ t('未找到匹配的功能') }}</div>
        <div v-if="menuError && !collapsed" class="navigation-error">
          <span>{{ t('无法加载导航') }}</span>
          <button type="button" :disabled="menuLoading" @click="refreshPanels(true)"><Icon name="refresh-cw" :size="13" />{{ t('重试') }}</button>
        </div>
      </nav>
      <div v-if="!collapsed" class="sidebar-foot">
        <Icon name="moon" :size="16" /> LunarCore
      </div>
    </aside>
    <div class="app-body" :inert="narrow && mobileOpen || undefined">
      <header class="app-header" data-lc-glass>
        <GlassSurface v-if="app.liquidGlassEnabled" />
        <button v-if="narrow" ref="menuToggle" class="lc-icon-button" type="button" :aria-label="t('展开导航')" :aria-expanded="mobileOpen" aria-controls="primary-navigation" @click="toggleMenu">
          <Icon name="panel-left-open" :size="18" />
        </button>
        <div class="breadcrumb">
          <span v-if="!narrow && locationGroup" class="ancestor">{{ locationGroup.title }}<Icon name="chevron-right" :size="14" /></span>
          <el-dropdown v-if="locationGroup?.items.length > 1" trigger="click" placement="bottom-start" :max-height="320" @command="onSelect">
            <button class="sibling-trigger" type="button">
              <span class="header-brand">{{ locationTitle }}</span>
              <Icon name="chevron-down" :size="13" />
            </button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item v-for="item in locationGroup.items" :key="item.key" :command="item.key" :disabled="item.key === active">
                  <Icon :name="item.icon" :size="16" />{{ item.title }}
                  <Icon v-if="item.key === active" class="sibling-current" name="circle-check" :size="14" />
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
          <span v-else class="header-brand">{{ locationTitle }}</span>
        </div>
        <span class="connection-status" role="status" :class="{ online: wsOnline }" :aria-label="connectionLabel" :title="connectionLabel">
          <i aria-hidden="true" /><span v-if="!narrow">{{ wsOnline ? t('实时连接正常') : t('重新连接中') }}</span>
        </span>
        <div class="header-actions">
          <AppearanceControls />
          <el-dropdown trigger="click" @command="onCommand">
            <button type="button" class="account-control" :aria-label="t('账户菜单')">
              <Transition name="refresh" mode="out-in">
                <Icon v-if="refreshIcon" :key="refreshIcon" :name="refreshIcon" :class="['refresh-state', refreshIcon]" :size="21" />
                <img v-else-if="auth.user?.mcName" :src="`https://mc-heads.net/avatar/${encodeURIComponent(auth.user.mcName)}/24`" alt="" class="user-avatar" />
                <Icon v-else name="circle-user-round" :size="21" />
              </Transition>
              <span class="user-name">{{ auth.user?.username }}</span><Icon name="chevron-down" :size="12" />
            </button>
            <template #dropdown><el-dropdown-menu class="account-menu">
              <div class="account-summary"><strong>{{ auth.user?.username }}</strong><span>{{ auth.user?.roleName }}</span></div>
              <el-dropdown-item command="profile"><Icon name="user-cog" :size="16" />{{ t('个人设置') }}</el-dropdown-item>
              <el-dropdown-item command="refresh" :disabled="menuLoading"><Icon name="refresh-cw" :size="16" />{{ t('刷新菜单') }}</el-dropdown-item>
              <el-dropdown-item command="logout" divided><Icon name="log-out" :size="16" />{{ t('退出登录') }}</el-dropdown-item>
            </el-dropdown-menu></template>
          </el-dropdown>
        </div>
      </header>
      <main id="main-content" ref="main" class="app-main" tabindex="-1">
        <router-view v-slot="{ Component, route: current }">
          <Transition name="route" mode="out-in"><component :is="Component" :key="current.name === 'panel' ? current.path : current.fullPath" /></Transition>
        </router-view>
      </main>
    </div>
  </div>
</template>

<style scoped>
.app-shell { --sidebar-width: 248px; display: grid; grid-template-columns: var(--sidebar-width) minmax(0, 1fr); height: 100dvh; min-height: 0; transition: grid-template-columns var(--motion-standard) var(--motion-spring-soft); }
.app-shell.navigation-collapsed { --sidebar-width: 64px; }
.app-sidebar { display: flex; flex-direction: column; min-height: 0; min-width: 0; background: var(--lc-sidebar); border-right: 1px solid var(--lc-line); overflow: hidden; }
.sidebar-heading { display: flex; flex: none; align-items: center; justify-content: space-between; gap: 6px; min-height: 80px; padding: 0 14px; }
.brand { display: flex; align-items: center; gap: 8px; min-width: 0; height: 36px; padding: 0 5px; border: 0; border-radius: var(--lc-radius-control); background: none; text-align: left; cursor: pointer; color: var(--lc-text); }
.brand:hover { background: var(--el-fill-color); }
.brand-logo { width: 36px; height: 36px; flex: none; object-fit: contain; }
.brand-name, .header-brand { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-weight: 650; font-size: 16px; }
.brand-name { font-size:19px; line-height:1.1; }
.fold-icon path { transform-origin: 15.5px 12px; transition: transform var(--motion-standard) var(--motion-spring-soft); }
.navigation-collapsed .fold-icon path:first-of-type { transform: translateX(-3px); }
.navigation-collapsed .fold-icon path:last-of-type { transform: translateX(-1px) rotate(180deg); }
.navigation-search { display: flex; align-items: center; gap: 8px; height: 38px; flex: none; margin: 0 16px 18px; padding: 0 9px; border: 1px solid var(--lc-line); border-radius: var(--lc-radius-control); color: var(--lc-text-soft); background: var(--lc-bg); transition: border-color var(--motion-fast), box-shadow var(--motion-fast), margin-inline var(--motion-standard) var(--motion-spring); }
.navigation-search:focus-within { border-color: var(--lc-focus-ink); box-shadow: var(--lc-focus-halo); margin-inline: 10px; }
.navigation-search > .lc-icon { transition: transform var(--motion-standard) var(--motion-spring), color var(--motion-fast); }
.navigation-search:focus-within > .lc-icon { color: var(--lc-accent); transform: rotate(-15deg) scale(1.08); }
.navigation-search input { min-width: 0; width: 100%; border: 0; outline: none; background: transparent; color: var(--lc-text); font-size: 12px; }
.navigation-search input::placeholder { color: var(--lc-text-soft); }
.navigation-search button { flex: none; display: grid; place-items: center; width: 26px; height: 26px; padding: 0; border: 0; border-radius: 50%; color: inherit; background: none; cursor: pointer; }
.navigation-search button:hover { background: var(--lc-selected-bg); color: var(--lc-accent); }
.search-key-enter-active,.search-key-leave-active { transition: transform var(--motion-fast) var(--motion-out), opacity var(--motion-fast); }
.search-key-enter-from { opacity: 0; transform: scale(.72) rotate(-10deg); }
.search-key-leave-to { opacity: 0; transform: scale(.85) translateX(6px); }
.search-count { font-size: 11px; font-variant-numeric: tabular-nums; white-space: nowrap; }
.search-count:empty, .search-caption { position: absolute; clip-path: inset(50%); width: 1px; height: 1px; overflow: hidden; }
.navigation { position:relative; flex: 1; min-height: 0; padding: 0 14px 20px; overflow-y: auto; overflow-x: hidden; scrollbar-width: thin; overscroll-behavior: contain; }
.navigation-group + .navigation-group { margin-top: 10px; }
.group-toggle { display: flex; align-items: center; justify-content: space-between; gap: 9px; width: 100%; min-height: 36px; padding: 0 9px; border: 0; border-radius: var(--lc-radius-control); color: var(--lc-text-soft); background: none; cursor: pointer; font-size: 12px; font-weight: 550; text-align: left; transition: color var(--motion-fast), transform var(--motion-standard) var(--motion-spring); }
.group-toggle:disabled { cursor: default; }
.group-toggle:enabled:hover { color: var(--lc-text); }
.group-toggle:enabled:active { transform: scale(.98, .94); transition: transform var(--motion-press); }
.group-toggle .lc-icon { transition: transform var(--motion-standard) var(--motion-spring); }
.group-toggle .closed { transform: rotate(-90deg); }
.navigation-fold { display: grid; grid-template-rows: 0fr; opacity: 0; transition: grid-template-rows var(--motion-standard) var(--motion-spring-soft), opacity var(--motion-fast); }
.navigation-fold.is-open { grid-template-rows: 1fr; opacity: 1; }
.navigation-items { display: grid; gap: 2px; list-style: none; min-height: 0; overflow: hidden; padding: 0; margin: 0; }
.navigation-link { position: relative; display: flex; align-items: center; gap: 9px; min-width: 0; min-height: 39px; padding: 8px 10px 8px 13px; border-radius: var(--lc-radius-control); color: var(--el-text-color-regular); text-decoration: none; font-size: 14px; line-height: 1.45; transition: color var(--motion-fast), background-color var(--motion-fast), transform var(--motion-standard) var(--motion-spring); }
.navigation-link .lc-icon { color: var(--lc-text-soft); transition: transform var(--motion-standard) var(--motion-spring), color var(--motion-fast); }
.navigation-link:hover .lc-icon { transform: scale(1.09); color: var(--lc-accent); }
.navigation-link > span { min-width: 0; overflow-wrap: anywhere; }
.navigation-link:hover { color: var(--lc-text); background: var(--el-fill-color); }
.navigation-link[aria-current="page"] { color: var(--lc-text); background: var(--lc-selected-bg); box-shadow: var(--lc-selection-shadow); font-weight: 600; }
.navigation-link[aria-current="page"]::before { content: ""; position: absolute; inset-inline-start: 3px; top: 50%; width: 3px; height: 16px; border-radius: 2px; background: var(--lc-focus-ink); translate: 0 -50%; animation: lc-nav-marker-in var(--motion-standard) var(--motion-spring) backwards; }
@keyframes lc-nav-marker-in {
  from { opacity: .4; transform: translateY(var(--indicator-offset, 0px)) scaleY(.58); }
  45% { transform: translateY(calc(var(--indicator-offset, 0px) * .12)) scaleY(1.44); }
  to { opacity: 1; transform: none; }
}
.navigation-link.is-match { color: var(--lc-accent); background: var(--lc-selected-bg); box-shadow: inset 0 0 0 1px var(--lc-focus-ink); }
.navigation-link.is-match .lc-icon { color: inherit; }
.navigation-link kbd { margin-left: auto; color: var(--lc-accent); font-size: 16px; line-height: 1; }
.navigation-link[aria-current="page"] .lc-icon { color: var(--lc-text); animation: lc-selection-in var(--motion-standard) var(--motion-spring) backwards; }
.navigation-link:active { transform: scale(.97, .92); transition: transform var(--motion-press); }
.navigation-link:focus-visible, .group-toggle:focus-visible { outline-offset: -2px; }
.group-divider { display: block; height: 1px; margin: 0 9px 10px; background: var(--lc-line); }
.navigation-empty { padding: 12px 10px; color: var(--lc-text-soft); font-size: 12px; }
.navigation-error { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; margin: 16px 6px 0; color: var(--el-color-warning); font-size: 12px; }
.navigation-error button { display: inline-flex; align-items: center; gap: 4px; padding: 0; border: 0; background: none; color: var(--lc-accent); cursor: pointer; font-size: 12px; }
.account-control { border: 0; border-radius: var(--lc-radius-control); color: var(--el-text-color-regular); background: transparent; cursor: pointer; transition: background-color var(--motion-fast), color var(--motion-fast), transform var(--motion-standard) var(--motion-spring); }
.account-control:hover { color: var(--lc-text); background: var(--el-fill-color); }
.account-control:active { transform: scale(.93); transition: transform var(--motion-press); }
.refresh-state.refresh-cw { color: var(--lc-accent); animation: refreshing .95s linear infinite; }
.refresh-state.circle-check { color: var(--el-color-success); }
.refresh-state.circle-alert { color: var(--el-color-warning); }
.refresh-enter-active, .refresh-leave-active { transition: scale var(--motion-fast) var(--motion-spring), opacity var(--motion-fast); }
.refresh-enter-from, .refresh-leave-to { scale: .7; opacity: 0; }
@keyframes refreshing { to { rotate: 360deg; } }
.navigation-collapsed .sidebar-heading { justify-content: center; padding: 0; }
.navigation-collapsed .navigation { padding: 5px 9px; }
.navigation-collapsed .navigation-link { justify-content: center; padding: 9px; min-height: 36px; }
.app-body { display: flex; flex-direction: column; min-width: 0; min-height: 0; }
.app-header { min-height:var(--lc-header-height); flex:none; display:flex; align-items:center; gap:12px; padding:env(safe-area-inset-top, 0px) var(--lc-page-gutter) 0; border-bottom:1px solid var(--lc-line); background:var(--lc-surface); }
.header-actions { margin-left: auto; display: flex; align-items: center; gap: 4px; flex: none; }
.connection-status { display: inline-flex; align-items: center; gap: 7px; color: var(--el-color-warning); font-size: 12px; white-space: nowrap; }
.connection-status.online { color: var(--el-color-success); }
.account-control { display: flex; align-items: center; gap: 7px; height: 34px; max-width: 180px; padding: 0 7px; }
.user-name { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-size: 12px; font-weight: 500; }
.user-avatar { width: 24px; height: 24px; object-fit: contain; border-radius: 4px; image-rendering: pixelated; }
.account-summary { display: flex; flex-direction: column; gap: 2px; padding: 7px 14px 10px; margin-bottom: 4px; border-bottom: 1px solid var(--lc-line); max-width: 240px; overflow-wrap: anywhere; }
.account-summary strong { font-size: 13px; font-weight: 600; }
.account-summary span { color: var(--lc-text-soft); font-size: 11px; }
.app-main { flex:1; min-width:0; min-height:0; overflow:auto; overscroll-behavior:contain; background:var(--lc-bg); scrollbar-gutter:stable; }
.app-main:focus { outline: none; }
.mobile-backdrop { position: fixed; inset: 0; z-index: 29; border: 0; background: #10111266; }
.backdrop-enter-active, .backdrop-leave-active { transition: opacity var(--motion-fast) ease; }
.backdrop-enter-from, .backdrop-leave-to { opacity: 0; }
.navigation-search kbd { white-space:nowrap;  font-family:inherit; font-size:11px; padding:1px 5px; border:1px solid var(--lc-line); border-radius:5px; }
.group-toggle span { flex:1; font-size:13px; }
.navigation-group:not(.overview-group) { padding-top:8px; border-top:1px solid var(--lc-line); }
.app-shell:not(.navigation-collapsed) .navigation-group:not(.overview-group) .navigation-link { padding-left:28px; }
.navigation-link[aria-current="page"],.navigation-link[aria-current="page"] .lc-icon { color:var(--lc-accent); }
.breadcrumb,.ancestor,.sidebar-foot { display:flex; align-items:center; gap:10px; min-width:0; }
.breadcrumb { flex:1; }
.breadcrumb :deep(.el-dropdown) { min-width: 0; max-width: 100%; }
.sibling-trigger { display: flex; align-items: center; gap: 5px; min-width: 0; max-width: 100%; min-height: 34px; padding: 0 6px; border: none; border-radius: var(--lc-radius-control); cursor: pointer; color: var(--lc-text); background: transparent; }
.sibling-trigger:hover, .sibling-trigger[aria-expanded="true"] { background: var(--lc-selected-bg); }
.sibling-trigger .lc-icon { color: var(--lc-text-soft); transition: transform var(--motion-standard) var(--motion-spring); }
.sibling-trigger[aria-expanded="true"] .lc-icon { transform: rotate(-180deg); }
.sibling-current { color: var(--lc-accent); margin-left: auto; }
.ancestor { color:var(--lc-text-soft); font-size:14px; }
.sidebar-foot { flex:none; margin:0 18px; padding:18px 7px; border-top:1px solid var(--lc-line); color:var(--lc-text-soft); font-size:14px; font-weight:600; }
.sidebar-foot .lc-icon { color:var(--lc-accent); }
.connection-status { padding-right:14px; margin-right:2px; border-right:1px solid var(--lc-line); }
.connection-status i { position: relative; width:7px; height:7px; background:currentColor; border-radius:50%; box-shadow:0 0 0 4px color-mix(in srgb,currentColor 11%,transparent); }
.connection-status i::after { content: ""; position: absolute; inset: 0; border-radius: inherit; border: 1px solid; opacity: 0; animation: searching-connection 1.7s ease-out infinite; }
.connection-status.online i::after { animation: connected .72s ease-out; }
@keyframes searching-connection { from { opacity: .7; } to { opacity: 0; scale: 2.2; } }
@keyframes connected { from { opacity: .75; } to { opacity: 0; scale: 3; } }
.search-group-enter-active,.search-group-leave-active,.search-group-move { transition:transform var(--motion-standard) var(--motion-spring-soft), opacity var(--motion-fast); }
.search-group-leave-active { position:absolute; pointer-events:none; }
.search-group-enter-from,.search-group-leave-to { opacity:0; transform:translateX(-8px); }
@media (max-width: 899px) {
  .connection-status { border:0; padding:0 5px; }
  .navigation-search kbd { display:none; }
  .app-shell { display: block; }
  .app-body { height: 100%; }
  .app-sidebar { position:fixed; z-index:30; inset:0 auto 0 0; width:268px; max-width:calc(100vw - 48px); padding-top:env(safe-area-inset-top, 0px); padding-bottom:env(safe-area-inset-bottom, 0px); border-radius:0 var(--lc-radius-shell) var(--lc-radius-shell) 0; transform:translateX(-100%); transition:transform var(--motion-standard) var(--motion-spring-soft); }
  .app-sidebar.mobile-open { transform: translateX(var(--drag-offset, 0)); box-shadow: var(--lc-overlay-shadow); touch-action: pan-y pinch-zoom; }
  .app-sidebar.mobile-open.dragging { transition: none; }
  .navigation-search { height: 44px; }
  .navigation-search input { font-size: 16px; }
  .navigation-search button { width: 36px; height: 36px; }
  .sibling-trigger { min-height: 42px; }
  .app-header { padding-inline:8px; gap:6px; }
  .header-brand { flex: 1; }
  .header-actions { gap: 0; }
  .user-name, .account-control > .lc-icon:last-child { display: none; }
  .account-control { width: 42px; height: 42px; padding: 0; justify-content: center; }
  .navigation-link { min-height: 44px; }
  .group-toggle { min-height:44px; }
}
</style>
