import { parseMinecraftText } from '../text-preview/minecraft-text.js'

const literal = value => String(value ?? '').replaceAll('\\', '\\\\').replaceAll('<', '\\<')
const creatorSlot = /\{creator\}|<creator>|%lc_creator_badge%/gi
function titleText(value) {
  const parsed = parseMinecraftText(value, {}, { legacy: true })
  const plain = parsed.segments.map(segment => segment.text).join('').trim()
  if (!plain || ['未佩戴', '未装备', '无称号', 'none'].includes(plain) || /%[A-Za-z0-9_.:-]+%/.test(plain)) return ''
  return parsed.segments.map(segment => {
    const tags = []
    if (segment.style.color) tags.push(segment.style.color)
    if (segment.style.fontWeight) tags.push('bold')
    if (segment.style.fontStyle) tags.push('italic')
    if (segment.style.textDecorationLine?.includes('underline')) tags.push('underlined')
    if (segment.style.textDecorationLine?.includes('line-through')) tags.push('strikethrough')
    return tags.map(tag => `<${tag}>`).join('') + literal(segment.text) + tags.toReversed().map(tag => `</${tag}>`).join('')
  }).join('')
}

// Remove interaction tags while retaining their visible children.
function visibleTemplate(input) {
  let result = ''
  for (let index = 0; index < input.length;) {
    if (input[index] !== '<') { result += input[index++]; continue }
    let end = index + 1, quote = ''
    for (; end < input.length; end++) {
      const char = input[end]
      if (char === '\\') { end++; continue }
      if (quote) { if (char === quote) quote = '' }
      else if (char === '"' || char === "'") quote = char
      else if (char === '>') break
    }
    if (end === input.length) { result += input.slice(index); break }
    const tag = input.slice(index + 1, end)
    if (!/^\/?(?:hover|click|insertion|insert|font)(?::|$)/i.test(tag)) result += input.slice(index, end + 1)
    index = end + 1
  }
  return result
}

export function nameplatePreview(title, player = 'Steve') {
  const rendered = titleText(title)
  return rendered ? `${rendered}\n<white>${literal(player)}</white>` : `<white>${literal(player)}</white>`
}

export function chatPreview(format, { world = 'world', worldName = world, worldBrackets = false, color = '#55ffff', player = 'Steve', title = '&6[旅行者]', creator = '', message = '大家好，今天一起探险吗？', titlePlaceholder = '%playerTitle_use%', showTitle = true } = {}) {
  let template = visibleTemplate(String(format || ''))
  for (const token of [titlePlaceholder, '%playerTitle_use%', '%lc_playertitle_current%', '%lc_titles_title%']) {
    if (token) template = template.replaceAll(token, '{title}')
  }
  const worldColor = /^#[0-9a-f]{6}$/i.test(color) || /^[a-z_]+$/.test(color) ? color : '#55ffff'
  const renderedTitle = showTitle ? titleText(title) : ''
  const creatorPrefix = String(creator ?? '').trim()
  const renderedCreator = creatorPrefix ? `<#b084ff>${literal(creatorPrefix)}</#b084ff>` : ''
  template = template.replace(creatorSlot, '{creator}')
  if (!renderedCreator) template = template.replace(/\{creator}[ \t]*/g, '')
  else if (!template.includes('{creator}')) template = template.replace(/<displayname>|\{player}|<player_name>/i, '{creator} $&')
  const replacements = {
    world: `<${worldColor}>${literal(worldBrackets ? `[${worldName}]` : worldName)}</${worldColor}>`,
    world_name: literal(world), title: renderedTitle, creator: renderedCreator, player: literal(player), player_name: literal(player),
    displayname: literal(player), message: literal(message)
  }
  if (!renderedTitle) template = template.replace(/(?:\{title}|<title>)\s*/g, '')
  return template.replace(/\{(world|world_name|title|creator|player|displayname|message)}|<(world|title|displayname|message|player_name)>/g,
    (_, curly, tag) => replacements[curly || tag])
}
