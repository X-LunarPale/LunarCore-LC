<script setup>
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { onBeforeRouteLeave, onBeforeRouteUpdate } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api } from '../../api'
import { useAuth } from '../../stores/auth'
import { requireSuccess } from '../../utils/panel'
import { t } from '../../i18n'
import { scheduleDraft, scheduleErrors, schedulePayload } from './schedule'

const props = defineProps({ active: Boolean })
const auth = useAuth()
const worlds = ref([])
const world = ref('')
const loaded = ref(false)
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const draft = reactive(scheduleDraft())
const busy = computed(() => loading.value || saving.value)
const canManage = computed(() => auth.can('teleport.manage'))
const selected = computed(() => worlds.value.find(row => row.world === world.value))
const dirty = computed(() => !!selected.value && JSON.stringify(draft) !== JSON.stringify(scheduleDraft(selected.value)))
const validation = computed(() => scheduleErrors(draft))
let generation = 0
let discardPrompt

function reset() { Object.assign(draft, scheduleDraft(selected.value)) }
async function discard() {
  if (saving.value) return false
  if (!dirty.value) return true
  if (!discardPrompt) {
    discardPrompt = ElMessageBox.confirm(t('放弃尚未保存的开放时间修改？'), t('未保存的修改'), {
      type: 'warning', confirmButtonText: t('放弃修改'), cancelButtonText: t('继续编辑')
    }).then(() => true).catch(() => false).finally(() => { discardPrompt = null })
  }
  return discardPrompt
}
async function selectWorld(value) {
  if (busy.value || !await discard()) return
  world.value = value
  reset()
}
async function load(confirm = true) {
  if (busy.value || confirm && !await discard()) return
  const current = ++generation
  loading.value = true
  error.value = ''
  try {
    const value = requireSuccess(await api.get('/api/ext/teleport/rtp'))
    if (current !== generation) return
    if (!Array.isArray(value?.items)) throw new Error(t('世界列表返回格式错误'))
    worlds.value = value.items
    if (!worlds.value.some(row => row.world === world.value)) world.value = worlds.value[0]?.world || ''
    loaded.value = true
    reset()
  } catch (failure) {
    if (current === generation) error.value = failure.message
  } finally {
    if (current === generation) loading.value = false
  }
}
async function save() {
  if (busy.value || !canManage.value || !dirty.value || !selected.value || validation.value.length) return
  saving.value = true
  error.value = ''
  try {
    const response = requireSuccess(await api.post(`/api/ext/teleport/rtp/${encodeURIComponent(world.value)}/edit`, schedulePayload(draft)))
    // The endpoint returns an acknowledgement; retain a truthful saved draft even if refresh fails.
    Object.assign(selected.value, schedulePayload(draft))
    ElMessage.success(response.message || t('开放时间已保存'))
    saving.value = false
    await load(false)
  } catch (failure) {
    error.value = failure.message
  } finally {
    saving.value = false
  }
}
function beforeUnload(event) {
  if (!dirty.value && !saving.value) return
  event.preventDefault()
  event.returnValue = ''
}
watch(() => props.active, active => { if (active && !loaded.value && !busy.value) load(false) }, { immediate: true })
onBeforeRouteLeave(discard)
onBeforeRouteUpdate(discard)
onMounted(() => window.addEventListener('beforeunload', beforeUnload))
onUnmounted(() => { generation++; window.removeEventListener('beforeunload', beforeUnload) })
</script>

<template>
  <section class="rtp-schedule workspace-section" :aria-label="t('NPC 世界开放时间')">
    <header class="workspace-section-header">
      <h3>{{ t('NPC 世界开放时间') }}</h3>
      <el-tooltip :content="t('刷新')"><el-button class="schedule-refresh" :aria-label="t('刷新')" :loading="loading" :disabled="saving" @click="load()"><Icon name="refresh-cw" :size="15" /></el-button></el-tooltip>
    </header>
    <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon />
    <div v-loading="loading" class="schedule-content">
      <el-empty v-if="loaded && !worlds.length" :description="t('没有可用世界')" :image-size="60" />
      <template v-else-if="worlds.length">
        <div class="schedule-world">
          <el-select :model-value="world" filterable :aria-label="t('世界')" :disabled="busy" @update:model-value="selectWorld"><el-option v-for="row in worlds" :key="row.world" :label="row.world" :value="row.world" /></el-select>
          <el-tag :type="selected?.npc_open ? 'success' : 'info'">{{ t(selected?.npc_open ? 'NPC 入口开放' : 'NPC 入口关闭') }}</el-tag>
        </div>
        <el-alert v-if="selected?.npc_schedule_error" :title="selected.npc_schedule_error" type="error" :closable="false" show-icon />
        <el-form label-position="top" :disabled="!canManage || busy" @submit.prevent="save">
          <div class="schedule-options">
            <el-form-item :label="t('每日定时开放')"><el-switch v-model="draft.enabled" :aria-label="t('每日定时开放')" /></el-form-item>
            <el-form-item :label="t('时区')"><el-select v-model="draft.timezone" filterable allow-create default-first-option :aria-label="t('时区')">
              <el-option :label="t('服务器时区（{zone}）', { zone: selected?.npc_timezone_effective || '' })" value="" />
              <el-option v-for="zone in ['Asia/Hong_Kong', 'Asia/Shanghai', 'Asia/Tokyo', 'UTC', 'America/New_York', 'Europe/London']" :key="zone" :label="zone" :value="zone" />
            </el-select></el-form-item>
          </div>
          <div class="schedule-periods-heading"><h4>{{ t('开放时间段') }}</h4><el-button :disabled="!canManage || busy || draft.periods.length >= 32" @click="draft.periods.push({ start: '08:00', end: '18:00', midnight: false })"><Icon name="plus" :size="14" />{{ t('添加时间段') }}</el-button></div>
          <p v-if="!draft.periods.length" class="schedule-empty muted">{{ t(draft.enabled ? '尚未设置开放时间' : '未启用定时限制') }}</p>
          <div v-for="(period, index) in draft.periods" :key="index" class="schedule-period">
            <div class="schedule-times">
              <label><span>{{ t('开始') }}</span><input v-model="period.start" type="time" required :disabled="!canManage || busy" :aria-label="t('开始时间')" /></label>
              <span class="schedule-separator" aria-hidden="true">-</span>
              <label><span>{{ t('结束') }}</span><input v-model="period.end" type="time" required :disabled="!canManage || busy || period.midnight" :aria-label="t('结束时间')" /></label>
              <el-tooltip :content="t('移除时间段')"><el-button :aria-label="t('移除时间段')" :disabled="!canManage || busy" @click="draft.periods.splice(index, 1)"><Icon name="trash-2" :size="15" /></el-button></el-tooltip>
            </div>
            <el-checkbox v-model="period.midnight" :disabled="!canManage || busy">{{ t('结束于 24:00') }}</el-checkbox>
          </div>
          <p v-for="message in validation" :key="message" class="schedule-validation" role="alert">{{ t(message) }}</p>
          <div v-if="canManage" class="schedule-actions"><el-button :disabled="!dirty || busy" @click="reset"><Icon name="undo-2" :size="14" />{{ t('重置') }}</el-button><el-button native-type="submit" type="primary" :loading="saving" :disabled="!dirty || busy || !!validation.length"><Icon name="save" :size="14" />{{ t('保存开放时间') }}</el-button></div>
        </el-form>
      </template>
    </div>
  </section>
</template>

<style scoped>
.rtp-schedule { grid-column:1/-1; min-width:0; }
.workspace-section-header { align-items:center; }
.schedule-refresh { width:34px; padding:0; }
.schedule-content { min-height:100px; max-width:650px; }
.schedule-world { display:flex; align-items:center; gap:12px; margin-bottom:20px; flex-wrap:wrap; }
.schedule-world > .el-select { flex:1; min-width:180px; max-width:340px; }
.schedule-options { display:grid; grid-template-columns:150px minmax(0,1fr); gap:24px; }
.schedule-periods-heading { display:flex; align-items:center; justify-content:space-between; gap:12px; margin-bottom:12px; }
.schedule-periods-heading h4 { margin:0; font-size:13px; font-weight:600; }
.schedule-period { border-top:1px solid var(--lc-line); padding:12px 0 7px; }
.schedule-times { display:flex; align-items:flex-end; gap:10px; min-width:0; }
.schedule-times label { display:grid; gap:4px; min-width:0; flex:1; }
.schedule-times label > span { font-size:11px; color:var(--lc-text-soft); }
.schedule-times input { width:100%; min-width:0; min-height:36px; border:1px solid var(--el-border-color); border-radius:var(--lc-radius-control); background:var(--lc-surface); color:var(--lc-text); padding:6px 9px; font-variant-numeric:tabular-nums; }
.schedule-times input:disabled { opacity:.6; }
.schedule-separator { line-height:36px; color:var(--lc-text-soft); }
.schedule-times > .el-button { width:36px; min-height:36px; flex:none; padding:0; }
.schedule-actions { display:flex; justify-content:flex-end; gap:8px; margin-top:18px; }
.schedule-actions .el-button { margin:0; }
.schedule-validation { font-size:12px; color:var(--el-color-danger); margin:6px 0; }
.schedule-empty { font-size:12px; }
.schedule-content > .el-alert { margin-bottom:16px; }
@media (max-width:600px) {
  .schedule-options { grid-template-columns:100px minmax(0,1fr); gap:12px; }
  .schedule-periods-heading :deep(.el-button), .schedule-refresh { min-height:44px; }
  .schedule-refresh { width:44px; }
  .schedule-times { gap:7px; }
  .schedule-times input,.schedule-times > .el-button { min-height:44px; }
  .schedule-times > .el-button { width:44px; }
  .schedule-separator { line-height:44px; }
  .schedule-times input { padding-inline:6px; }
}
</style>
