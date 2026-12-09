import { NAMED_COLORS } from '../components/text-preview/minecraft-text.js'

const MINECRAFT_COLORS = Object.values(NAMED_COLORS)
const ANSI_COLORS = [
  '#232830', '#f87171', '#74d99f', '#fbbf24', '#7ca9f1', '#d991ef', '#65d7e4', '#dce1e8',
  '#a0aab8', '#ff9097', '#a0efb7', '#ffdf86', '#a0c4ff', '#edafff', '#99edf5', '#ffffff'
]
const MINECRAFT_STYLES = {
  l: { fontWeight: '700' },
  m: { strike: true },
  n: { underline: true },
  o: { fontStyle: 'italic' }
}
const ANSI_STYLES = {
  1: { fontWeight: '700' },
  3: { fontStyle: 'italic' },
  4: { underline: true },
  9: { strike: true }
}
const ANSI_RESETS = { 22: 'fontWeight', 23: 'fontStyle', 24: 'underline', 29: 'strike', 39: 'color', 49: 'backgroundColor' }
const DEFAULT_STYLE = Object.freeze({})
// Match terminal codes before legacy codes, and leave ampersands in query keys and entities.
const CODES = /\u001b\[([0-9;:]*)m|\u001b\[[0-?]*[ -/]*[@-~]|(&[a-z][\w.-]*(?==)|&[a-z][a-z\d]+;|&#(?:\d+|x[0-9a-f]+);)|[&\u00a7](x(?:[&\u00a7][0-9a-f]){6}|#[0-9a-f]{6}|[0-9a-fk-or])/gi

function rgb(channels) {
  return '#' + channels.map(channel => channel.toString(16).padStart(2, '0')).join('')
}

function extendedColor(mode, values) {
  if (values.some(value => !/^\d+$/.test(value) || Number(value) > 255)) return
  const channels = values.map(Number)
  if (mode === '2' && channels.length === 3) return rgb(channels)
  if (mode !== '5' || channels.length !== 1) return
  const index = channels[0]
  if (index < 16) return ANSI_COLORS[index]
  if (index >= 232) return rgb(Array(3).fill(8 + (index - 232) * 10))
  const cube = index - 16
  const levels = [0, 95, 135, 175, 215, 255]
  return rgb([levels[Math.floor(cube / 36)], levels[Math.floor(cube / 6) % 6], levels[cube % 6]])
}

function ansiColorIndex(code) {
  if (code >= 30 && code <= 37) return code - 30
  if (code >= 40 && code <= 47) return code - 40
  if (code >= 90 && code <= 97) return code - 82
  if (code >= 100 && code <= 107) return code - 92
  return -1
}

function applyAnsi(parameters, previous) {
  const codes = parameters.split(';')
  let style = { ...previous }
  for (let index = 0; index < codes.length; index++) {
    const [command, ...group] = codes[index].split(':')
    const code = Number(command)
    if (code === 0) {
      style = {}
    } else if (code === 38 || code === 48) {
      const inline = group.length > 0
      const mode = inline ? group[0] : codes[++index]
      const count = mode === '2' ? 3 : mode === '5' ? 1 : 0
      // The colon form may include a color-space field before the RGB channels.
      const values = inline
        ? group.slice(mode === '2' && group.length === 5 ? 2 : 1)
        : codes.slice(index + 1, index + count + 1)
      if (!inline) index += count
      const color = extendedColor(mode, values)
      if (color) style[code === 38 ? 'color' : 'backgroundColor'] = color
    } else if (Object.hasOwn(ANSI_STYLES, code)) {
      Object.assign(style, ANSI_STYLES[code])
    } else if (Object.hasOwn(ANSI_RESETS, code)) {
      delete style[ANSI_RESETS[code]]
    } else {
      const color = ANSI_COLORS[ansiColorIndex(code)]
      if (color) style[code >= 100 || (code >= 40 && code < 50) ? 'backgroundColor' : 'color'] = color
    }
  }
  return style
}

function applyMinecraft(code, previous) {
  if (code.startsWith('#')) return { color: code }
  if (code.startsWith('x')) return { color: '#' + code.slice(1).replace(/[&\u00a7]/g, '') }
  if (code === 'r') return DEFAULT_STYLE
  const color = MINECRAFT_COLORS[parseInt(code, 16)]
  if (color) return { color }
  if (Object.hasOwn(MINECRAFT_STYLES, code)) return { ...previous, ...MINECRAFT_STYLES[code] }
  return previous
}

function cssFor(style) {
  const { underline, strike, ...css } = style
  if (underline || strike) css.textDecorationLine = [underline && 'underline', strike && 'line-through'].filter(Boolean).join(' ')
  return css
}

export function formatConsoleMessage(message) {
  let style = DEFAULT_STYLE
  let offset = 0
  let text = ''
  const segments = []
  function append(value) {
    if (!value) return
    text += value
    segments.push({ text: value, style: cssFor(style) })
  }
  for (const match of message.matchAll(CODES)) {
    const [token, ansi, literal, minecraft] = match
    if (literal) continue
    append(message.slice(offset, match.index))
    offset = match.index + token.length
    if (ansi !== undefined) style = applyAnsi(ansi, style)
    if (minecraft) style = applyMinecraft(minecraft.toLowerCase(), style)
  }
  if (!offset) return { text: message, segments: null }
  append(message.slice(offset))
  return { text, segments: segments.length ? segments : null }
}
