<script setup>
import { computed, nextTick, onMounted, onUnmounted, ref, shallowRef, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { api, socket } from '../api'
import { useAuth } from '../stores/auth'
import { t } from '../i18n'
import { formatConsoleMessage } from '../utils/console-message'

const auth = useAuth()
const lines = shallowRef([])
const filter = ref('')
const requestedLevel = new URLSearchParams(window.location?.search).get('level')
const level = ref(['WARN','ERROR'].includes(requestedLevel) ? requestedLevel : 'ALL')
const autoScroll = ref(true)
const paused = ref(false)
const command = ref('')
const sending = ref(false)
const connected = ref(socket.connected)
const loadError = ref('')
const historyLoading = ref(false)
const box = ref(null)
const currentMatch = ref(null)
const buffered = ref(0)
const unread = ref(0)
const copied = ref(null)
let copyTimer
// Remove legacy persisted commands without parsing untrusted/corrupt storage.
try { localStorage.removeItem('lc-cmd-history') } catch { /* storage unavailable */ }
let pending = []
let off
let offStatus
let idSeq = 0
let disposed = false

const MAX = 2000

function add(items) {
  if (!Array.isArray(items)) return
  const received = items.filter(l => l && typeof l === 'object' && typeof l.message === 'string')
    .slice(-MAX)
    .map(({ message, ...line }) => ({ ...line, ...formatConsoleMessage(message), _id: ++idSeq }))
  if (!received.length) return
  if (paused.value) {
    pending.push(...received)
    if (pending.length > MAX) pending = pending.slice(-MAX)
    buffered.value = pending.length
    return
  }
  append(received)
}

function append(items) {
  const arr = lines.value.concat(items)
  lines.value = arr.length > MAX ? arr.slice(arr.length - MAX) : arr
  if (!autoScroll.value) unread.value = Math.min(MAX, unread.value + items.filter(matches).length)
  scroll()
}

function scroll() {
  if (!autoScroll.value) return
  nextTick(() => {
    if (box.value) box.value.scrollTop = box.value.scrollHeight
  })
}

function togglePause() {
  paused.value = !paused.value
  if (!paused.value && pending.length) {
    const p = pending
    pending = []
    buffered.value = 0
    append(p)
  }
}

function clearLog() {
  lines.value = []
  pending = []
  buffered.value = unread.value = 0
  currentMatch.value = null
  autoScroll.value = true
}

const counts = computed(() => lines.value.reduce((result, line) => {
  if (['ERROR', 'FATAL'].includes(line.level)) result.ERROR++
  if (['WARN', 'ERROR', 'FATAL'].includes(line.level)) result.WARN++
  return result
}, { WARN: 0, ERROR: 0 }))

const searchTerm = computed(() => filter.value.trim().toLowerCase())
function matches(l) {
  const f = searchTerm.value
  if (level.value === 'WARN' && !['WARN', 'ERROR', 'FATAL'].includes(l.level)) return false
  if (level.value === 'ERROR' && !['ERROR', 'FATAL'].includes(l.level)) return false
  return !f || l.text.toLowerCase().includes(f) || (l.logger || '').toLowerCase().includes(f)
}
const shown = computed(() => lines.value.filter(matches))
const matchIndex = computed(() => {
  if (!searchTerm.value || !shown.value.length) return -1
  const selected = currentMatch.value
  if (selected == null) return shown.value.length - 1
  return Math.max(0, shown.value.findIndex(line => line._id === selected))
})
const selected = computed(() => shown.value[matchIndex.value])

function jumpToLatest() {
  unread.value = 0
  autoScroll.value = true
  currentMatch.value = null
  scroll()
}
watch([filter, level], jumpToLatest)

// Move through matching rows by stable log ID while new entries arrive.
function navigate(direction) {
  const length = shown.value.length
  if (!length || !searchTerm.value) return
  const index = (matchIndex.value + direction + length) % length
  currentMatch.value = shown.value[index]._id
  autoScroll.value = false
  nextTick(() => {
    const term = box.value
    const row = term?.querySelector('.line.is-selected')
    if (!row) return
    const offset = row.getBoundingClientRect().top - term.getBoundingClientRect().top
    term.scrollTop += offset - Math.max(0, (term.clientHeight - row.offsetHeight) / 2)
  })
}

async function copyLine() {
  const line = selected.value
  if (!line) return
  const text = [line.timeText, line.level, line.logger && `[${line.logger}]`, line.text].filter(Boolean).join(' ')
  try {
    if (navigator.clipboard?.writeText) await navigator.clipboard.writeText(text)
    else {
      // HTTP-hosted panels do not have access to navigator.clipboard.
      const input = document.createElement('textarea')
      const focus = document.activeElement
      input.value = text
      input.style.cssText = 'position:fixed;top:0;left:-100vw;opacity:0'
      document.body.appendChild(input)
      try {
        input.select()
        if (!document.execCommand('copy')) throw new Error()
      } finally {
        input.remove()
        focus?.focus({ preventScroll: true })
      }
    }
    if (disposed) return
    copied.value = line._id
    clearTimeout(copyTimer)
    copyTimer = setTimeout(() => { copied.value = null }, 1400)
  } catch { ElMessage.error(t('复制失败')) }
}

async function send() {
  const cmd = command.value.trim()
  if (!cmd || sending.value || !auth.can('core.console.execute')) return
  sending.value = true
  try {
    const r = await api.post('/api/console/exec', { command: cmd })
    if (r.ok === false) { ElMessage.warning(r.message || t('命令未执行')); return }
    command.value = ''
  } catch (e) {
    ElMessage.error(e.message)
  } finally {
    sending.value = false
  }
}

function onScroll() {
  const el = box.value
  if (!el) return
  autoScroll.value = currentMatch.value == null && el.scrollHeight - el.scrollTop - el.clientHeight < 40
  if (autoScroll.value) unread.value = 0
}

async function loadHistory() {
  if (historyLoading.value) return
  historyLoading.value = true
  try {
    const history = await api.get('/api/console/history')
    if (!disposed) {
      if (!Array.isArray(history)) throw new Error(t('日志返回格式错误'))
      if (!lines.value.length) add(history)
      loadError.value = ''
    }
  } catch (e) {
    if (!disposed) loadError.value = e.message
  } finally { historyLoading.value = false }
}
onMounted(async () => {
  offStatus = socket.onStatus(value => { connected.value = value })
  await loadHistory()
  if (!disposed) off = socket.subscribe('console', (data, backlog) => {
    add(backlog ? data : [data])
  })
})
onUnmounted(() => {
  disposed = true
  clearTimeout(copyTimer)
  off?.()
  offStatus?.()
  off = null
})
</script>

<template>
  <div class="page console-page">
    <header class="page-header">
      <h1 class="page-title"><Icon name="terminal" />{{ t('控制台') }}</h1>
      <div class="log-counters">
        <button v-for="kind in ['WARN','ERROR']" type="button" :key="kind" :aria-pressed="level === kind" @click="level = level === kind ? 'ALL' : kind">
          <Icon :name="kind === 'ERROR' ? 'circle-alert' : 'triangle-alert'" :size="14" />{{ t(kind === 'ERROR' ? '仅错误' : '警告及以上') }} {{ counts[kind] }}
        </button>
      </div>
    </header>
    <el-alert v-if="loadError" :title="loadError" type="error" :closable="false" show-icon><el-button size="small" :loading="historyLoading" @click="loadHistory">{{ t('重试') }}</el-button></el-alert>
    <section class="console-workbench" :aria-label="t('控制台')">
      <div class="toolbar log-toolbar">
        <div class="log-find">
          <el-input v-model="filter" :placeholder="t('过滤日志')" :aria-label="t('过滤日志')" clearable
            @keydown.enter.prevent="!$event.isComposing && navigate($event.shiftKey ? -1 : 1)" @keydown.esc="filter = ''">
            <template #prefix><Icon name="search" :size="15" /></template>
          </el-input>
          <div v-if="searchTerm" class="find-nav">
            <span class="find-count" :class="{ empty: !shown.length }">{{ matchIndex + 1 }}/{{ shown.length }}</span>
            <button v-for="direction in [-1, 1]" :key="direction" type="button" :disabled="!shown.length"
              :aria-label="t(direction < 0 ? '上一条匹配' : '下一条匹配')" :title="direction < 0 ? 'Shift + Enter' : 'Enter'" @click="navigate(direction)">
              <Icon name="chevron-down" :class="{ previous: direction < 0 }" :size="16" />
            </button>
            <button type="button" :disabled="!selected" :title="t('复制当前日志')" @click="copyLine"
              :aria-label="t(copied && copied === selected?._id ? '日志已复制' : '复制当前日志')">
              <Icon v-if="copied && copied === selected?._id" class="copied control-icon" name="check-check" :size="16" />
              <svg v-else width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" aria-hidden="true"><rect x="8" y="8" width="13" height="13" rx="3"/><path d="M5 16a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2"/></svg>
            </button>
          </div>
        </div>
        <el-select v-model="level" :aria-label="t('日志级别')">
          <el-option :label="t('全部级别')" value="ALL" />
          <el-option :label="t('警告及以上')" value="WARN" />
          <el-option :label="t('仅错误')" value="ERROR" />
        </el-select>
        <div class="log-actions">
          <el-tooltip :content="paused ? t('继续') : t('暂停')">
            <el-button :aria-label="paused ? t('继续') : t('暂停')" :class="{ 'is-paused': paused }" @click="togglePause"><Icon :key="paused" class="control-icon" :name="paused ? 'play' : 'pause'" :size="15" /></el-button>
          </el-tooltip>
          <el-tooltip :content="t('清屏')">
            <el-button :aria-label="t('清屏')" @click="clearLog"><Icon name="eraser" :size="15" /></el-button>
          </el-tooltip>
        </div>
      </div>
      <div class="term" ref="box" role="log" tabindex="0" :aria-label="t('服务器日志')" @scroll="onScroll">
        <div v-for="l in shown" :key="l._id" class="line" :class="['lv-' + l.level, { 'is-selected': selected?._id === l._id }]">
          <span class="t">{{ l.timeText }}</span>
          <span class="lv">{{ l.level }}</span>
          <span v-if="l.logger" class="lg">[{{ l.logger }}]</span>
          <span class="msg">
            <template v-if="l.segments">
              <span v-for="(segment, index) in l.segments" :key="index" :style="segment.style">{{ segment.text }}</span>
            </template>
            <template v-else>{{ l.text }}</template>
          </span>
        </div>
        <div v-if="!shown.length" class="empty">{{ t(searchTerm ? '没有匹配的记录' : '暂无日志') }}</div>
      </div>
      <form v-if="auth.can('core.console.execute')" class="cmd" @submit.prevent="send">
        <el-input v-model="command" :placeholder="t('输入控制台命令')" :aria-label="t('控制台命令')" class="mono" :disabled="sending">
          <template #prefix><Icon name="terminal" :size="15" /></template>
        </el-input>
        <el-button type="primary" native-type="submit" :loading="sending" :disabled="!command.trim()"><Icon name="send" :size="14" />{{ t('执行') }}</el-button>
      </form>
      <div class="log-footer">
        <span class="log-status" role="status" :class="{ paused: paused || !connected }">
          <i :key="`${paused}-${connected}`" aria-hidden="true" />{{ paused ? t('已暂停显示') : connected ? t('实时接收') : t('连接已断开') }}
        </span>
        <button v-if="buffered" type="button" class="queue-pill" @click="togglePause"><Icon name="play" :size="12" />{{ t('{count} 条待显示', { count: buffered }) }}</button>
        <span class="log-count">{{ t('已显示 {shown} / {total} 条', { shown: shown.length, total: lines.length }) }}</span>
        <div class="log-jump">
          <button v-if="!autoScroll" type="button" class="queue-pill" :title="t('回到底部')" :aria-label="t('回到底部')" @click="jumpToLatest">
            <span v-if="unread">{{ t('{count} 条新日志', { count: unread }) }}</span><Icon name="chevron-down" :size="15" />
          </button>
        </div>
      </div>
    </section>
  </div>
</template>

<style scoped>
.log-counters { display:flex; flex-wrap:wrap; gap:8px; }
.log-counters button { display:flex; align-items:center; gap:6px; border:1px solid var(--lc-line); border-radius:8px; padding:7px 10px; color:var(--el-color-warning); background:var(--lc-surface); font-size:13px; cursor:pointer; font-variant-numeric:tabular-nums; }
.log-counters button:last-child { color:var(--el-color-danger); }
.log-counters button:hover,.log-counters button[aria-pressed=true] { border-color:currentColor; }
.log-counters button[aria-pressed=true] { background:color-mix(in srgb,currentColor 10%,var(--lc-surface)); }
.console-page { display: flex; flex-direction: column; height: calc(100dvh - var(--lc-header-height)); min-height: 420px; }
.console-workbench { display: flex; flex: 1; flex-direction: column; min-height: 0; border: 1px solid var(--lc-line); border-radius: var(--lc-radius-shell); background: var(--lc-surface); }
.log-toolbar { gap: 8px; flex-wrap: nowrap; padding: 14px 16px; margin: 0; }
.log-find { display:flex; gap:6px; align-items:center; min-width:0; flex:1; max-width:474px; }
.log-find .el-input { flex:1; min-width:0; max-width:300px; }
.find-nav { display:flex; align-items:center; gap:1px; flex:none; }
.find-count { font-size:12px; font-variant-numeric:tabular-nums; margin-right:4px; color:var(--lc-text-soft); }
.find-count.empty { color:var(--el-color-danger); }
.find-nav button,.queue-pill { display:inline-flex; align-items:center; justify-content:center; cursor:pointer; color:var(--lc-text-soft); background:transparent; border:0; }
.find-nav button { padding:0; height:30px; width:28px; border-radius:7px; }
.find-nav button:hover:not(:disabled) { color:var(--lc-accent); background:var(--el-fill-color-light); }
.find-nav button:disabled { opacity:.35; cursor:default; }
.previous { rotate:180deg; }
.copied { color:var(--el-color-success); }
.log-toolbar .el-select { width: 148px; flex: none; }
.log-actions { display: flex; gap: 4px; margin-left: auto; }
.log-actions .el-button { width: 34px; margin: 0; padding: 0; }
.log-actions .is-paused { background: var(--el-fill-color-light); color: var(--lc-accent); }
.control-icon { animation: console-control-in var(--motion-standard) var(--motion-spring) both; }
@keyframes console-control-in { from { transform: scale(.67); opacity: .45; } to { transform: scale(1); opacity: 1; } }
.log-status { display: flex; align-items: center; gap: 7px; color: var(--lc-text-soft); font-size: 12px; }
.log-status i { width: 6px; height: 6px; border-radius: 50%; background: var(--el-color-success); }
.log-status.paused i { background: var(--el-color-warning); }
.term {
  flex: 1; min-height: 160px; min-width: 0; overflow: auto; overscroll-behavior: contain;
  background: var(--lc-console-bg); color: var(--lc-console-text);
  padding: 12px 14px; border-block: 1px solid var(--lc-line);
  font-family: 'JetBrains Mono', 'Cascadia Code', Consolas, monospace; font-size: 13px; line-height: 1.75;
}
.term:focus-visible { outline-offset: -3px; }
.line:hover { background:#ffffff0d; }
.line { white-space: pre-wrap; overflow-wrap: anywhere; }
.line.is-selected { background:#6fb6e818; box-shadow:inset 2px 0 #6fb6e8; margin-inline:-6px; padding-inline:6px; border-radius:3px; }
.t { color: #93a0b0; margin-right: 6px; }
.lv { display:inline-block; min-width:5ch; color:#6fb6e8; margin-right:8px; font-weight:600; }
.lg { color: #8b9bd9; margin-right: 6px; }
.lv-WARN .msg, .lv-WARN .lv { color: #fbbf24; }
.lv-ERROR .msg, .lv-ERROR .lv, .lv-FATAL .msg, .lv-FATAL .lv { color: #f87171; }
.lv-DEBUG .msg, .lv-DEBUG .lv, .lv-TRACE .msg, .lv-TRACE .lv { color: #93a0b0; }
.empty { color: #93a0b0; }
.cmd { display: flex; align-items: center; gap: 8px; padding: 10px 12px; border-bottom: 1px solid var(--lc-line); }
.cmd .el-input { min-width: 0; flex: 1; }
.cmd .el-button { flex: none; }
.log-footer { display: flex; flex-wrap:wrap; align-items: center; gap: 4px 10px; min-height: 35px; padding: 4px 12px; color: var(--lc-text-soft); font-size: 12px; }
.log-count { margin-inline-start: auto; font-variant-numeric: tabular-nums; }
.log-jump:empty { display:none; }
.queue-pill { gap:4px; font-size:12px; border-radius:16px; background:color-mix(in srgb,var(--lc-accent) 12%,transparent); color:var(--lc-accent); min-height:27px; padding:3px 9px; font-variant-numeric:tabular-nums; }
.queue-pill:hover { background:color-mix(in srgb,var(--lc-accent) 19%,transparent); }
@media (prefers-reduced-motion:no-preference) {
  .find-nav,.queue-pill { animation:appear .23s var(--motion-spring-soft); }
  .log-counters button,.find-nav button { transition:scale .18s var(--motion-spring),background .16s,border-color .16s; }
  .log-counters button:active,.find-nav button:active { scale:.93; }
  .log-status i { animation:status-ring .58s ease-out; }
  .line.is-selected { animation:lens .24s ease-out; }
  @keyframes appear { from { opacity:0; translate:0 4px; scale:.93; } }
  @keyframes status-ring { from { box-shadow:0 0 0 0 var(--el-color-success); } to { box-shadow:0 0 0 7px transparent; } }
  @keyframes lens { from { background:#6fb6e842; } }
}
.el-alert { margin-bottom: 12px; flex-shrink: 0; }
@media (max-width: 830px) {
  .log-toolbar { display:grid; grid-template-columns:minmax(0,1fr) auto; gap:8px; padding:10px; }
  .log-find { grid-column:1/-1; max-width:none; }
  .log-find .el-input { max-width:none; }
  .log-actions .el-button { min-width:40px; }
  .log-toolbar .el-select { width:100%; }
}
@media (max-width: 600px) {
  .console-page { min-height:560px; padding-bottom:10px; }
  .page-header { margin-bottom:12px; }
  .log-find { flex-wrap:wrap; }
  .log-find .el-input { min-width:125px; }
  .find-nav { margin-inline-start:auto; }
  .find-nav button { height:32px; width:32px; }
  .cmd { gap: 6px; padding-inline: 8px; }
  .term { font-size: 12px; padding: 10px; }
}
</style>
