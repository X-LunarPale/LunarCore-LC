import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { test } from 'node:test'
import { compileScript, compileTemplate, parse } from '@vue/compiler-sfc'
import * as vue from 'vue'
import { latestRequest, panelText, requireSuccess } from '../src/utils/panel.js'
import { setLocale, t } from '../src/i18n.js'

const source = await readFile(new URL('../src/components/qqauth/QQAuthWorkspace.vue', import.meta.url), 'utf8')
const { descriptor } = parse(source)
const script = compileScript(descriptor, { id: 'qqauth-status-test', genDefaultAs: '__component' })
const template = compileTemplate({
  source: descriptor.template.content, filename: 'QQAuthWorkspace.vue', id: 'qqauth-status-test',
  compilerOptions: { mode: 'function', bindingMetadata: script.bindings }
})
assert.deepEqual(template.errors, [])
const render = new Function('Vue', template.code)(vue)
const renderer = vue.createRenderer({
  createElement: type => ({ type, children: [], props: {}, style: {} }),
  createText: text => ({ type: '#text', text }),
  createComment: text => ({ type: '#comment', text }),
  insert(node, parent, anchor) {
    if (node.parent) node.parent.children.splice(node.parent.children.indexOf(node), 1)
    node.parent = parent
    const index = anchor ? parent.children.indexOf(anchor) : -1
    if (index < 0) parent.children.push(node)
    else parent.children.splice(index, 0, node)
  },
  remove(node) {
    if (node.parent) node.parent.children.splice(node.parent.children.indexOf(node), 1)
    node.parent = null
  },
  setText(node, text) { node.text = text },
  setElementText(node, text) { node.text = text; node.children = [] },
  parentNode: node => node.parent,
  nextSibling: node => node.parent?.children[node.parent.children.indexOf(node) + 1] || null,
  patchProp(node, key, previous, next) { node.props[key] = next }
})

const account = (name, fields = {}) => ({
  uuid: `00000000-0000-0000-0000-${name.padEnd(12, '0')}`, name,
  locked: false, authenticated: false, frozen: false, recoveryPending: false, frozenAt: 0, createdAt: 100,
  banStatusKnown: true, banned: false, banReason: '', banExpiresAt: 0,
  muteStatusKnown: true, muted: false, muteReason: '', muteExpiresAt: 0,
  ...fields
})
const text = node => node.type === '#comment' ? '' : [node.text || '', ...(node.children || []).map(text)].join(' ')
const findAll = (node, predicate) => [
  ...(predicate(node) ? [node] : []), ...(node.children || []).flatMap(child => findAll(child, predicate))
]
const hasClass = (node, name) => String(node.props?.class || '').split(' ').includes(name)
const rows = env => findAll(env.root, node => hasClass(node, 'account-row'))
const rowText = (env, name) => text(rows(env).find(row => findAll(row, node => node.type === 'strong' && node.text === name).length))
async function settle() {
  for (let index = 0; index < 12; index++) await Promise.resolve()
  await vue.nextTick()
}

async function environment(context, items, manage = false) {
  const allowed = vue.ref(manage), calls = [], runs = []
  const api = {
    get: async path => {
      calls.push(path)
      return path.endsWith('/stats') ? [{ value: '就绪' }, { value: items.length }] : { items: structuredClone(items), total: items.length }
    }
  }
  const scope = {
    ...vue, api, t, latestRequest, panelText, requireSuccess,
    formatDateTime: value => `date:${value}`,
    formatDuration: value => `duration:${value}`,
    useAuth: () => ({ can: permission => permission === 'qqauth.manage' && allowed.value }),
    useAutoRefresh: callback => vue.onMounted(callback),
    Ellipsis: { render: () => null },
    QQAuthConfig: { render: () => null },
    WorkspaceTabs: { render: () => null },
    ActionRunner: {
      setup(_, { expose }) {
        expose({ busy: false, run: (...args) => runs.push(args) })
        return () => null
      }
    }
  }
  const imports = Object.keys(script.imports)
  for (const name of imports) assert.ok(Object.hasOwn(scope, name), `Missing import: ${name}`)
  const definition = new Function(...imports, `${script.content.replace(/^import .*$/gm, '')}; return __component`)(...imports.map(name => scope[name]))
  definition.render = render
  const root = { children: [] }
  const app = renderer.createApp(definition, {
    panel: {
      title: 'QQ验证与账号认证',
      sections: [{ type: 'table', endpoint: 'accounts', columns: [], rowActions: [
        { id: 'lock', label: '锁定' }, { id: 'unlock', label: '解锁' }, { id: 'reset', label: '重置密码' }
      ] }]
    }
  })
  const wrapper = { setup: (_, { slots, attrs }) => () => vue.h('div', attrs, slots.default?.()) }
  for (const name of ['ElButton', 'ElDropdown', 'ElDropdownMenu', 'ElDropdownItem', 'ElEmpty', 'ElPagination']) app.component(name, wrapper)
  app.component('ElInput', { render: () => vue.h('input') })
  app.component('Icon', { render: () => null })
  app.directive('loading', {})
  app.mount(root)
  context.after(() => app.unmount())
  await settle()
  return { root, api, calls, runs, allowed, state: app._instance.setupState }
}

test('account rows show safety, administrator lock and sign-in state without a visible UUID', async context => {
  const items = [
    account('Normal', { authenticated: true }),
    account('Frozen', { frozen: true, frozenAt: 200, authenticated: true }),
    account('Recovery', { frozen: true, recoveryPending: true, frozenAt: 300, locked: true }),
    account('Locked', { locked: true })
  ]
  const env = await environment(context, items)
  assert.equal(rows(env).length, 4)
  assert.match(rowText(env, 'Normal'), /可登录.*已登录/)
  assert.match(rowText(env, 'Frozen'), /已冻结.*未登录.*冻结时间.*date:200/)
  assert.doesNotMatch(rowText(env, 'Frozen'), /可登录|已登录/)
  assert.match(rowText(env, 'Recovery'), /等待恢复验证.*管理员锁定.*未登录.*date:300/)
  assert.doesNotMatch(rowText(env, 'Recovery'), /可登录|已冻结/)
  assert.match(rowText(env, 'Locked'), /管理员锁定.*未登录/)
  assert.doesNotMatch(rowText(env, 'Locked'), /可登录|冻结时间/)
  for (const item of items) assert.ok(!text(env.root).includes(item.uuid))
  assert.doesNotMatch(text(env.root), /UUID|date:0|管理操作/)
  assert.ok(rows(env).every(row => hasClass(row, 'readonly')))
})

test('refresh replaces frozen and recovery badges and hides a cleared freeze timestamp', async context => {
  const env = await environment(context, [account('Player', { frozen: true, frozenAt: 200 })])
  assert.match(rowText(env, 'Player'), /已冻结/)
  env.api.get = async () => ({
    items: [account('Player', { frozen: true, recoveryPending: true, frozenAt: 200 })], total: 1
  })
  await env.state.loadAccounts()
  await settle()
  assert.match(rowText(env, 'Player'), /等待恢复验证/)
  assert.doesNotMatch(rowText(env, 'Player'), /已冻结|可登录/)
  env.api.get = async () => ({ items: [account('Player')], total: 1 })
  await env.state.loadAccounts()
  await settle()
  assert.match(rowText(env, 'Player'), /可登录.*未登录/)
  assert.doesNotMatch(rowText(env, 'Player'), /等待恢复验证|已冻结|冻结时间|date:200/)
})

test('existing account actions retain their permission and original row identity', async context => {
  const item = account('Player', { frozen: true, locked: true })
  const env = await environment(context, [item], true)
  assert.match(rowText(env, 'Player'), /已冻结.*管理员锁定.*解锁.*重置密码/)
  env.state.runAction('unlock', env.state.state.items[0])
  assert.equal(env.runs.length, 1)
  assert.equal(env.runs[0][0].id, 'unlock')
  assert.equal(env.runs[0][1].uuid, item.uuid)
  env.allowed.value = false
  await settle()
  env.state.runAction('unlock', env.state.state.items[0])
  assert.equal(env.runs.length, 1)
  assert.doesNotMatch(rowText(env, 'Player'), /解锁|重置密码/)
  assert.match(rowText(env, 'Player'), /已冻结.*管理员锁定/)
})

test('ban details coexist with freezes and locks, while unavailable status stays unknown', async context => {
  context.mock.method(Date, 'now', () => 1_000)
  const reason = '<img src=x onerror=alert(1)>'
  const env = await environment(context, [
    account('Combined', {
      frozen: true, locked: true, banned: true, banReason: reason, banExpiresAt: 61_000, authenticated: true
    }),
    account('Permanent', { banned: true, banReason: 'Rule violation', banExpiresAt: 0 }),
    account('Unknown', { banStatusKnown: false, banned: null })
  ])
  assert.match(rowText(env, 'Combined'), /已冻结.*已封禁.*管理员锁定.*未登录/)
  assert.ok(rowText(env, 'Combined').includes(reason))
  assert.match(rowText(env, 'Combined'), /封禁剩余.*duration:60000/)
  assert.doesNotMatch(rowText(env, 'Combined'), /可登录|已登录/)
  assert.equal(findAll(env.root, node => node.type === 'img').length, 0)
  assert.match(rowText(env, 'Permanent'), /封禁原因.*Rule violation.*封禁剩余.*永久/)
  assert.match(rowText(env, 'Unknown'), /封禁状态暂不可用/)
  assert.doesNotMatch(rowText(env, 'Unknown'), /可登录|已封禁|永久|封禁原因/)
})

test('mute details remain independent of bans and sign-in restrictions', async context => {
  context.mock.method(Date, 'now', () => 1_000)
  const env = await environment(context, [
    account('Muted', {
      muted: true, muteReason: 'Repeated spam', muteOperator: 'mod', muteCreatedAt: 500,
      muteExpiresAt: 61_000, authenticated: true
    }),
    account('Combined', {
      frozen: true, locked: true, banned: true, banReason: 'Griefing', banOperator: 'admin', banCreatedAt: 400,
      muted: true, muteReason: 'Spam', muteOperator: 'mod', muteCreatedAt: 500
    }),
    account('Unknown', { muteStatusKnown: false, muted: null })
  ])
  assert.match(rowText(env, 'Muted'), /已禁言.*可登录.*已登录/)
  assert.match(rowText(env, 'Muted'), /禁言原因.*Repeated spam.*禁言操作者.*mod.*禁言时间.*date:500.*禁言剩余.*duration:60000/)
  assert.match(rowText(env, 'Combined'), /已冻结.*已封禁.*已禁言.*管理员锁定.*未登录/)
  assert.match(rowText(env, 'Combined'), /封禁操作者.*admin.*封禁时间.*date:400.*禁言原因.*Spam/)
  assert.match(rowText(env, 'Unknown'), /禁言状态暂不可用/)
  assert.doesNotMatch(rowText(env, 'Unknown'), /已禁言|禁言原因|禁言剩余/)
})

test('punishment history loads on demand and displays plain records for view-only accounts', async context => {
  const env = await environment(context, [account('Player')])
  assert.equal(env.calls.filter(path => path.endsWith('/punishments')).length, 0)
  const reason = '<img src=x onerror=alert(1)>'
  env.api.get = async path => {
    env.calls.push(path)
    return { available: true, total: 3, limit: 20, items: [
      { id: 4, type: 'MUTE', reason, operator: 'mod', createdAt: 300, expiresAt: 400, status: 'active' },
      { id: 3, type: 'BAN', reason: 'Revoked ban', operator: 'admin', createdAt: 100, expiresAt: 0, status: 'revoked', revokedBy: 'reviewer' },
      { id: 2, type: 'KICK', reason: 'Executed kick', operator: 'admin', createdAt: 90, expiresAt: 0, status: 'executed' }
    ] }
  }
  await env.state.toggleHistory(env.state.state.items[0])
  await settle()
  assert.equal(env.calls.filter(path => path.endsWith('/punishments')).length, 1)
  assert.equal(env.calls.at(-1), '/api/ext/qqauth/accounts/Player/punishments')
  const history = findAll(env.root, node => hasClass(node, 'punishment-history'))[0]
  assert.match(text(history), /Player 的近期处罚.*最近 3 条，共 3 条.*禁言.*#4.*生效中/)
  assert.ok(text(history).includes(reason))
  assert.match(text(history), /封禁.*#3.*已撤销.*永久.*撤销者.*reviewer/)
  assert.match(text(history), /踢出.*#2.*已执行/)
  assert.equal(findAll(history, node => node.type === 'img').length, 0)
  assert.equal(findAll(history, node => hasClass(node, 'row-actions')).length, 0)
  await env.state.toggleHistory(env.state.state.items[0])
  await settle()
  assert.equal(findAll(env.root, node => hasClass(node, 'punishment-history')).length, 0)
})

test('a late punishment history cannot overwrite the newly selected account or a closed view', async context => {
  const env = await environment(context, [account('First'), account('Second')])
  let finishFirst
  env.api.get = path => path.includes('/First/')
    ? new Promise(resolve => { finishFirst = resolve })
    : Promise.resolve({ available: false, total: 0, items: [] })
  const first = env.state.loadHistory('First')
  await env.state.loadHistory('Second')
  finishFirst({ available: true, total: 1, items: [{ id: 1, reason: 'Stale' }] })
  await first
  await settle()
  assert.equal(env.state.history.name, 'Second')
  assert.equal(env.state.history.available, false)
  assert.match(text(env.root), /处罚记录暂不可用/)
  assert.doesNotMatch(text(env.root), /Stale|暂无处罚记录/)
  const pending = env.state.loadHistory('First')
  env.state.closeHistory()
  finishFirst({ available: true, total: 1, items: [{ id: 1, reason: 'Stale' }] })
  await pending
  assert.equal(env.state.history.name, '')
  assert.deepEqual(env.state.history.items, [])
})

test('history failures stay visible and a successful retry replaces them', async context => {
  const env = await environment(context, [account('Player')])
  env.api.get = async () => { throw new Error('Query failed') }
  await env.state.loadHistory('Player')
  await settle()
  assert.match(text(env.root), /Query failed.*重试/)
  assert.doesNotMatch(text(env.root), /暂无处罚记录/)
  env.api.get = async () => ({ available: true, total: 0, items: [] })
  await env.state.loadHistory()
  await settle()
  assert.match(text(env.root), /暂无处罚记录/)
  assert.doesNotMatch(text(env.root), /Query failed/)
})

test('account safety labels are translated in English and Traditional Chinese', () => {
  try {
    setLocale('en_US')
    assert.equal(t('已冻结'), 'Frozen')
    assert.equal(t('等待恢复验证'), 'Awaiting recovery verification')
    assert.equal(t('管理员锁定'), 'Administrator lock')
    assert.equal(t('冻结时间'), 'Frozen at')
    assert.equal(t('封禁状态暂不可用'), 'Ban status unavailable')
    assert.equal(t('禁言状态暂不可用'), 'Mute status unavailable')
    assert.equal(t('刷新处罚记录'), 'Refresh punishment records')
    setLocale('zh_HK')
    assert.equal(t('已冻结'), '已凍結')
    assert.equal(t('等待恢复验证'), '等待恢復驗證')
    assert.equal(t('管理员锁定'), '管理員鎖定')
    assert.equal(t('冻结时间'), '凍結時間')
    assert.equal(t('封禁状态暂不可用'), '封禁狀態暫不可用')
    assert.equal(t('禁言状态暂不可用'), '禁言狀態暫不可用')
    assert.equal(t('刷新处罚记录'), '重新整理處罰記錄')
  } finally { setLocale('zh_CN') }
})
