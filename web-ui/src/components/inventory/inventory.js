export const INVENTORY_GROUPS = [
  { id: 'equipment', label: '装备与副手', slots: [39, 38, 37, 36, 40] },
  { id: 'main', label: '主背包', slots: Array.from({ length: 27 }, (_, index) => index + 9) },
  { id: 'hotbar', label: '快捷栏', slots: Array.from({ length: 9 }, (_, index) => index) }
]

export function slotLabel(slot) {
  if (slot < 9) return ['快捷栏 {slot}', slot + 1]
  if (slot < 36) return ['背包 {slot}', slot - 8]
  return [['靴子'], ['护腿'], ['胸甲'], ['头盔'], ['副手']][slot - 36] || ['物品']
}

export function materialName(type) {
  return String(type || '').replace(/^minecraft:/, '').replaceAll('_', ' ').toLowerCase()
}

export function searchInventory(slots, catalog, query) {
  const term = query.trim().toLowerCase()
  if (!term) return null
  const names = new Map(catalog.map(entry => [entry.key, enchantmentName(entry)]))
  const matches = new Set()
  let amount = 0
  for (const item of slots) {
    if (item.empty) continue
    const fields = [item.type, materialName(item.type), item.plainDisplayName ?? item.displayName]
    for (const { key } of item.enchantments || []) fields.push(key, materialName(key), names.get(key))
    if (fields.some(field => field?.toLowerCase().includes(term))) {
      matches.add(item.slot)
      amount += item.amount
    }
  }
  return { matches, amount }
}

export function itemIcon(type) {
  const name = String(type || '').toLowerCase()
  if (/sword|axe|pickaxe|shovel|hoe/.test(name)) return 'pickaxe'
  if (/helmet|chestplate|leggings|boots|shield/.test(name)) return 'shield'
  if (/potion|bottle/.test(name)) return 'flask-conical'
  if (/book|paper|map/.test(name)) return 'book-open'
  if (/apple|bread|carrot|potato|beef|porkchop|chicken|fish|cod|salmon/.test(name)) return 'apple'
  if (/diamond|emerald|amethyst|lapis|quartz/.test(name)) return 'gem'
  if (/bow|crossbow|arrow/.test(name)) return 'crosshair'
  if (/stone|dirt|sand|wood|log|plank|ore|block|glass|wool/.test(name)) return 'blocks'
  return 'package'
}

export function itemDraft(item) {
  return {
    displayName: item?.displayName || '',
    displayNameFormat: item?.displayNameFormat === 'legacy' ? 'legacy' : 'minimessage',
    amount: Number(item?.amount || 1),
    damage: Number(item?.damage || 0),
    enchantments: (item?.enchantments || []).map(enchantment => ({
      key: enchantment.key, level: Number(enchantment.level)
    }))
  }
}

export function draftErrors(draft, item, catalog = []) {
  const errors = []
  if (!Number.isInteger(draft.amount) || draft.amount < 1 || draft.amount > Number(item?.maxStackSize || 64)) errors.push('物品数量超出允许范围')
  if (!Number.isInteger(draft.damage) || draft.damage < 0 || draft.damage > Number(item?.maxDurability || 0)) errors.push('耐久损耗超出允许范围')
  if (!['legacy', 'minimessage'].includes(draft.displayNameFormat)) errors.push('物品名称格式无效')
  if (draft.displayName.length > 1024) errors.push('物品名称过长')
  const seen = new Set()
  for (const enchantment of draft.enchantments) {
    if (!enchantment.key || seen.has(enchantment.key)) errors.push('请选择不重复的附魔')
    seen.add(enchantment.key)
    if (!Number.isInteger(enchantment.level) || enchantment.level < 1 || enchantment.level > 255) errors.push('附魔等级须为 1 至 255')
    const definition = catalog.find(entry => entry.key === enchantment.key)
    if (!definition) errors.push('附魔类型无效')
    if (definition?.conflicts?.some(key => key !== enchantment.key && draft.enchantments.some(other => other.key === key))) errors.push('已选附魔存在冲突')
  }
  return [...new Set(errors)]
}

export function customDataText(value) {
  if (value == null || value === '') return ''
  return typeof value === 'string' ? value : JSON.stringify(value, null, 2)
}

export function enchantmentName(entry) {
  return entry.name && !/^enchantment\./.test(entry.name) ? entry.name : materialName(entry.key)
}
