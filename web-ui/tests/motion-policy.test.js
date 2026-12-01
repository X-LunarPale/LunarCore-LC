import assert from 'node:assert/strict'
import { test } from 'node:test'
import { evaluateMotionPolicy, watchMotionPolicy } from '../src/utils/motion-policy.js'

test('motion adapts to accessibility, low memory, low CPU and data saver without changing saved preferences', () => {
  const normal = { hardwareConcurrency: 8, deviceMemory: 8 }
  assert.deepEqual(evaluateMotionPolicy(normal), { reducedMotion: false, heavyEffectsAllowed: true })
  for (const navigator of [{ hardwareConcurrency: 2 }, { deviceMemory: 1 }, { connection: { saveData: true } }]) {
    assert.deepEqual(evaluateMotionPolicy(navigator), { reducedMotion: true, heavyEffectsAllowed: false })
  }
  assert.deepEqual(evaluateMotionPolicy(normal, true), { reducedMotion: true, heavyEffectsAllowed: false })
  assert.deepEqual(evaluateMotionPolicy(normal, false, true), { reducedMotion: false, heavyEffectsAllowed: false })
  assert.deepEqual(evaluateMotionPolicy(), { reducedMotion: false, heavyEffectsAllowed: true })
})

test('OS and connection changes update the active policy, and unmount detaches listeners', () => {
  const reduce = Object.assign(new EventTarget(), { matches: false })
  const transparency = Object.assign(new EventTarget(), { matches: false })
  const connection = Object.assign(new EventTarget(), { saveData: false })
  const snapshots = []
  const stop = watchMotionPolicy({
    navigator: { hardwareConcurrency: 8, deviceMemory: 8, connection },
    window: { matchMedia: query => query.includes('transparency') ? transparency : reduce }
  }, value => snapshots.push(value))
  assert.equal(snapshots.at(-1).heavyEffectsAllowed, true)
  reduce.matches = true
  reduce.dispatchEvent(new Event('change'))
  assert.equal(snapshots.at(-1).reducedMotion, true)
  reduce.matches = false
  connection.saveData = true
  connection.dispatchEvent(new Event('change'))
  assert.equal(snapshots.at(-1).heavyEffectsAllowed, false)
  connection.saveData = false
  connection.dispatchEvent(new Event('change'))
  assert.equal(snapshots.at(-1).reducedMotion, false)
  stop()
  const count = snapshots.length
  reduce.dispatchEvent(new Event('change'))
  connection.dispatchEvent(new Event('change'))
  assert.equal(snapshots.length, count)
})
