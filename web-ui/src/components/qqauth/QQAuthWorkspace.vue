<script setup>
import { computed, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { Ellipsis } from 'lucide-vue-next'
import { api } from '../../api'
import { t } from '../../i18n'
import { useAuth } from '../../stores/auth'
import { formatDateTime, formatDuration } from '../../utils/format'
import { useAutoRefresh } from '../../utils/autoRefresh'
import { latestRequest, panelText, requireSuccess } from '../../utils/panel'
import ActionRunner from '../panel/ActionRunner.vue'
import QQAuthConfig from './QQAuthConfig.vue'
import WorkspaceTabs from '../panel/WorkspaceTabs.vue'

const props = defineProps({ panel: { type: Object, required: true } })
const auth = useAuth()
const runner = ref(null)
const searchInput = ref('')
const stats = ref([])
const statsError = ref('')
const state = reactive({ items: [], total: 0, page: 1, size: 20, q: '', loading: false, loaded: false, error: '' })
const history = reactive({ name: '', items: [], total: 0, limit: 20, available: true, loading: false, error: '' })
const beginAccounts = latestRequest()
const beginStats = latestRequest()
const beginHistory = latestRequest()
const canManage = computed(() => auth.can('qqauth.manage'))
const table = computed(() => props.panel.sections?.find(section => section.type === 'table' && section.endpoint === 'accounts'))
const actions = computed(() => Object.fromEntries((table.value?.rowActions || []).map(action => [action.id, action])))
const configuration = computed(() => props.panel.sections?.find(section => section.type === 'text'))
const moduleReady = computed(() => !state.error && state.loaded)
const tab = ref('accounts')
const configVisited = ref(false)
const tabs = computed(() => [
  { id: 'accounts', label: '认证账号', icon: 'users', panelId: 'qqauth-accounts' },
  ...(canManage.value ? [{ id: 'config', label: '认证设置', icon: 'sliders-horizontal', panelId: 'qqauth-config' }] : [])
])
watch(tab, value => { if (value === 'config') configVisited.value = true })

async function loadStats() {
  const current = beginStats()
  try {
    const result = requireSuccess(await api.get('/api/ext/qqauth/stats'))
    if (!current()) return
    if (!Array.isArray(result)) throw new Error(t('认证状态格式无效'))
    stats.value = result
    statsError.value = ''
  } catch (cause) {
    if (!current()) return
    stats.value = []
    statsError.value = cause.message || t('读取认证状态失败')
  }
}

async function loadAccounts() {
  const current = beginAccounts()
  state.loading = true
  try {
    const result = requireSuccess(await api.get('/api/ext/qqauth/accounts', {
      q: state.q, page: state.page, size: state.size
    }))
    if (!current()) return
    if (!Array.isArray(result?.items) || !Number.isFinite(Number(result.total))) {
      throw new Error(t('账号列表格式无效'))
    }
    state.items = result.items
    state.total = Number(result.total)
    state.loaded = true
    state.error = ''
    if (history.name && !state.items.some(account => account.name === history.name)) closeHistory()
  } catch (cause) {
    if (!current()) return
    state.items = []
    state.total = 0
    state.error = cause.message || t('读取认证账号失败')
  } finally {
    if (current()) state.loading = false
  }
}

function refresh() {
  return Promise.all([loadStats(), loadAccounts(), ...(history.name ? [loadHistory()] : [])])
}

function search() {
  state.q = searchInput.value.trim()
  state.page = 1
  loadAccounts()
}

function signedIn(account) {
  return account.authenticated && !account.frozen && !account.recoveryPending && !account.locked && !account.banned
}

function punishmentRemaining(expiresAt) {
  return Number(expiresAt) > 0 ? formatDuration(Math.max(0, Number(expiresAt) - Date.now())) : t('永久')
}

async function loadHistory(name = history.name) {
  if (!name) return
  const current = beginHistory()
  Object.assign(history, { name, items: [], total: 0, available: true, loading: true, error: '' })
  try {
    const result = requireSuccess(await api.get(`/api/ext/qqauth/accounts/${encodeURIComponent(name)}/punishments`))
    if (!current()) return
    if (!Array.isArray(result?.items) || typeof result.available !== 'boolean' || !Number.isFinite(Number(result.total))) {
      throw new Error(t('处罚记录格式无效'))
    }
    Object.assign(history, { items: result.items, total: Number(result.total), limit: result.limit || 20, available: result.available })
  } catch (cause) {
    if (current()) history.error = cause.message || t('读取处罚记录失败')
  } finally {
    if (current()) history.loading = false
  }
}

function closeHistory() {
  beginHistory()
  Object.assign(history, { name: '', items: [], total: 0, available: true, loading: false, error: '' })
}

function toggleHistory(account) {
  return history.name === account.name ? closeHistory() : loadHistory(account.name)
}

function punishmentType(type) {
  return t(({ BAN: '封禁', IPBAN: 'IP 封禁', MUTE: '禁言', WARN: '警告', KICK: '踢出' })[type] || type)
}

function punishmentStatus(status) {
  return t(({ active: '生效中', expired: '已过期', revoked: '已撤销', executed: '已执行', inactive: '已失效' })[status] || '状态暂不可用')
}

function runAction(id, row) {
  if (!canManage.value || state.error) return
  const action = actions.value[id]
  if (action) runner.value?.run(action, row)
}

function actionDone() {
  if (state.items.length === 1 && state.page > 1) state.page--
  window.dispatchEvent(new CustomEvent('lc:panel-changed', { detail: { namespace: 'qqauth' } }))
}

useAutoRefresh(() => { if (!state.loading && !runner.value?.busy) return refresh() }, {
  seconds: () => 10, namespace: 'qqauth', active: () => tab.value === 'accounts' && !runner.value?.busy, immediate: true
})
onBeforeUnmount(() => { beginAccounts(); beginStats(); beginHistory() })
</script>

<template>
  <div class="qq-workspace">
    <header class="page-header">
      <h1 class="page-title">{{ t(panel.title || 'QQ验证与账号认证') }}</h1>
      <el-button v-if="tab === 'accounts'" :loading="state.loading" :disabled="runner?.busy" :title="t('刷新列表')" :aria-label="t('刷新列表')" @click="refresh"><Icon name="refresh-cw" :size="15" /></el-button>
    </header>

    <div class="qq-status" role="status">
      <span class="state-dot" :class="{ ready: moduleReady, problem: !!state.error }" />
      <strong>{{ statsError ? t('状态暂不可用') : stats[0] ? t(stats[0].value) : t('读取中…') }}</strong>
      <span class="status-divider" />
      <span class="status-label">{{ t('共 {count} 个账号', { count: stats[1]?.value ?? '—' }) }}</span>
    </div>

    <WorkspaceTabs v-model="tab" :items="tabs" label="认证管理分区" id="qqauth" />
    <section v-show="tab === 'accounts'" id="qqauth-accounts" class="account-section" role="tabpanel" aria-labelledby="qqauth-tab-accounts">
      <div class="section-heading">
        <form class="search-tools" @submit.prevent="search">
          <el-input v-model="searchInput" clearable :placeholder="t('搜索玩家名称')" :aria-label="t('搜索玩家名称')" @clear="search">
            <template #prefix><Icon name="search" :size="15" /></template>
          </el-input>
          <el-button native-type="submit" :title="t('搜索')" :aria-label="t('搜索')"><Icon name="arrow-right" :size="15" /></el-button>
        </form>
        <span v-if="state.loaded && state.q" class="count">{{ t('共 {count} 个账号', { count: state.total }) }}</span>
      </div>

      <p v-if="state.error" class="qq-error" role="alert">{{ state.error }} <el-button link type="primary" @click="refresh">{{ t('重试') }}</el-button></p>
      <div v-else class="account-list" v-loading="state.loading">
        <div v-if="state.items.length" class="list-header" :class="{ readonly: !canManage }" aria-hidden="true">
          <span>{{ t('玩家') }}</span><span>{{ t('账号状态') }}</span><span>{{ t('注册时间') }}</span><span v-if="canManage">{{ t('管理操作') }}</span>
        </div>
        <template v-for="(account, index) in state.items" :key="account.uuid">
        <div class="account-row" :class="{ readonly: !canManage, expanded: history.name === account.name }">
          <div class="identity">
            <strong>{{ account.name }}</strong>
            <button class="history-toggle" type="button" :aria-expanded="history.name === account.name"
              :aria-controls="`qqauth-history-${index}`" @click="toggleHistory(account)"><Icon name="scroll-text" :size="14" /><span>{{ t('处罚记录') }}</span></button>
          </div>
          <div class="account-state">
            <span class="state-label">{{ t('账号状态') }}</span>
            <div class="badges">
              <span v-if="account.recoveryPending" class="badge recovering">{{ t('等待恢复验证') }}</span>
              <span v-else-if="account.frozen" class="badge frozen">{{ t('已冻结') }}</span>
              <span v-if="account.banned" class="badge frozen">{{ t('已封禁') }}</span>
              <span v-else-if="account.banStatusKnown !== true" class="badge offline">{{ t('封禁状态暂不可用') }}</span>
              <span v-if="account.muted" class="badge muted">{{ t('已禁言') }}</span>
              <span v-else-if="account.muteStatusKnown !== true" class="badge offline">{{ t('禁言状态暂不可用') }}</span>
              <span v-if="account.locked" class="badge locked">{{ t('管理员锁定') }}</span>
              <span v-if="!account.frozen && !account.recoveryPending && !account.locked && !account.banned && account.banStatusKnown === true" class="badge normal">{{ t('可登录') }}</span>
              <span class="badge" :class="signedIn(account) ? 'online' : 'offline'">{{ t(signedIn(account) ? '已登录' : '未登录') }}</span>
            </div>
            <div v-if="(account.frozen || account.recoveryPending) && Number(account.frozenAt) > 0" class="frozen-at">
              <span>{{ t('冻结时间') }}</span><time>{{ formatDateTime(account.frozenAt) }}</time>
            </div>
            <div v-if="account.banned" class="punishment-details">
              <span v-if="account.banReason" class="punishment-reason">{{ t('封禁原因') }}: {{ account.banReason }}</span>
              <span v-if="account.banOperator">{{ t('封禁操作者') }}: {{ account.banOperator }}</span>
              <span v-if="Number(account.banCreatedAt) > 0">{{ t('封禁时间') }}: {{ formatDateTime(account.banCreatedAt) }}</span>
              <span>{{ t('封禁剩余') }}: {{ punishmentRemaining(account.banExpiresAt) }}</span>
            </div>
            <div v-if="account.muted" class="punishment-details">
              <span v-if="account.muteReason" class="punishment-reason">{{ t('禁言原因') }}: {{ account.muteReason }}</span>
              <span v-if="account.muteOperator">{{ t('禁言操作者') }}: {{ account.muteOperator }}</span>
              <span v-if="Number(account.muteCreatedAt) > 0">{{ t('禁言时间') }}: {{ formatDateTime(account.muteCreatedAt) }}</span>
              <span>{{ t('禁言剩余') }}: {{ punishmentRemaining(account.muteExpiresAt) }}</span>
            </div>
          </div>
          <div class="created"><span class="state-label">{{ t('注册时间') }}</span>{{ account.createdAt ? formatDateTime(account.createdAt) : '—' }}</div>
          <div v-if="canManage" class="row-actions">
            <el-button v-if="actions[account.locked ? 'unlock' : 'lock']" size="small" @click="runAction(account.locked ? 'unlock' : 'lock', account)">{{ t(actions[account.locked ? 'unlock' : 'lock'].label) }}</el-button>
            <el-button v-if="actions.reset" size="small" @click="runAction('reset', account)">{{ t(actions.reset.label) }}</el-button>
            <el-dropdown v-if="actions.forceunbind || actions.delete" trigger="click" @command="id => runAction(id, account)">
              <el-button size="small" :title="t('更多账号操作')" :aria-label="t('更多账号操作')"><Ellipsis :size="16" /></el-button>
              <template #dropdown><el-dropdown-menu>
                <el-dropdown-item v-if="actions.forceunbind" command="forceunbind">{{ t(actions.forceunbind.label) }}</el-dropdown-item>
                <el-dropdown-item v-if="actions.delete" command="delete" class="danger-item">{{ t(actions.delete.label) }}</el-dropdown-item>
              </el-dropdown-menu></template>
            </el-dropdown>
          </div>
        </div>
        <section v-if="history.name === account.name" :id="`qqauth-history-${index}`" class="punishment-history"
          :aria-label="t('{name} 的近期处罚', { name: account.name })" :aria-busy="history.loading">
          <header class="history-heading">
            <div><h3>{{ t('{name} 的近期处罚', { name: account.name }) }}</h3><span v-if="!history.loading && !history.error && history.available">{{ t('最近 {count} 条，共 {total} 条', { count: history.items.length, total: history.total }) }}</span></div>
            <div class="history-tools">
              <el-button :loading="history.loading" :aria-label="t('刷新处罚记录')" :title="t('刷新处罚记录')" @click="loadHistory()"><Icon name="refresh-cw" :size="15" /></el-button>
              <el-button :aria-label="t('关闭处罚记录')" :title="t('关闭处罚记录')" @click="closeHistory"><Icon name="x" :size="15" /></el-button>
            </div>
          </header>
          <p v-if="history.loading" class="history-message" role="status">{{ t('读取中…') }}</p>
          <p v-else-if="history.error" class="history-message error" role="alert">{{ history.error }} <el-button link type="primary" @click="loadHistory()">{{ t('重试') }}</el-button></p>
          <p v-else-if="!history.available" class="history-message" role="status">{{ t('处罚记录暂不可用') }}</p>
          <p v-else-if="!history.items.length" class="history-message">{{ t('暂无处罚记录') }}</p>
          <ol v-else class="punishment-records">
            <li v-for="record in history.items" :key="record.id" class="punishment-record">
              <div class="record-heading">
                <strong>{{ punishmentType(record.type) }} <span class="record-id">#{{ record.id }}</span></strong>
                <span class="badge" :class="record.status === 'active' ? record.type === 'MUTE' || record.type === 'WARN' ? 'muted' : 'frozen' : 'offline'">{{ punishmentStatus(record.status) }}</span>
              </div>
              <p v-if="record.reason" class="punishment-reason">{{ record.reason }}</p>
              <dl class="record-facts">
                <div><dt>{{ t('操作者') }}</dt><dd>{{ record.operator || '—' }}</dd></div>
                <div><dt>{{ t('时间') }}</dt><dd>{{ formatDateTime(record.createdAt) }}</dd></div>
                <div v-if="record.type !== 'KICK'"><dt>{{ t('到期') }}</dt><dd>{{ Number(record.expiresAt) > 0 ? formatDateTime(record.expiresAt) : t('永久') }}</dd></div>
                <div v-if="record.revokedBy"><dt>{{ t('撤销者') }}</dt><dd>{{ record.revokedBy }}</dd></div>
              </dl>
            </li>
          </ol>
        </section>
        </template>
        <el-empty v-if="!state.loading && !state.items.length" :description="t(state.q ? '没有匹配的认证账号' : '尚无游戏认证账号')" :image-size="72" />
      </div>
      <el-pagination v-if="!state.error && state.total > state.size" v-model:current-page="state.page" class="qq-pager" :page-size="state.size" :total="state.total" :pager-count="5" layout="prev, pager, next" @current-change="loadAccounts" />
    </section>

    <section v-if="canManage" v-show="tab === 'config'" id="qqauth-config" role="tabpanel" aria-labelledby="qqauth-tab-config">
      <QQAuthConfig v-if="configVisited" />
      <details v-if="configuration" class="configuration-note">
        <summary>{{ t(configuration.title || '配置与迁移') }}</summary>
        <p>{{ panelText(configuration.markdown, configuration.markdownKey) }}</p>
      </details>
    </section>
    <ActionRunner ref="runner" namespace="qqauth" :columns="table?.columns || []" @done="actionDone" />
  </div>
</template>

<style scoped>
.qq-workspace { max-width: 1200px; min-width: 0; color: var(--lc-text); }
.qq-status { display: flex; align-items: center; gap: 9px; flex-wrap: wrap; min-height: 46px; padding: 11px 0; border-top: 1px solid var(--el-border-color); border-bottom: 1px solid var(--el-border-color); font-size: 12px; }
.state-dot { width: 7px; height: 7px; border-radius: 50%; background: var(--lc-text-soft); flex: none; }
.state-dot.ready { background: var(--el-color-success); }.state-dot.problem { background: var(--el-color-danger); }
.status-label, .count { color: var(--lc-text-soft); }.qq-status strong { font-weight: 650; }
.status-divider { height: 14px; width: 1px; background: var(--el-border-color); margin: 0 8px; }
.account-section { margin-top:0; container-type: inline-size; }
.section-heading { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 14px; }
.count { font-size: 12px; }
.search-tools { display: flex; gap: 8px; align-items: center; width: min(420px, 100%); }
.search-tools :deep(.el-input) { min-width: 0; }
.qq-error { margin: 14px 0; padding: 14px; border-left: 3px solid var(--el-color-danger); color: var(--el-color-danger); background: var(--el-color-danger-light-9); font-size: 12px; line-height: 1.6; }
.account-list { min-height: 170px; border-top: 1px solid var(--el-border-color); }
.list-header, .account-row { display: grid; grid-template-columns: minmax(130px, 1fr) minmax(220px, 1.35fr) minmax(125px, .8fr) minmax(195px, auto); align-items: center; column-gap: 18px; }
.list-header.readonly, .account-row.readonly { grid-template-columns: minmax(130px, 1fr) minmax(220px, 1.35fr) minmax(125px, .8fr); }
.list-header { padding: 11px 12px; color: var(--lc-text-soft); font-size: 11px; border-bottom: 1px solid var(--el-border-color-light); }
.account-row { padding: 14px 12px; border-bottom: 1px solid var(--el-border-color-light); min-width: 0; background: var(--lc-surface); }
.account-row:hover { background: var(--el-fill-color-light); }
.identity { min-width: 0; display: flex; flex-direction: column; gap: 3px; }
.identity strong { font-size: 13px; font-weight: 650; line-height: 1.3; overflow: hidden; text-overflow: ellipsis; }
.history-toggle { display: inline-flex; align-items: center; align-self: flex-start; gap: 5px; max-width: 100%; min-height: 28px; padding: 2px 0; border: 0; background: transparent; color: var(--el-color-primary); font: inherit; font-size: 11px; text-align: left; cursor: pointer; }
.history-toggle :deep(svg) { flex: none; }.history-toggle span { overflow-wrap: anywhere; }.history-toggle:hover { text-decoration: underline; }.history-toggle:focus-visible { outline: 2px solid var(--lc-focus-ink); outline-offset: 3px; }
.account-state { min-width: 0; }
.badges { display: flex; gap: 5px; flex-wrap: wrap; }.badge { display: inline-flex; align-items: center; padding: 3px 7px; border-radius: 4px; white-space: nowrap; font-size: 11px; }
.badge.normal, .badge.online { color: var(--el-color-success); background: var(--el-color-success-light-9); }
.badge.locked, .badge.recovering, .badge.muted { color: var(--el-color-warning); background: var(--el-color-warning-light-9); }.badge.offline { color: var(--lc-text-soft); background: var(--el-fill-color); }
.badge.frozen { color: var(--el-color-danger); background: var(--el-color-danger-light-9); }
.frozen-at { display: flex; flex-wrap: wrap; gap: 3px 6px; margin-top: 6px; color: var(--lc-text-soft); font-size: 11px; }
.punishment-details { display: flex; flex-direction: column; gap: 3px; margin-top: 6px; color: var(--lc-text-soft); font-size: 11px; line-height: 1.5; overflow-wrap: anywhere; }
.punishment-reason { overflow-wrap: anywhere; white-space: pre-wrap; }
.account-row.expanded { border-bottom-color: transparent; }
.punishment-history { min-width: 0; padding: 6px 12px 16px; border-bottom: 1px solid var(--el-border-color); }
.history-heading { display: flex; align-items: flex-start; justify-content: space-between; gap: 12px; padding: 10px 0; border-top: 1px solid var(--el-border-color-light); }
.history-heading > div:first-child { min-width: 0; }.history-heading h3 { margin: 0 0 4px; font-size: 13px; font-weight: 600; overflow-wrap: anywhere; }.history-heading span { color: var(--lc-text-soft); font-size: 11px; }
.history-tools { display: flex; gap: 5px; flex: none; }.history-tools :deep(.el-button) { width: 32px; height: 32px; padding: 0; margin: 0; }
.history-message { margin: 8px 0 0; color: var(--lc-text-soft); font-size: 12px; line-height: 1.6; }.history-message.error { color: var(--el-color-danger); }
.punishment-records { margin: 0; padding: 0; list-style: none; }.punishment-record { min-width: 0; padding: 12px 0; border-top: 1px solid var(--el-border-color-light); font-size: 12px; }.punishment-record:last-child { padding-bottom: 0; }
.record-heading { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }.record-heading strong { font-size: 12px; font-weight: 600; }.record-id { color: var(--lc-text-soft); font-weight: 400; }.punishment-record p { margin: 8px 0; line-height: 1.6; }
.record-facts { display: flex; flex-wrap: wrap; gap: 5px 20px; margin: 8px 0 0; color: var(--lc-text-soft); font-size: 11px; line-height: 1.6; }.record-facts > div { display: flex; align-items: baseline; gap: 6px; min-width: 0; }.record-facts dt { flex: none; }.record-facts dd { margin: 0; overflow-wrap: anywhere; }
.created { color: var(--lc-text-soft); font-size: 12px; white-space: nowrap; }.state-label { display: none; }
.row-actions { display: flex; gap: 4px; justify-content: flex-end; min-width: 0; }
.row-actions :deep(.el-button + .el-button) { margin-left: 0; }.row-actions :deep(.el-button) { font-size: 12px; }
:global(.danger-item) { color: var(--el-color-danger) !important; }
.qq-pager { display: flex; justify-content: flex-end; margin-top: 15px; }
.configuration-note { margin-top: 24px; border-top: 1px solid var(--el-border-color-light); padding: 14px 0; font-size: 12px; }
.configuration-note summary { color: var(--lc-text-soft); cursor: pointer; font-weight: 600; width: fit-content; }
.configuration-note summary:focus-visible { outline: 2px solid var(--lc-focus-ink); outline-offset: 3px; }
.configuration-note p { margin: 10px 0 0; max-width: 80ch; color: var(--lc-text-soft); line-height: 1.7; }
@container (max-width: 780px) { .section-heading { align-items: flex-start; flex-wrap: wrap; }.list-header { display: none; }.account-row, .account-row.readonly { grid-template-columns: minmax(0, 1fr) minmax(0, 2fr); row-gap: 8px; padding: 12px 0; }.created { display: flex; gap: 6px; flex-wrap: wrap; white-space: normal; }.state-label { display: inline; color: var(--lc-text-soft); font-size: 11px; }.account-state .state-label { display: none; }.row-actions { flex-wrap: wrap; }.punishment-history { padding-left: 0; padding-right: 0; }.history-toggle { min-height: 44px; }.history-tools :deep(.el-button) { width: 44px; height: 44px; } }
@container (max-width: 420px) { .account-row, .account-row.readonly { grid-template-columns: minmax(0, 1fr); }.row-actions { justify-content: flex-start; }.qq-pager { justify-content: center; } }
@media (prefers-reduced-motion: reduce) { .account-row { transition: none; } }
</style>
