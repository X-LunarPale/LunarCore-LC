export function evaluateMotionPolicy(navigator = {}, reduced = false, reducedTransparency = false) {
  const constrained = navigator.connection?.saveData === true ||
    Number(navigator.hardwareConcurrency) > 0 && Number(navigator.hardwareConcurrency) <= 2 ||
    Number(navigator.deviceMemory) > 0 && Number(navigator.deviceMemory) <= 2
  return {
    reducedMotion: reduced || constrained,
    heavyEffectsAllowed: !reduced && !reducedTransparency && !constrained
  }
}

export function watchMotionPolicy(environment, update) {
  const reduced = environment.window?.matchMedia?.('(prefers-reduced-motion: reduce)')
  const transparency = environment.window?.matchMedia?.('(prefers-reduced-transparency: reduce)')
  const connection = environment.navigator?.connection
  const notify = () => update(evaluateMotionPolicy(environment.navigator, reduced?.matches, transparency?.matches))
  const sources = [reduced, transparency, connection].filter(Boolean)
  for (const source of sources) source.addEventListener?.('change', notify)
  notify()
  return () => { for (const source of sources) source.removeEventListener?.('change', notify) }
}
