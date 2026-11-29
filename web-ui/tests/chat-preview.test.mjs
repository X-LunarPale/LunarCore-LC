import test from 'node:test'
import assert from 'node:assert/strict'
import { chatPreview, nameplatePreview } from '../src/components/chat/chat-preview.js'
import { parseMinecraftText } from '../src/components/text-preview/minecraft-text.js'

const plain = text => parseMinecraftText(text).segments.map(segment => segment.text).join('')
test('chat preview follows world title player order with custom colors', () => {
  const rendered = chatPreview('<aqua>[{world}]</aqua> {title} <displayname> » <message>', {
    world: 'survival', worldName: '生存世界', color: '#12ab34', title: '&6[旅行者]', player: 'Steve', message: '你好'
  })
  assert.equal(plain(rendered), '[生存世界] [旅行者] Steve » 你好')
  assert.ok(parseMinecraftText(rendered).segments.some(segment => segment.text === '生存世界' && segment.style.color === '#12ab34'))
})
test('chat preview removes nested interactive tag attributes and preserves visible name', () => {
  const format = "<hover:show_text:'<white>点击私聊 {player}'><click:suggest_command:'/msg {player} '><white><displayname></white></click></hover> <message>"
  const output = chatPreview(format, { player: 'Steve', message: '<red>literal' })
  assert.equal(plain(output), 'Steve <red>literal')
  assert.deepEqual(parseMinecraftText(output).warnings, [])
})
test('TAB PAPI title token and empty title have matching previews', () => {
  assert.equal(plain(chatPreview('%playerTitle_use% {player}', { title: '&b[先锋]', player: 'Steve' })), '[先锋] Steve')
  assert.equal(plain(chatPreview('{title} {player}', { showTitle: false, player: 'Steve' })), 'Steve')
  assert.equal(plain(chatPreview('{title} {player}', { title: '', player: 'Steve' })), 'Steve')
})
test('legacy title color remains scoped to title in chat and TAB previews', () => {
  for (const format of ['{title} {player}', '<aqua>[{world}]</aqua> {title} <displayname> » <message>']) {
    const output = parseMinecraftText(chatPreview(format, { title: '&d[探索者]', player: 'Steve', message: 'hello' }))
    assert.equal(output.segments.find(segment => segment.text.includes('[探索者]')).style.color, '#ff55ff')
    assert.notEqual(output.segments.find(segment => segment.text.includes('Steve')).style.color, '#ff55ff')
    assert.notEqual(output.segments.find(segment => segment.text.includes('hello'))?.style.color, '#ff55ff')
  }
})
test('world and player values remain literal instead of becoming preview markup', () => {
  assert.equal(plain(chatPreview('{world} {player}', { worldName: '<red>世界', player: '<click:test>', showTitle: false })), '<red>世界 <click:test>')
})
test('world brackets share the configured world color and retain the raw world name', () => {
  const output = chatPreview('{world} {world_name}', {
    world: 'survival', worldName: '生存世界', color: '#12ab34', worldBrackets: true
  })
  assert.equal(plain(output), '[生存世界] survival')
  assert.equal(parseMinecraftText(output).segments.find(segment => segment.text === '[生存世界]').style.color, '#12ab34')
})
test('nameplate preview keeps the title above the literal player name independently of chat titles', () => {
  const output = nameplatePreview('&6[旅行者]', '<red>Steve')
  assert.equal(plain(output), '[旅行者]\n<red>Steve')
  assert.equal(parseMinecraftText(output).segments.find(segment => segment.text.includes('[旅行者]')).style.color, '#ffaa00')
  assert.equal(plain(chatPreview('{title}<displayname>', { showTitle: false })), 'Steve')
  for (const title of ['', '&7未佩戴', 'none', '%playerTitle_use%']) {
    assert.equal(plain(nameplatePreview(title, 'Steve')), 'Steve')
    assert.equal(plain(chatPreview('{title} {player}', { title })), 'Steve')
  }
})

test('creator slots render in purple and disappear for unverified players', () => {
  for (const slot of ['{creator}', '<creator>', '%lc_creator_badge%']) {
    const format = `{world} ${slot} {player}`
    const preview = chatPreview(format, { creator: '[认证创作者]' })
    assert.equal(plain(preview), 'world [认证创作者] Steve')
    assert.equal(parseMinecraftText(preview).segments.find(segment => segment.text === '[认证创作者]').style.color, '#b084ff')
    assert.equal(plain(chatPreview(format)), 'world Steve')
  }
  const legacy = "<click:suggest_command:'/msg {player} '><displayname></click> <message>"
  assert.equal(plain(chatPreview(legacy, { creator: '[创作者]', message: '你好' })), '[创作者] Steve 你好')
})
