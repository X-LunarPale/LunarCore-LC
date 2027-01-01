import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'
import { parse } from '@vue/compiler-sfc'
import { computed, nextTick, ref, watch } from 'vue'

const source = readFileSync(new URL('../src/components/menu/ServerMenu.vue', import.meta.url), 'utf8')
const setup = parse(source).descriptor.scriptSetup.content.replace(/^import .*$/gm, '')

async function editor() {
  const button = { slot: 0, name: 'Travel', material: 'CHEST', command: '', submenu: '' }
  const menu = {
    title: 'Menu', rows: 1, items: [{ ...button }],
    submenus: [{ id: 'travel', title: 'Travel', rows: 2, items: [{ ...button, slot: 8, command: 'spawn' }] }]
  }
  const deps = {
    computed, ref, watch, onMounted() {}, onBeforeRouteUpdate() {}, onBeforeRouteLeave() {},
    t: key => key, requireSuccess: result => result, ElMessage: { success() {} },
    api: { post: async (_, body) => JSON.parse(JSON.stringify(body)) }
  }
  const create = new Function(...Object.keys(deps), setup + `
    return { accept, setAction, actionMode, item, page, switchPage, operation, dragging,
      resize, select, selected, isBackSlot, save, dirty, error, add, clear, reset }
  `)
  const vm = create(...Object.values(deps))
  vm.accept(menu)
  await nextTick()
  return vm
}

test('player command mode stays editable while a command is blank', async () => {
  const vm = await editor()
  vm.setAction('command')
  await nextTick()
  assert.equal(vm.actionMode.value, 'command')
  vm.item.value.command = 'home'
  await nextTick()
  vm.item.value.command = ''
  await nextTick()
  assert.equal(vm.actionMode.value, 'command')
  vm.item.value.command = 'spawn'
  vm.setAction('submenu')
  assert.equal(vm.item.value.command, '')
  assert.equal(vm.item.value.submenu, 'travel')
  vm.setAction('display')
  assert.equal(vm.item.value.submenu, '')
})

test('submenu reserves its last slot and cancels moves across pages', async () => {
  const vm = await editor()
  vm.operation.value = 'move'
  vm.dragging.value = 0
  vm.switchPage('travel')
  await nextTick()
  assert.equal(vm.operation.value, '')
  assert.equal(vm.dragging.value, null)
  assert.equal(vm.actionMode.value, 'command')
  vm.resize(1)
  assert.equal(vm.page.value.rows, 2)
  vm.select(17)
  assert.equal(vm.isBackSlot.value, true)
  vm.add()
  vm.clear()
  assert.deepEqual(vm.page.value.items.map(i => i.slot), [8])
})

test('saving a submenu keeps the selection and undo returns to the main menu', async () => {
  const vm = await editor()
  vm.switchPage('travel')
  vm.item.value.command = 'home'
  await vm.save()
  assert.equal(vm.error.value, '')
  assert.equal(vm.page.value.id, 'travel')
  assert.equal(vm.selected.value, 8)
  assert.equal(vm.item.value.command, 'home')
  assert.equal(vm.dirty.value, false)
  vm.clear()
  vm.reset()
  assert.equal(vm.page.value.title, 'Menu')
  assert.equal(vm.selected.value, 0)
  vm.switchPage('travel')
  assert.equal(vm.item.value.command, 'home')
})
