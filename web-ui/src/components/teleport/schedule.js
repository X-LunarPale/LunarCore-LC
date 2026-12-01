export function scheduleDraft(world) {
  return {
    enabled: !!world?.npc_schedule_enabled,
    timezone: world?.npc_schedule_timezone || '',
    periods: (world?.npc_schedule_periods || []).map(value => {
      const [start, end] = value.split('-')
      return { start, end: end === '24:00' ? '00:00' : end, midnight: end === '24:00' }
    })
  }
}

export function schedulePayload(draft) {
  return {
    npc_schedule_enabled: draft.enabled,
    npc_schedule_timezone: draft.timezone.trim(),
    npc_schedule_periods: draft.periods.map(period => `${period.start}-${period.midnight ? '24:00' : period.end}`)
  }
}

export function scheduleErrors(draft) {
  const errors = []
  if (draft.enabled && !draft.periods.length) errors.push('请至少添加一个开放时间段')
  if (draft.periods.length > 32) errors.push('开放时间最多 32 段')
  const time = /^(?:[01]\d|2[0-3]):[0-5]\d$/
  for (const period of draft.periods) {
    if (!time.test(period.start || '') || !period.midnight && !time.test(period.end || '')) errors.push('请填写有效的开始与结束时间')
    if (!period.midnight && period.start === period.end) errors.push('开始与结束时间不能相同')
  }
  return [...new Set(errors)]
}
