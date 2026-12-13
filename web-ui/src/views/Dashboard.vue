<script setup>
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { api, socket } from '../api'
import { useAutoRefresh } from '../utils/autoRefresh'
import { formatBytes, formatDateTime, formatDuration } from '../utils/format'
import { STALE_SAMPLE_MS, isMetricValue, isSampleTime, mergeHistory, sampleStatus } from '../utils/dashboard-history'
import { useApp } from '../stores/app'
import { useAuth } from '../stores/auth'
import Sparkline from '../components/Sparkline.vue'
import MetricReel from '../components/MetricReel.vue'
import { localeTag, t } from '../i18n'

const auth = useAuth()
const app = useApp()
const warningLogs = { name: 'console', query: { level: 'WARN' } }
const issues = computed(() => {
  const logs = auth.can('core.console.view') ? warningLogs : null
  const perf = app.panels.find(p => p.namespace === 'performance')
  const diagnostics = perf ? { name: 'panel', params: { ns: perf.namespace, id: perf.id } } : logs
  const point = latestSample.value
  if (!point) return []
  if (freshness.value === 'stale') return [{ label: '数据已过期', to: logs }]
  const result = []
  if (isMetricValue(point.tps) && point.tps < 18) result.push({ label: 'TPS 偏低', to: diagnostics })
  if (isMetricValue(point.mspt) && point.mspt > 50) result.push({ label: '每刻耗时超过 50 ms', to: diagnostics })
  if (data.value?.memoryMax > 0 && point.memory / data.value.memoryMax >= .9) result.push({ label: '内存使用率达到 90%', to: diagnostics })
  return result
})
const data = ref(null)
const tab = ref('performance')
const loading = ref(false)
const refreshing = ref(false)
const refreshResult = ref('')
let refreshTimer
async function refreshNow() {
  if (loading.value || refreshing.value) return
  clearTimeout(refreshTimer)
  refreshResult.value = ''
  refreshing.value = true
  await load()
  if (!refreshing.value) return
  refreshing.value = false
  refreshResult.value = error.value ? 'circle-alert' : 'circle-check'
  refreshTimer = setTimeout(() => { refreshResult.value = '' }, 1300)
}
const clock = ref(performance.now())
const serverClock = ref(null)
const history = ref([])
const error = ref('')
const previewTime = ref(null)
const selectedTime = ref(null)
const activeTime = computed(() => {
  const time = previewTime.value ?? selectedTime.value
  return history.value.some(sample => sample.time === time) ? time : null
})
const timeFormat = computed(() => new Intl.DateTimeFormat(localeTag.value, {
  hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23'
}))
const formatTime = time => timeFormat.value.format(time)
const isoTime = time => new Date(time).toISOString()
const latestSample = computed(() => history.value.at(-1))
const latestTime = computed(() => latestSample.value?.time ?? null)
const serverTime = computed(() => {
  const now = clock.value
  const anchor = serverClock.value
  return anchor ? anchor.time + Math.max(0, now - anchor.receivedAt) : Date.now()
})
const freshness = computed(() => sampleStatus(latestTime.value, serverTime.value))
const updatedAt = computed(() => {
  if (latestTime.value == null) return ''
  const day = new Date(latestTime.value).toDateString()
  return day === new Date(serverTime.value).toDateString()
    ? formatTime(latestTime.value)
    : formatDateTime(latestTime.value)
})
const uptimeDisplay = computed(() => {
  const snapshot = data.value
  if (!isSampleTime(snapshot?.time) || !isMetricValue(snapshot.uptime)) return '-'
  const elapsed = Math.min(STALE_SAMPLE_MS, Math.max(0, serverTime.value - snapshot.time))
  return formatDuration(Math.floor(snapshot.uptime + elapsed))
})
let timer
let off
let loadSequence = 0

function selectTime(time) {
  previewTime.value = null
  selectedTime.value = time
}
watch(tab, () => { previewTime.value = null })
watch(history, samples => {
  if (selectedTime.value != null && !samples.some(sample => sample.time === selectedTime.value)) selectTime(null)
})

async function load() {
  if (loading.value) return
  loading.value = true
  const sequence = ++loadSequence
  try {
    const d = await api.get('/api/dashboard')
    if (sequence !== loadSequence) return
    const receivedAt = performance.now()
    if (isSampleTime(d?.serverTime)) {
      serverClock.value = { time: d.serverTime, receivedAt }
    }
    const samples = Array.isArray(d?.history) ? d.history : []
    const snapshot = isSampleTime(d?.time) ? {
      time: d.time, tps: d.tps?.[0], mspt: d.mspt, memory: d.memoryUsed, cpu: d.cpuProcess, online: d.online
    } : null
    if (samples.length || snapshot) {
      history.value = mergeHistory(history.value, snapshot ? [snapshot, ...samples] : samples)
    }
    data.value = d
    clock.value = receivedAt
    error.value = ''
  } catch (e) {
    if (sequence === loadSequence) error.value = e.message
  } finally { if (sequence === loadSequence) loading.value = false }
}

useAutoRefresh(load, { seconds: () => 2, immediate: true })
onMounted(() => {
  timer = setInterval(() => { clock.value = performance.now() }, 1000)
  off = socket.subscribe('dashboard', (point, backlog) => {
    if (backlog || !isSampleTime(point?.time)) return
    history.value = mergeHistory(history.value, [point])
    clock.value = performance.now()
  })
})
onUnmounted(() => {
  refreshing.value = false
  clearInterval(timer)
  clearTimeout(refreshTimer)
  loadSequence++
  off && off()
})

const tpsColor = (t) => (t >= 18 ? 'var(--el-color-success)' : t >= 15 ? 'var(--el-color-warning)' : 'var(--el-color-danger)')
const serverHealth = computed(() => {
  const tps = latestSample.value?.tps
  if (freshness.value === 'stale') return { label: '数据已过期', icon: 'triangle-alert', color: 'var(--el-color-warning)' }
  if (!isMetricValue(tps)) return { label: '暂无采样', icon: 'activity' }
  if (tps >= 18) return { label: '运行正常', icon: 'circle-check', color: tpsColor(tps) }
  return { label: tps >= 15 ? '性能波动' : '负载较高', icon: 'triangle-alert', color: tpsColor(tps) }
})
const trends = computed(() => {
  const d = data.value
  const point = latestSample.value
  if (!d || !point) return []
  const memPct = d.memoryMax > 0 && isMetricValue(point.memory) ? Math.round((point.memory / d.memoryMax) * 100) : null
  return [
    {
      key: 'tps', label: 'TPS', max: 20, value: isMetricValue(point.tps) ? point.tps.toFixed(1) : '-',
      valueColor: isMetricValue(point.tps) && freshness.value === 'fresh' ? tpsColor(point.tps) : undefined,
      color: 'var(--el-color-success)',
      format: v => Number(v).toFixed(1),
      detail: d.tps ? d.tps.map(v => Number(v).toFixed(1)).join(' / ') + t(' · 1 / 5 / 15 分钟') : ''
    },
    {
      key: 'mspt', label: 'MSPT', value: formatMspt(point.mspt),
      color: 'var(--el-color-warning)', format: formatMspt, detail: t('每刻耗时')
    },
    {
      key: 'memory', label: '内存', color: 'var(--lc-accent)', max: d.memoryMax || null, value: memPct == null ? '-' : `${memPct}%`, format: formatBytes,
      detail: `${formatBytes(point.memory)} / ${formatBytes(d.memoryMax)}`
    },
    {
      key: 'cpu', label: 'CPU', max: 100, value: formatPercent(point.cpu),
      color: 'var(--lc-focus-ink)', format: formatPercent,
      detail: t('系统 {percent} · {cores} 核', { percent: d.cpuSystem >= 0 ? formatPercent(d.cpuSystem) : '-', cores: d.cores })
    },
    { key: 'online', label: '在线玩家', color: 'var(--lc-accent)', value: `${point.online ?? '-'} / ${d.maxPlayers ?? '-'}`, detail: t('当前在线 / 人数上限') }
  ]
})
const formatMspt = value => isMetricValue(value) ? value.toFixed(1) + ' ms' : '-'
const formatPercent = value => isMetricValue(value) ? value.toFixed(1) + '%' : '-'
</script>

<template>
  <div class="page dashboard-page">
    <header class="dashboard-heading">
      <h1 class="page-title">{{ t('运行总览') }}</h1>
      <div class="health" role="status" v-if="data || latestTime">
        <strong :style="{ color: serverHealth.color }"><Icon :key="serverHealth.label" class="health-icon" :name="serverHealth.icon" :size="16" />{{ t(serverHealth.label) }}</strong>
        <span><Icon name="clock" :size="15" />{{ t('运行时长') }} {{ uptimeDisplay }}</span>
      </div>
      <nav class="shortcuts">
        <RouterLink v-if="auth.can('core.players.view')" to="/players"><Icon name="users" :size="16" />{{ t('在线玩家') }} <b><MetricReel :value="latestSample?.online ?? '–'" /> / {{ data?.maxPlayers ?? '–' }}</b></RouterLink>
        <button v-if="data?.worldCount != null" type="button" @click="tab = 'worlds'"><Icon name="globe" :size="16" />{{ t('{worlds} 个世界 · {chunks} 个区块', { worlds: data.worldCount, chunks: data.chunks }) }}</button>
        <RouterLink v-if="auth.can('core.console.view')" :to="warningLogs"><Icon name="terminal" :size="15" />{{ t('查看告警日志') }}</RouterLink>
      </nav>
    </header>
    <el-alert v-if="error" type="error" :title="error" show-icon :closable="false" class="load-error"><el-button @click="load" :loading="loading">{{ t('重试') }}</el-button></el-alert>
    <el-skeleton v-if="!data && !error" :rows="6" animated />
    <section class="issues" v-if="issues.length" role="status">
      <Icon name="triangle-alert" :size="17" />
      <template v-for="issue in issues" :key="issue.label">
        <RouterLink v-if="issue.to" :to="issue.to">{{ t(issue.label) }}<Icon name="chevron-right" :size="14" /></RouterLink>
        <span v-else>{{ t(issue.label) }}</span>
      </template>
    </section>
    <div class="trend-workspace">
    <div class="sample-age" v-if="latestTime">
      <span>{{ t('最后更新') }} <time :datetime="isoTime(latestTime)" :title="formatDateTime(latestTime)">{{ updatedAt }}</time></span>
      <button type="button" class="lc-icon-button refresh-now" :aria-label="t('刷新')" :title="t('刷新')" :disabled="loading" @click="refreshNow">
        <Icon :key="refreshResult" :name="refreshResult || 'refresh-cw'" :class="{ refreshing, success: refreshResult === 'circle-check', failed: refreshResult === 'circle-alert' }" :size="16" />
      </button>
    </div>
    <el-tabs v-if="trends.length" v-model="tab">
      <el-tab-pane :label="t('性能趋势')" name="performance">
        <section :class="{ 'lc-pane-in': tab === 'performance' }" :aria-label="t('性能趋势')">
          <div class="trend-timeline">
            <span v-if="activeTime">
              {{ t('采样时间') }} <time :datetime="isoTime(activeTime)" :title="formatDateTime(activeTime)">{{ formatTime(activeTime) }}</time>
            </span>
            <span v-else>
              <time :datetime="isoTime(history[0].time)" :title="formatDateTime(history[0].time)">{{ formatTime(history[0].time) }}</time>
              <template v-if="history.length > 1">
                – <time :datetime="isoTime(latestTime)" :title="formatDateTime(latestTime)">{{ formatTime(latestTime) }}</time>
              </template>
            </span>
            <button v-if="selectedTime != null" type="button" class="overview-link clear-selection" @click="selectTime(null)"><Icon name="rotate-ccw" :size="13" />{{ t('清除选择') }}</button>
          </div>
          <div class="trend-grid">
            <article v-for="series in trends" :key="series.key" class="trend-sample" :class="{ 'trend-sample-wide': series.key === 'online' }" :aria-labelledby="`trend-${series.key}`">
              <header class="trend-heading">
                <h2 :id="`trend-${series.key}`">
                  <RouterLink v-if="series.key === 'online' && auth.can('core.players.view')" :to="{ name: 'players' }" class="overview-link">
                    {{ t(series.label) }}<Icon name="chevron-right" :size="14" />
                  </RouterLink>
                  <template v-else>{{ t(series.label) }}</template>
                </h2>
                <strong :style="{ color: series.valueColor }"><MetricReel :value="series.value" /></strong>
              </header>
              <Sparkline :samples="history" :metric="series.key" :label="t(series.label)" :max="series.max"
                :color="series.color" :format="series.format" :format-time="formatTime"
                :active-time="activeTime" :selected-time="selectedTime"
                @preview="previewTime = $event" @select="selectTime" />
              <p v-if="series.detail" class="trend-detail">{{ series.detail }}</p>
            </article>
          </div>
        </section>
      </el-tab-pane>
      <el-tab-pane :label="t('世界与区块')" name="worlds" lazy :class="{ 'lc-pane-in': tab === 'worlds' }">
        <div class="section-head"><span>{{ t('{worlds} 个世界 · {chunks} 个区块', { worlds: data.worldCount, chunks: data.chunks }) }}</span><span>{{ t('实体总数') }} {{ data.entities }}</span></div>
        <el-table v-if="data.worlds" :data="data.worlds" max-height="480"><el-table-column prop="name" :label="t('名称')" min-width="180" /><el-table-column prop="environment" :label="t('类型')" min-width="140" /><el-table-column prop="players" :label="t('玩家')" width="100" /><el-table-column prop="entities" :label="t('实体')" width="100" /><el-table-column prop="chunks" :label="t('区块')" width="100" /></el-table>
      </el-tab-pane>
      <el-tab-pane :label="t('服务端')" name="server" lazy :class="{ 'lc-pane-in': tab === 'server' }">
        <dl class="server-summary">
          <div><dt>{{ t('服务端') }}</dt><dd>{{ data.serverVersion || '-' }}</dd></div>
          <div><dt>LunarCore</dt><dd>{{ data.coreVersion || '-' }}</dd></div>
          <div><dt>Java</dt><dd>{{ data.javaVersion || '-' }}</dd></div>
          <div><dt>{{ t('操作系统') }}</dt><dd>{{ data.os || '-' }}</dd></div>
          <div><dt>{{ t('Bukkit 插件') }}</dt><dd>{{ data.plugins }}</dd></div>
          <div><dt>{{ t('LC 模块') }}</dt><dd>{{ data.modules }}</dd></div>
        </dl>
      </el-tab-pane>
    </el-tabs>
    </div>
  </div>
</template>

<style scoped>
.dashboard-page { container-type:inline-size; }
.dashboard-heading { display:grid; grid-template-columns:minmax(0,1fr) auto; align-items:center; gap:12px 20px; }
.dashboard-heading h1 { overflow-wrap:anywhere; }
.health,.shortcuts,.issues { display:flex; align-items:center; gap:10px 20px; flex-wrap:wrap; }
.health { font-size:14px; color:var(--lc-text-soft); }
.health strong,.health span,.shortcuts a,.shortcuts button,.issues a { display:inline-flex; align-items:center; gap:7px; }
.shortcuts { grid-column:1/-1; gap:8px; }
.shortcuts a,.shortcuts button { cursor:pointer; min-height:36px; padding:5px 12px; text-decoration:none; border-radius:var(--lc-radius-control); border:1px solid var(--lc-line); background:var(--lc-surface); color:var(--lc-text); font-size:13px; transition:background var(--motion-fast), transform var(--motion-standard) var(--motion-spring); }
.shortcuts :is(a,button):hover { background:var(--lc-surface-muted); }
.shortcuts :is(a,button):active { transform:scale(.97); }
.shortcuts :is(a,button):focus-visible { outline-color:var(--lc-focus-ink); }
.shortcuts .lc-icon { color:var(--lc-accent); }
.issues,.load-error { margin-top:16px; }
.issues { padding:10px 16px; font-size:14px; background:color-mix(in srgb,var(--el-color-warning) 10%,var(--lc-surface)); border:1px solid color-mix(in srgb,var(--el-color-warning) 24%,transparent); border-radius:10px; color:var(--el-color-warning); }
.issues a { color:inherit; text-decoration:none; }
.issues a:hover,.overview-link:hover { text-decoration:underline; }
.trend-workspace { position:relative; margin-top:18px; }
.sample-age { position:absolute; top:3px; right:0; z-index:1; display:flex; align-items:center; gap:4px; color:var(--lc-text-soft); font-size:13px; }
.sample-age time,.trend-timeline time { font-variant-numeric:tabular-nums; }
.refresh-now .success { color:var(--el-color-success); }
.refresh-now .failed { color:var(--el-color-danger); }
.trend-timeline .clear-selection { gap:5px; }
@media (prefers-reduced-motion:no-preference) {
  .refresh-now .refreshing { animation:wind-up 760ms ease-in-out infinite; }
  .refresh-now :is(.success,.failed), .health-icon, .clear-selection { animation:ack 250ms var(--motion-spring); }
  @keyframes wind-up { 0% { rotate:0deg; } 14% { rotate:-24deg; } 85%,100% { rotate:360deg; } }
  @keyframes ack { from { opacity:.25; scale:.67; } }
}
.trend-workspace :deep(.el-tabs__nav-wrap) { padding-right:185px; }
.trend-timeline,.section-head { display:flex; flex-wrap:wrap; justify-content:space-between; align-items:center; gap:8px; margin-bottom:12px; color:var(--lc-text-soft); font-size:13px; }
.trend-grid { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:16px; }
.trend-sample { padding:18px 22px 14px; background:var(--lc-surface); border:1px solid var(--lc-line); border-radius:var(--lc-radius-shell); --sparkline-height:82px; }
.trend-sample-wide { grid-column:1/-1; }
.trend-heading { display:flex; flex-wrap:wrap; align-items:center; justify-content:space-between; gap:12px; }
.trend-heading h2 { font-size:16px; font-weight:600; margin:0; }
.trend-heading strong { font-size:22px; font-weight:620; font-variant-numeric:tabular-nums; }
.trend-detail { margin:10px 0 0; color:var(--lc-text-soft); font-size:13px; }
.overview-link { display:inline-flex; align-items:center; border:0; background:transparent; color:var(--lc-accent); padding:0; cursor:pointer; text-decoration:none; }
.server-summary { margin:0; background:var(--lc-surface); border:1px solid var(--lc-line); border-radius:var(--lc-radius-shell); padding:4px 22px; }
.server-summary > div { display:grid; grid-template-columns: min(34%,180px) 1fr; gap:12px; padding:16px 0; }
.server-summary > div + div { border-top:1px solid var(--lc-line); }
.server-summary dt { color:var(--lc-text-soft); }
.server-summary dd { margin:0; overflow-wrap:anywhere; }
@container(max-width:740px) {
  .dashboard-heading { grid-template-columns:minmax(0,1fr); }
  .sample-age { position:static; justify-content:flex-end; margin-top:6px; }
  .trend-workspace { margin-top:0; }
  .trend-workspace :deep(.el-tabs__nav-wrap) { padding-right:0; }
  .shortcuts { gap:6px; }
  .shortcuts a,.shortcuts button { font-size:12px; padding:5px 9px; }
  .health { font-size:13px; gap:10px; }
  .trend-sample { padding:14px 15px; }
}
@container(max-width:530px) { .trend-grid { grid-template-columns:minmax(0,1fr); gap:12px; } }
</style>
