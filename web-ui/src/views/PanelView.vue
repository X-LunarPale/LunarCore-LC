<script setup>
import { computed, defineAsyncComponent, h, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { useApp } from '../stores/app'
import { useAuth } from '../stores/auth'
import { url } from '../api'
import { renderMarkdown } from '../utils/markdown'
import { panelText } from '../utils/panel'
import TableSection from '../components/panel/TableSection.vue'
import FormSection from '../components/panel/FormSection.vue'
import StatsSection from '../components/panel/StatsSection.vue'
import WorkspaceTabs from '../components/panel/WorkspaceTabs.vue'
import { t } from '../i18n'

const route = useRoute()
const app = useApp()
const auth = useAuth()
const panel = computed(() => app.findPanel(route.params.ns, route.params.id))
const panelKey = computed(() => `${route.params.ns}/${route.params.id}`)
const activeGroup = ref('')
const menuLoading = ref(false)
const menuError = ref('')
const signin = computed(() => panelKey.value === 'signin/signin')
const teleport = computed(() => panelKey.value === 'teleport/teleport')
const creator = computed(() => panelKey.value === 'creator/creator')
const report = computed(() => route.params.ns === 'report')
const overviewFirst = computed(() => signin.value || teleport.value)
const signinFormPermissions = new Map([['config', 'signin.manage'], ['rewards', 'signin.rewards']])
const sections = computed(() => (panel.value?.sections || []).filter(section => {
  // These routes require the same permission for reading and saving, including on older modules.
  return !signin.value || section.type !== 'form' || auth.can(signinFormPermissions.get(section.loadEndpoint))
}))
const stats = computed(() => sections.value.filter(section => section.type === 'stats'))
const warps = computed(() => teleport.value
  ? sections.value.find(section => section.type === 'table' && section.endpoint === 'warps')
  : undefined)
const warpPreview = computed(() => warps.value && {
  ...warps.value,
  title: '传送点',
  columns: (warps.value.columns || []).filter(column => ['name', 'location'].includes(column.key)),
  pageSize: 5,
  refreshSeconds: 30
})
const groupByType = { form: 'settings', table: 'records', text: 'help' }
function groupOf(section) {
  if (section === warps.value) return 'warps'
  if (signin.value && section.type === 'form' && section.loadEndpoint === 'rewards') return 'rewards'
  if (creator.value && section.type === 'table' && section.endpoint === 'applications?status=pending') return 'pending'
  return groupByType[section.type] || 'overview'
}

const groups = computed(() => {
  const definitions = {
    overview: { label: overviewFirst.value ? '概览' : '运行概览', icon: 'activity' },
    warps: { label: '传送点', icon: 'map-pin' },
    pending: { label: '待审核', icon: 'clipboard-check' },
    records: { label: creator.value ? '认证记录' : report.value ? '举报记录' : signin.value ? '签到记录' : '数据记录', icon: 'table-2' },
    rewards: { label: '签到奖励', icon: 'award' },
    settings: { label: creator.value ? '默认前缀' : '设置', icon: 'sliders-horizontal' },
    help: { label: '说明', icon: 'book-open' }
  }
  const order = overviewFirst.value
    ? ['overview', 'warps', 'records', 'rewards', 'settings', 'help']
    : ['pending', 'records', 'settings', 'overview', 'help']
  return order.map(id => ({
    ...definitions[id],
    id,
    panelId: `module-content-${id}`,
    sections: sections.value.filter(section => section.type !== 'stats' && groupOf(section) === id)
  })).filter(group => group.sections.length ||
    (group.id === 'overview' && overviewFirst.value && (stats.value.length || warpPreview.value)))
})
const showStats = computed(() => activeGroup.value !== 'help' || groups.value.length === 1)
watch(panelKey, () => { activeGroup.value = groups.value[0]?.id || '' }, { immediate: true })
watch(groups, available => {
  if (available.length && !available.some(group => group.id === activeGroup.value)) activeGroup.value = available[0].id
})

const loadingView = { render: () => h('div', { class: 'workspace-loading', role: 'status' }, t('正在加载模块界面…')) }
const errorView = {
  render: () => h('div', { class: 'workspace-load-error', role: 'alert' }, [
    h('p', t('模块界面加载失败，请刷新页面重试。')),
    h('button', { type: 'button', onClick: () => window.location.reload() }, t('刷新页面'))
  ])
}
const lazy = loader => defineAsyncComponent({ loader, loadingComponent: loadingView, errorComponent: errorView, delay: 120 })
const rtpSchedule = lazy(() => import('../components/teleport/TeleportRtpSchedule.vue'))
const workspaces = {
  menu: lazy(() => import('../components/menu/ServerMenu.vue')),
  maintenance: lazy(() => import('../components/maintenance/MaintenanceWorkspace.vue')),
  antixray: lazy(() => import('../components/antixray/AntixrayWorkspace.vue')),
  multiverse: lazy(() => import('../components/multiverse/MultiverseWorkspace.vue')),
  terrain: lazy(() => import('../components/terrain/TerrainWorkspace.vue')),
  ai: lazy(() => import('../components/ai/AiChatWorkspace.vue')),
  qqauth: lazy(() => import('../components/qqauth/QQAuthWorkspace.vue')),
  moderation: lazy(() => import('../components/moderation/ModerationWorkspace.vue'))
}
const workspace = computed(() => {
  const namespace = route.params.ns, id = route.params.id
  if (namespace === 'essentials' && id === 'menu') return workspaces.menu
  if (namespace === 'motd' && id === 'motd') return workspaces.maintenance
  if (namespace === 'antixray') return workspaces.antixray
  if (namespace === 'multiverse' && id === 'worlds') return workspaces.multiverse
  if (namespace === 'terrain' && id === 'tectonic') return workspaces.terrain
  if (namespace === 'chat' && id === 'ai') return workspaces.ai
  if (namespace === 'qqauth' && id === 'accounts') return workspaces.qqauth
  if (['ban', 'anticheat'].includes(namespace) || ['ban', 'anticheat'].includes(id)) return workspaces.moderation
  return null
})
const sectionKey = (section, index) => `${panelKey.value}/${section.type}/${section.endpoint || section.loadEndpoint || section.title || index}/${index}`
const spanStyle = section => ({ gridColumn: `span ${section.type === 'stats' ? Math.min(24, Math.max(1, section.span || 24)) : 24}` })
function iframeSrc(value) {
  if (!value) return ''
  if (/^https?:\/\//i.test(value)) return value
  return url(value.startsWith('/') ? value : `/ext/${route.params.ns}/${value}`)
}
async function refreshMenu() {
  if (menuLoading.value) return
  menuLoading.value = true
  menuError.value = ''
  try { await app.loadPanels() }
  catch (error) { menuError.value = error.message }
  finally { menuLoading.value = false }
}
</script>

<template>
  <div class="page module-page">
    <template v-if="panel">
      <component :is="workspace" v-if="workspace" :key="panelKey" :panel="panel" :namespace="route.params.ns" :id="route.params.id" />
      <template v-else>
        <header class="page-header">
          <h1 class="page-title"><Icon :name="panel.icon || 'box'" :size="20" />{{ t(panel.title) }}</h1>
        </header>
        <div v-if="stats.length && !overviewFirst" v-show="showStats" :class="{ 'panel-metrics-spaced': groups.length }" class="panel-sections">
          <section v-for="(section, index) in stats" :key="sectionKey(section, index)" :style="spanStyle(section)" class="panel-section">
            <StatsSection :section="section" :namespace="panel.namespace" :active="showStats" />
          </section>
        </div>
        <WorkspaceTabs v-if="groups.length > 1" v-model="activeGroup" :items="groups"
          :class="{ 'overview-tabs': overviewFirst }" label="模块内容分区" id="module-content" />
        <div v-for="group in groups" v-show="group.id === activeGroup" :id="group.panelId" :key="group.id"
          class="panel-sections lc-pane-in" :role="groups.length > 1 ? 'tabpanel' : undefined"
          :aria-labelledby="groups.length > 1 ? `module-content-tab-${group.id}` : undefined">
          <template v-if="overviewFirst && group.id === 'overview'">
            <section v-for="(section, index) in stats" :key="sectionKey(section, index)" :style="spanStyle(section)" class="panel-section">
              <StatsSection :section="section" :namespace="panel.namespace" :active="activeGroup === 'overview'" />
            </section>
            <TableSection v-if="warpPreview" :section="warpPreview" :namespace="panel.namespace" :active="activeGroup === 'overview'" preview class="panel-section overview-list" />
          </template>
          <component :is="rtpSchedule" v-if="teleport && group.id === 'settings'" :active="group.id === activeGroup" />
          <section v-for="(section, index) in group.sections" :key="sectionKey(section, index)" :style="spanStyle(section)" class="panel-section" :class="`panel-${section.type}`">
            <TableSection v-if="section.type === 'table'" :section="section" :namespace="panel.namespace" :active="group.id === activeGroup" :stacked="creator || report" :hide-title="creator || report" />
            <FormSection v-else-if="section.type === 'form'" :section="section" :namespace="panel.namespace" :active="group.id === activeGroup" :hide-title="creator" />
            <template v-else-if="section.type === 'iframe'">
              <h2 v-if="section.title" class="section-title">{{ t(section.title) }}</h2>
              <iframe v-if="group.id === activeGroup" :src="iframeSrc(section.url)" :title="t(section.title || '扩展视图')" :style="{ height: (section.height || 600) + 'px' }" class="frame" />
            </template>
            <template v-else-if="section.type === 'text'">
              <h2 v-if="section.title" class="section-title">{{ t(section.title) }}</h2>
              <div class="markdown" v-html="renderMarkdown(panelText(section.markdown, section.markdownKey))" />
            </template>
            <p v-else class="muted">{{ t('不支持的区块类型：{type}', { type: section.type }) }}</p>
          </section>
        </div>
        <el-empty v-if="!sections.length" :description="t('该面板没有内容')" />
      </template>
    </template>
    <el-result v-else icon="warning" :title="t('面板不存在')" :sub-title="t('对应模块可能已被禁用，或你没有查看该面板的权限。')">
      <template #extra><p v-if="menuError" role="alert">{{ menuError }}</p><el-button type="primary" :loading="menuLoading" @click="refreshMenu"><Icon name="refresh-cw" :size="15" />{{ t('刷新菜单') }}</el-button></template>
    </el-result>
  </div>
</template>

<style scoped>
.module-page { color:var(--lc-text); }
.panel-sections { display:grid; grid-template-columns:repeat(24,minmax(0,1fr)); gap:24px 8px; }
.panel-metrics-spaced { margin-bottom:20px; }
.panel-section { min-width:0; }
.panel-form,.panel-text,.panel-table { padding:clamp(14px,2vw,24px); background:var(--lc-surface); border:1px solid var(--lc-line); border-radius:var(--lc-radius-shell); }
.panel-table :deep(.el-table) { border-inline:0; border-radius:0; }
.panel-iframe { grid-column:1/-1; }
.panel-iframe .frame { display:block; border:0; border-radius:var(--lc-radius-shell); }
#module-content-overview :deep(.stat-label) { white-space:normal; overflow-wrap:anywhere; }
.overview-list { grid-column:1 / -1; max-width:720px; }
.section-title { margin:0 0 16px; font-size:15px; font-weight:600; }
.frame { width:100%; border:1px solid var(--el-border-color-light); border-radius:6px; background:var(--lc-surface); }
.markdown { max-width:88ch; }
:deep(.workspace-loading),:deep(.workspace-load-error) { min-height:180px; display:grid; place-content:center; justify-items:center; color:var(--lc-text-soft); font-size:13px; }
:deep(.workspace-load-error button) { border:1px solid var(--el-border-color); border-radius:5px; background:var(--lc-surface); color:var(--el-color-primary); padding:7px 12px; cursor:pointer; }
@media (max-width:760px) { .panel-sections { grid-template-columns:minmax(0,1fr); gap:20px; } .panel-section { grid-column:1/-1!important; } }
@media (max-width:600px) { .overview-tabs { flex-wrap:wrap; overflow:visible; } }
</style>
