import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { test } from 'node:test'
import { compileScript, parse } from '@vue/compiler-sfc'
import * as vue from 'vue'
import * as inventory from '../src/components/inventory/inventory.js'
import * as schedules from '../src/components/teleport/schedule.js'
import { requireSuccess } from '../src/utils/panel.js'
import { t } from '../src/i18n.js'
import materialIds from '../src/components/inventory/material-ids.json' with { type: 'json' }

const renderer = vue.createRenderer({
  createElement: type => ({ type, children: [] }),
  createText: text => ({ text }),
  createComment: text => ({ text }),
  insert(node, parent) { node.parent = parent; parent.children.push(node) },
  remove(node) { node.parent?.children.splice(node.parent.children.indexOf(node), 1) },
  setText(node, text) { node.text = text },
  setElementText(node, text) { node.text = text },
  parentNode: node => node.parent,
  nextSibling: () => null,
  patchProp() {}
})

async function settle() {
  for (let index = 0; index < 12; index++) await Promise.resolve()
  await vue.nextTick()
}

function snapshot(name = 'Luna', revision = 'slot-v1') {
  return {
    player: { uuid: name, name, online: true },
    revision: 'snapshot-v1',
    slots: Array.from({ length: 41 }, (_, slot) => slot === 0 ? {
      slot, revision, empty: false, type: 'DIAMOND_SWORD', amount: 1, maxStackSize: 1,
      displayName: '<aqua>Blade', displayNameFormat: 'minimessage', damage: 5, maxDurability: 1561,
      enchantments: [{ key: 'minecraft:sharpness', level: 5 }], customData: { owner: name }
    } : { slot, revision: 'empty', empty: true }),
    enchantments: [
      { key: 'minecraft:sharpness', name: 'Sharpness', maxLevel: 5, conflicts: ['minecraft:smite'] },
      { key: 'minecraft:smite', name: 'Smite', maxLevel: 5, conflicts: ['minecraft:sharpness'] }
    ]
  }
}

async function environment(context, filename = 'inventory/InventoryManager', properties = { modelValue: true, player: { uuid: 'Luna', name: 'Luna' } }, initial = snapshot()) {
  globalThis.window = new EventTarget()
  const calls = [], notices = [], confirmations = [], guards = {}
  const permissions = vue.reactive(new Set(['core.players.inventory.view', 'core.players.inventory.manage', 'teleport.manage']))
  const api = {
    get: async path => { calls.push(['get', path]); return structuredClone(initial) },
    post: async (path, body) => { calls.push(['post', path, body]); return { ...structuredClone(initial), ok: true } }
  }
  const messageBox = { confirm: async (...args) => { confirmations.push(args); return true } }
  const source = await readFile(new URL(`../src/components/${filename}.vue`, import.meta.url), 'utf8')
  const { descriptor } = parse(source)
  const script = compileScript(descriptor, { id: 'workflow', genDefaultAs: '__component' })
  const scope = {
    ...vue, ...inventory, ...schedules, t, api, requireSuccess, materialIds,
    useAuth: () => ({ can: permission => permissions.has(permission) }),
    ElMessageBox: messageBox,
    ElMessage: { success: text => notices.push(text) },
    onBeforeRouteLeave: callback => { guards.leave = callback },
    onBeforeRouteUpdate: callback => { guards.update = callback },
    MinecraftTextPreview: {}, InventoryItemIcon: {}
  }
  const imports = Object.keys(script.imports)
  for (const name of imports) assert.ok(Object.hasOwn(scope, name), `Missing import: ${name}`)
  const definition = new Function(...imports, `${script.content.replace(/^import .*$/gm, '')};return __component`)(...imports.map(name => scope[name]))
  definition.render = () => null
  const props = vue.reactive(properties)
  const app = renderer.createApp({ setup: () => () => vue.h(definition, props) })
  app.mount({ children: [] })
  context.after(() => app.unmount())
  await settle()
  return { props, state: app._instance.subTree.component.setupState, api, calls, notices, confirmations, guards, permissions, messageBox }
}

test('all 41 inventory slots retain the Minecraft equipment and hotbar mapping', () => {
  const slots = inventory.INVENTORY_GROUPS.flatMap(group => group.slots)
  assert.equal(new Set(slots).size, 41)
  assert.deepEqual([...slots].sort((a, b) => a - b), Array.from({ length: 41 }, (_, index) => index))
  assert.deepEqual(inventory.INVENTORY_GROUPS[0].slots, [39, 38, 37, 36, 40])
})

test('inventory icons follow the selected material and fall back for unknown IDs', async context => {
  const env = await environment(context, 'inventory/InventoryItemIcon', { type: 'minecraft:diamond_sword', size: 32 })
  const sword = env.state.position
  assert.ok(sword)
  env.props.type = 'DIAMOND_SWORD'
  await settle()
  assert.deepEqual(env.state.position, sword)
  env.props.type = 'minecraft:stone'
  await settle()
  assert.ok(env.state.position)
  assert.notEqual(env.state.position.backgroundPosition, sword.backgroundPosition)
  env.props.type = 'custom:stone'
  await settle()
  assert.equal(env.state.position, null)
})

test('inventory names match the server length limit and untranslated enchantments use readable keys', () => {
  const item = snapshot().slots[0]
  const draft = inventory.itemDraft(item)
  draft.displayName = 'x'.repeat(1024)
  assert.deepEqual(inventory.draftErrors(draft, item, snapshot().enchantments), [])
  draft.displayName += 'x'
  assert.ok(inventory.draftErrors(draft, item, snapshot().enchantments).includes('物品名称过长'))
  assert.equal(inventory.enchantmentName({ name: 'enchantment.minecraft.fire_aspect', key: 'minecraft:fire_aspect' }), 'fire aspect')
})

test('search counts matching stacks once and preserves the selected draft', async context => {
  const initial = snapshot()
  initial.slots[0].plainDisplayName = '月光之刃'
  initial.slots[40] = { slot: 40, empty: false, type: 'minecraft:diamond', amount: 12 }
  const { state, props } = await environment(context, undefined, undefined, initial)
  state.draft.displayName = 'unsaved'
  state.search = ' DIAMOND '
  assert.deepEqual([...state.results.matches], [0, 40])
  assert.equal(state.results.amount, 13)
  for (const query of ['Diamond Sword', '月光', 'sharpness']) {
    state.search = query
    assert.deepEqual([...state.results.matches], [0])
  }
  state.search = 'no such material'
  assert.equal(state.results.amount, 0)
  assert.equal(state.selectedSlot, 0)
  assert.equal(state.draft.displayName, 'unsaved')
  props.modelValue = false
  await settle()
  assert.equal(state.results, null)
})

test('saving a named, level-255 item sends only editable fields and the selected slot revision', async context => {
  const env = await environment(context)
  assert.equal(env.state.selectedSlot, 0)
  assert.equal(env.state.dirty, false)
  env.state.draft.displayName = '&bRestored blade'
  env.state.draft.displayNameFormat = 'legacy'
  env.state.draft.enchantments[0].level = 255
  assert.equal(env.state.unusualEnchantments.length, 1)
  await env.state.save()
  const posts = env.calls.filter(call => call[0] === 'post')
  assert.equal(posts.length, 1)
  assert.equal(posts[0][1], '/api/players/Luna/inventory/0')
  assert.deepEqual(posts[0][2], {
    displayName: '&bRestored blade', displayNameFormat: 'legacy', amount: 1, damage: 5,
    enchantments: [{ key: 'minecraft:sharpness', level: 255 }], revision: 'slot-v1', confirmed: true
  })
  assert.equal(Object.hasOwn(posts[0][2], 'customData'), false)
  assert.equal(Object.hasOwn(posts[0][2], 'type'), false)
  assert.equal(env.state.snapshot.slots[0].customData.owner, 'Luna')
  assert.equal(env.confirmations.length, 1)
  assert.equal(env.notices.length, 1)
})

test('read-only permission and invalid or conflicting item data block writes', async context => {
  const env = await environment(context)
  env.permissions.delete('core.players.inventory.manage')
  env.state.draft.displayName = 'Changed'
  await env.state.save()
  assert.equal(env.calls.filter(call => call[0] === 'post').length, 0)
  env.permissions.add('core.players.inventory.manage')
  env.state.draft.enchantments.push({ key: 'minecraft:smite', level: 1 })
  assert.ok(env.state.validation.includes('已选附魔存在冲突'))
  await env.state.save()
  env.state.draft.enchantments.pop()
  env.state.draft.enchantments[0].level = 256
  await env.state.save()
  assert.equal(env.calls.filter(call => call[0] === 'post').length, 0)
  assert.equal(env.confirmations.length, 0)
})

test('cancelled discard keeps the selected item draft and blocks leaving the page', async context => {
  const env = await environment(context)
  env.state.draft.displayName = 'Unsaved'
  env.messageBox.confirm = async () => { throw new Error('cancel') }
  await env.state.selectSlot(1)
  assert.equal(env.state.selectedSlot, 0)
  assert.equal(env.state.draft.displayName, 'Unsaved')
  assert.equal(await env.guards.leave(), false)
  env.messageBox.confirm = async () => true
  await env.state.selectSlot(1)
  assert.equal(env.state.selectedSlot, 1)
  assert.equal(env.state.selected.empty, true)
  assert.equal(env.state.dirty, false)
})

test('a changed live inventory requires refresh and cannot silently overwrite the item', async context => {
  const env = await environment(context)
  env.state.draft.displayName = 'Changed'
  env.api.post = async (path, body) => {
    env.calls.push(['post', path, body])
    throw Object.assign(new Error('Conflict'), { status: 409 })
  }
  await env.state.save()
  assert.equal(env.state.stale, true)
  assert.match(env.state.error, /背包已发生变化/)
  await env.state.save()
  assert.equal(env.calls.filter(call => call[0] === 'post').length, 1)
  env.api.get = async () => snapshot('Luna', 'slot-v2')
  await env.state.load(false)
  assert.equal(env.state.stale, false)
  assert.equal(env.state.selected.revision, 'slot-v2')
  assert.equal(env.state.dirty, false)
})

test('rapid save clicks share one pending confirmation and create only one write', async context => {
  const env = await environment(context)
  let confirm
  env.messageBox.confirm = () => new Promise(resolve => { confirm = resolve })
  env.state.draft.displayName = 'Changed'
  const first = env.state.save()
  const second = env.state.save()
  assert.equal(env.state.saving, true)
  confirm(true)
  await Promise.all([first, second])
  assert.equal(env.calls.filter(call => call[0] === 'post').length, 1)
})

test('an old player inventory response cannot replace a newer opened player', async context => {
  const env = await environment(context)
  let resolveOld
  env.api.get = path => path.includes('Old') ? new Promise(resolve => { resolveOld = resolve }) : Promise.resolve(snapshot('New'))
  env.props.player = { uuid: 'Old', name: 'Old' }
  await settle()
  env.props.player = { uuid: 'New', name: 'New' }
  await settle()
  resolveOld(snapshot('Old'))
  await settle()
  assert.equal(env.state.snapshot.player.name, 'New')
  assert.equal(env.state.loading, false)
})

test('a slow read can be closed or navigated away from without waiting for the network', async context => {
  const env = await environment(context)
  let complete
  env.api.get = () => new Promise(resolve => { complete = resolve })
  const reading = env.state.load(false)
  assert.equal(env.state.loading, true)
  assert.equal(await env.guards.leave(), true)
  let closed = false
  await env.state.beforeClose(() => { closed = true })
  assert.equal(closed, true)
  env.props.modelValue = false
  await settle()
  complete(snapshot('Late'))
  await reading
  assert.equal(env.state.snapshot, null)
})

test('RTP schedules preserve midnight and overnight periods, validate before saving, and defer loading until visible', async context => {
  const initial = { items: [{ world: 'extreme', npc_schedule_enabled: true, npc_schedule_timezone: 'Asia/Hong_Kong', npc_schedule_periods: ['00:00-24:00'], npc_open: true }] }
  const env = await environment(context, 'teleport/TeleportRtpSchedule', { active: false }, initial)
  assert.equal(env.calls.length, 0)
  env.props.active = true
  await settle()
  assert.equal(env.state.draft.periods[0].midnight, true)
  assert.deepEqual(schedules.schedulePayload(env.state.draft).npc_schedule_periods, ['00:00-24:00'])
  env.state.draft.periods = [{ start: '22:00', end: '04:00', midnight: false }]
  env.api.post = async (path, body) => {
    env.calls.push(['post', path, body])
    Object.assign(initial.items[0], body)
    return { ok: true }
  }
  await env.state.save()
  assert.deepEqual(env.calls.find(call => call[0] === 'post'), ['post', '/api/ext/teleport/rtp/extreme/edit', {
    npc_schedule_enabled: true, npc_schedule_timezone: 'Asia/Hong_Kong', npc_schedule_periods: ['22:00-04:00']
  }])
  assert.equal(env.state.dirty, false)
  env.state.draft.periods = []
  assert.ok(env.state.validation.includes('请至少添加一个开放时间段'))
  await env.state.save()
  assert.equal(env.calls.filter(call => call[0] === 'post').length, 1)
})

test('RTP schedule errors leave saved server settings and the unsaved draft intact', async context => {
  const initial = { items: [{ world: 'first', npc_schedule_enabled: false, npc_schedule_periods: [] }, { world: 'second', npc_schedule_enabled: false, npc_schedule_periods: [] }] }
  const env = await environment(context, 'teleport/TeleportRtpSchedule', { active: true }, initial)
  env.state.draft.enabled = true
  env.state.draft.periods.push({ start: '08:00', end: '18:00', midnight: false })
  env.api.post = async () => { throw new Error('Failed') }
  await env.state.save()
  assert.equal(env.state.error, 'Failed')
  assert.equal(env.state.dirty, true)
  assert.equal(env.state.selected.npc_schedule_enabled, false)
  env.messageBox.confirm = async () => { throw new Error('cancel') }
  await env.state.selectWorld('second')
  assert.equal(env.state.world, 'first')
  assert.equal(await env.guards.leave(), false)
})
