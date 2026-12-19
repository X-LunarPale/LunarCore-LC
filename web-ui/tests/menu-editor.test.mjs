import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { test } from 'node:test'
import { parse, compileScript } from '@vue/compiler-sfc'
import * as vue from 'vue'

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

async function mount(context) {
  const source = await readFile(new URL('../src/components/menu/ServerMenu.vue', import.meta.url), 'utf8')
  const { descriptor } = parse(source)
  const script = compileScript(descriptor, { id: 'menu-editor', genDefaultAs: '__component' })
  const messages = { success: [], error: [] }
  const menu = {
    title: 'Main', rows: 1,
    items: [{ slot: 0, material: 'CHEST', name: 'Travel', lore: '', command: 'spawn', submenu: '' }],
    placeholder: { enabled: true, material: 'GRAY_STAINED_GLASS_PANE', name: ' ', lore: '' },
    backButton: { material: 'ARROW', name: 'Back', lore: '' },
    submenus: []
  }
  const api = {
    get: async () => ({ ok: true, layout: structuredClone(menu), materials: ['CHEST', 'ARROW'] }),
    post: async (_, body) => ({ ok: true, ...structuredClone(body) })
  }
  const message = { success: text => messages.success.push(text) }
  const scope = {
    ...vue,
    onBeforeRouteLeave() {},
    onBeforeRouteUpdate() {},
    ElMessage: message,
    ElMessageBox: { confirm: async () => true },
    api,
    t: key => key,
    requireSuccess: value => value,
    InventoryItemIcon: {},
    materialName: value => value,
    ArrowRightLeft: {}, Check: {}, Copy: {}, Package: {}, Plus: {}, RotateCcw: {}, Save: {}, Trash2: {}, X: {}
  }
  const imports = Object.keys(script.imports)
  for (const name of imports) assert.ok(Object.hasOwn(scope, name), `Missing import: ${name}`)
  const component = new Function(...imports, `${script.content.replace(/^import .*$/gm, '')};return __component`)(...imports.map(name => scope[name]))
  component.render = () => null
  const app = renderer.createApp(component)
  app.mount({ children: [] })
  context.after(() => app.unmount())
  for (let i = 0; i < 8; i++) await Promise.resolve()
  await vue.nextTick()
  return { state: app._instance.setupState, messages }
}

test('submenu edits target a second-level page and preserve the automatic back slot', async context => {
  const { state } = await mount(context)
  state.addSubmenu()
  const submenu = state.layout.submenus[0]
  assert.equal(state.activeSubmenu, submenu.id)
  assert.equal(state.page.title, '新建二级菜单')
  state.add()
  assert.equal(state.page.items[0].slot, 0)
  assert.equal(state.slots[submenu.rows * 9 - 1].__back, true)
  assert.equal(state.valid, true)
})

test('submenu action clears command and deleting a submenu clears root links', async context => {
  const { state } = await mount(context)
  state.addSubmenu()
  const id = state.layout.submenus[0].id
  state.activeSubmenu = ''
  state.selected = 0
  state.actionMode = 'submenu'
  assert.equal(state.layout.items[0].submenu, id)
  assert.equal(state.layout.items[0].command, '')
  state.activeSubmenu = id
  await state.removeSubmenu()
  assert.equal(state.layout.submenus.length, 0)
  assert.equal(state.layout.items[0].submenu, '')
  assert.equal(state.activeSubmenu, '')
})
