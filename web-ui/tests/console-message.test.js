import test from 'node:test'
import assert from 'node:assert/strict'
import { formatConsoleMessage } from '../src/utils/console-message.js'

test('legacy plugin codes retain their colors without interrupting visible text', () => {
  const { text, segments } = formatConsoleMessage('\u00a7bTag &lName\u00a7r — &cError')
  assert.equal(text, 'Tag Name — Error')
  assert.deepEqual(segments, [
    { text: 'Tag ', style: { color: '#55ffff' } },
    { text: 'Name', style: { color: '#55ffff', fontWeight: '700' } },
    { text: ' — ', style: {} },
    { text: 'Error', style: { color: '#ff5555' } }
  ])
})

test('legacy RGB and ANSI palette, indexed and RGB colors render together', () => {
  const { segments } = formatConsoleMessage(
    '\u00a7#12ab34A&x&6&4&A&2&F&0B\u001b[31;1mC\u001b[22;38;5;46mD\u001b[38;2;18;52;86mE\u001b[38:2::171:205:239mF\u001b[mG'
  )
  assert.deepEqual(segments, [
    { text: 'A', style: { color: '#12ab34' } },
    { text: 'B', style: { color: '#64a2f0' } },
    { text: 'C', style: { color: '#f87171', fontWeight: '700' } },
    { text: 'D', style: { color: '#00ff00' } },
    { text: 'E', style: { color: '#123456' } },
    { text: 'F', style: { color: '#abcdef' } },
    { text: 'G', style: {} }
  ])
})

test('ANSI decorations, backgrounds and terminal controls do not carry past resets', () => {
  const { text, segments } = formatConsoleMessage('\u001b[48:5:240;3;4;9mA\u001b[?25l\u001b[23;24;29;49mB')
  assert.equal(text, 'AB')
  assert.deepEqual(segments, [
    { text: 'A', style: { backgroundColor: '#585858', fontStyle: 'italic', textDecorationLine: 'underline line-through' } },
    { text: 'B', style: {} }
  ])
})

test('plain messages, markup and URL query keys remain literal', () => {
  const plain = '<red><img src=x> &amp; https://example.test/?x=1&color=2'
  assert.deepEqual(formatConsoleMessage(plain), { text: plain, segments: null })
  const { text, segments } = formatConsoleMessage('&a=1 &aGreen')
  assert.equal(text, '&a=1 Green')
  assert.equal(segments[1].style.color, '#55ff55')
})
