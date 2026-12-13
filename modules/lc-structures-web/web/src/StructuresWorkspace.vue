<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api } from './api.js'
import { t } from './i18n.js'
import { Castle, ChevronDown, RefreshCw, Globe2, Plug, Check } from 'lucide-vue-next'
import { commonFlags, families, inheritWorlds, parseConfig, sameRules, setFlags } from './structures.js'
import { restartOutcome } from './restart.js'

const environments = { NORMAL: '主世界', NETHER: '下界', THE_END: '末地' }
const status = ref(null)
const draft = ref(null)
const baseline = ref(null)
const scopes = ref([])
const scopeOpen = ref(false)
const error = ref('')
const absent = ref(false)
const loading = ref(false)
const saving = ref(false)
const confirming = ref(false)
const restarting = ref(null)
const restartNotice = ref('')
const restartTone = ref('info')
let timer, disposed = false, lastLoad = 0
const busy = computed(() => saving.value || confirming.value || !!restarting.value || status.value?.restartQueued)
const dirty = computed(() => draft.value && !sameRules(draft.value, baseline.value))
const inherited = computed(() => scopes.value.length > 0 && scopes.value.every(world => !Object.keys(draft.value?.worlds[world] || {}).length))
const selected = computed(() => draft.value ? commonFlags(draft.value, scopes.value) : {})
const saved = computed(() => baseline.value ? commonFlags(baseline.value, scopes.value) : {})
const changed = computed(() => families.filter(({ id }) => selected.value[id] !== saved.value[id]))
const changedOnly = ref(false)
const visibleFamilies = computed(() => changedOnly.value ? changed.value : families)
const active = computed(() => status.value ? commonFlags(status.value.active, scopes.value) : {})
const scopeWorlds = computed(() => {
  const worlds = new Map((status.value?.worlds || []).map(world => [world.key, world]))
  Object.keys(draft.value?.worlds || {}).forEach(key => { if (!worlds.has(key)) worlds.set(key, { key, name: key }) })
  return [...worlds.values()]
})
const scopeSummary = computed(() => {
  if (!scopes.value.length) return t('全服默认')
  const names = scopes.value.map(key => scopeWorlds.value.find(world => world.key === key)?.name || key)
  return names.length === 1 ? names[0] : t('已选 {count} 个世界：{names}', { count: names.length, names: names.join('、') })
})
const mode = value => value === null ? t('不一致') : value ? 'YUNG’s' : t('原版')

function toggleWorld(key, checked) {
  scopes.value = checked ? [...scopes.value, key] : scopes.value.filter(world => world !== key)
}

async function load(reset = false) {
  if (loading.value || saving.value || disposed) return
  loading.value = true
  try {
    const result = await api.get('/api/ext/structures/status')
    if (disposed) return
    if (result.available === false) {
      updateRestart(null)
      status.value = draft.value = baseline.value = null
      absent.value = true
      error.value = result.message || ''
      return
    }
    result.active = parseConfig(result.active)
    result.saved = parseConfig(result.saved)
    if (!Array.isArray(result.worlds) || typeof result.restartRequired !== 'boolean') throw new Error('结构状态格式无效')
    if (disposed) return
    status.value = result
    updateRestart(result)
    if (reset || !dirty.value) {
      baseline.value = structuredClone(result.saved)
      draft.value = structuredClone(result.saved)
    }
    absent.value = false
    error.value = ''
  } catch (e) {
    if (disposed) return
    if (restarting.value && e.status === 0) {
      updateRestart(null)
      return
    }
    updateRestart(null)
    absent.value = e.status === 404 || e.status === 503
    error.value = e.message
    if ([401, 403, 404, 503].includes(e.status)) status.value = draft.value = baseline.value = null
  } finally { loading.value = false; lastLoad = Date.now() }
}

function updateRestart(result) {
  const outcome = restartOutcome(restarting.value, result)
  if (outcome === 'waiting' || outcome === 'idle') return
  restarting.value = null
  restartTone.value = outcome === 'applied' ? 'success' : 'warning'
  restartNotice.value = {
    applied: '服务器已重新启动，结构设置已生效',
    'restarted-pending': '服务器已重新启动，但仍有新的设置等待重启',
    cancelled: '自动重启未执行，请检查重启脚本或从服务端面板手动重启',
    timeout: '尚未确认服务器恢复，请检查服务端面板；不会重复发送重启请求'
  }[outcome]
}

async function save() {
  if (!dirty.value || busy.value || error.value) return
  restartNotice.value = ''
  let pending = false
  saving.value = true
  try {
    const result = await api.post('/api/ext/structures/config', parseConfig(draft.value))
    const saved = parseConfig(result.saved)
    if (disposed) return
    draft.value = structuredClone(saved)
    baseline.value = structuredClone(saved)
    status.value.saved = saved
    status.value.restartRequired = result.restartRequired
    pending = result.restartRequired
    if (!pending) ElMessage.success(t('结构设置已保存'))
  } catch (e) {
    ElMessage.error(t(e.message))
    if ([401, 403, 503].includes(e.status)) { error.value = e.message; status.value = draft.value = baseline.value = null }
  }
  finally { saving.value = false }
  if (pending) await offerRestart()
}

async function offerRestart() {
  if (busy.value || disposed || !status.value?.restartRequired) return
  confirming.value = true
  try {
    if (!status.value.canRestart) {
      await ElMessageBox.alert(t('结构设置已保存，自动重启不可用。请从服务端面板完整重启后生效，服务器会继续运行。'),
        t('需要重启'), { type: 'info', confirmButtonText: t('知道了') }).catch(() => {})
      return
    }
    const confirmed = await ElMessageBox.confirm(
      t('结构设置已保存，需要完整重启服务器才能生效。重启期间在线玩家会断开连接。'),
      t('需要重启'),
      { type: 'warning', confirmButtonText: t('确认重启'), cancelButtonText: t('稍后重启'), confirmButtonType: 'danger', closeOnClickModal: false }
    ).then(() => true).catch(() => false)
    if (!confirmed || disposed) return
    const ticket = { serverStartedAt: status.value.serverStartedAt, requestedAt: Date.now() }
    try {
      const result = await api.post('/api/ext/structures/restart')
      if (disposed) return
      restarting.value = { ...ticket, serverStartedAt: result.serverStartedAt }
      status.value.restartQueued = true
      restartTone.value = 'info'
      restartNotice.value = '重启已安排，正在等待服务器重新启动；页面会自动检查恢复状态'
    } catch (e) {
      if (disposed) return
      // The request might have reached the server even when its response was lost.
      if (e.status === 0) {
        restarting.value = ticket
        restartTone.value = 'warning'
        restartNotice.value = '重启请求结果未确认，正在检查服务器状态；不会重复发送请求'
      } else ElMessage.error(t(e.message))
    }
  } finally { confirming.value = false }
}

onMounted(() => { load(); timer = setInterval(() => {
  if (restarting.value || status.value?.restartQueued || Date.now() - lastLoad >= 10000) load()
}, 2000) })
onUnmounted(() => { disposed = true; clearInterval(timer) })
</script>

<template>
  <section class="structures-workspace" v-loading="loading && !status">
    <header><Castle :size="21" aria-hidden="true"/><h1>{{ t('结构美化') }}</h1>
      <el-tag v-if="status?.restartRequired" type="warning" size="small">{{ t('等待重启') }}</el-tag>
    </header>
    <p class="section-description">{{ t('仅影响新建世界和新生成的区块。保存后重启生效。') }}</p>
    <div v-if="absent" class="unavailable" role="status">
      <Plug :size="26" aria-hidden="true"/>
      <div>
        <strong>{{ t('结构生成插件不可用') }}</strong>
        <p v-if="error && t(error) !== t('结构生成插件不可用')">{{ t(error) }}</p>
        <p>{{ t('从独立插件仓库下载 LunarCoreStructures.jar，放入 plugins 文件夹后完整重启。') }}</p>
      </div>
    </div>
    <el-alert v-if="error && !absent" :closable="false" type="error" :title="t(error)" />
    <el-alert v-if="restartNotice" :closable="false" :type="restartTone" :title="t(restartNotice)" />
    <template v-if="draft">
      <div class="structure-toolbar">
        <button type="button" class="scope-toggle" :aria-expanded="scopeOpen" aria-controls="structure-scope-list" @click="scopeOpen = !scopeOpen">
          <Globe2 :size="17" aria-hidden="true"/>
          <span>{{ t('设置范围') }}</span><strong>{{ scopeSummary }}</strong>
          <ChevronDown class="scope-caret" :class="{ open: scopeOpen }" :size="16" aria-hidden="true" />
        </button>
        <el-switch v-if="scopes.length" :model-value="inherited" :disabled="busy" :active-text="t('继承全服设置')"
          :aria-label="t('继承全服设置')" @change="value => inheritWorlds(draft, scopes, value)" />
      </div>
      <div v-show="scopeOpen" id="structure-scope-list" class="scope-list" role="group" :aria-label="t('设置范围')">
        <el-checkbox :model-value="!scopes.length" :disabled="busy" @change="scopes = []">{{ t('全服默认') }}</el-checkbox>
        <div v-for="world in scopeWorlds" :key="world.key" class="scope-item">
          <el-checkbox :model-value="scopes.includes(world.key)" :disabled="busy || world.supported === false"
            @change="value => toggleWorld(world.key, value)">
            {{ world.name }}<small v-if="environments[world.environment]">{{ t(environments[world.environment]) }}</small>
          </el-checkbox>
          <el-tooltip v-if="world.supported === false" placement="top"
            :content="t('{world} 不是原生噪声世界，结构设置不生效，继续使用原有生成方式。', { world: world.name })">
            <button type="button" class="scope-info" :aria-label="t('{world} 不是原生噪声世界，结构设置不生效，继续使用原有生成方式。', { world: world.name })">ⓘ</button>
          </el-tooltip>
        </div>
      </div>
      <div class="filters" role="group" :aria-label="t('生成方式')">
        <button type="button" :aria-pressed="!changedOnly" @click="changedOnly = false">{{ t('全部结构') }} <span>{{ families.length }}</span></button>
        <button type="button" :aria-pressed="changedOnly" @click="changedOnly = true">{{ t('已修改') }} <span>{{ changed.length }}</span></button>
      </div>
      <div class="structure-grid">
        <div v-for="family in visibleFamilies" :key="family.id" class="structure-option"
          :class="{ edited: selected[family.id] !== saved[family.id] }">
          <div>
            <strong>{{ t(family.label) }}</strong>
            <small>{{ t('当前：{mode}', { mode: mode(active[family.id]) }) }}</small>
            <small v-if="selected[family.id] === null">{{ t('所选世界设置不同，切换后统一') }}</small>
          </div>
          <div class="modes" role="group" :aria-label="`${t(family.label)} · ${t('本次设置')}`">
            <button v-for="flag in [false,true]" :key="String(flag)" type="button"
              :aria-pressed="selected[family.id] === flag" :disabled="busy || inherited || !!error || absent"
              @click="setFlags(draft, scopes, family.id, flag)">
              <Check v-if="selected[family.id] === flag" :size="13" aria-hidden="true"/>{{ mode(flag) }}
            </button>
          </div>
        </div>
      </div>
      <div v-if="!visibleFamilies.length" class="empty" role="status">
        <p>{{ t('此范围内没有待保存的更改。') }}</p>
        <el-button @click="changedOnly = false">{{ t('查看全部') }}</el-button>
      </div>
      <el-alert v-for="world in status.worlds.filter(w => w.error)" :key="world.key" :closable="false" type="error" :title="`${world.name}: ${t(world.error)}`" />
      <div class="structure-actions">
        <span class="muted">{{ dirty ? t('有未保存的结构设置') : t('已生成的建筑保留，关闭开关仅改变后续生成。') }}</span>
        <el-button :disabled="busy" @click="load(true)">{{ t('重新读取') }}</el-button>
        <el-button v-if="status.restartRequired" type="danger" plain :loading="!!restarting || status.restartQueued"
          :disabled="busy || dirty || !!error || absent" @click="offerRestart">{{ t(status.canRestart ? '立即重启生效' : '查看重启说明') }}</el-button>
        <el-button type="primary" :loading="saving" :disabled="busy || !dirty || !!error || absent" @click="save">{{ t('保存结构设置') }}</el-button>
      </div>
    </template>
    <el-button v-else-if="error || absent" class="retry" :loading="loading" @click="load(true)">
      <RefreshCw v-if="!loading" :size="14" aria-hidden="true"/>{{ t('重新读取') }}
    </el-button>
  </section>
</template>
