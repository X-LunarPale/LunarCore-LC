<script setup>
import { computed, ref } from 'vue'
import GlassSurface from './GlassSurface.vue'
import { useApp } from '../stores/app'
import { localePreference, setLocale, t } from '../i18n'
import { AUTO_LOCALE } from '../utils/locale-preference'

const app = useApp()
const themeLabel = computed(() => t(app.dark ? '切换到亮色' : '切换到暗色'))
const effectsOpen = ref(false)
const effectsTrigger = ref()
const glassSwitch = ref()

// The theme spreads from the control even when it is activated from the keyboard.
let changingTheme = false
async function switchTheme(event) {
  if (changingTheme) return
  if (!app.heavyEffectsAllowed || !document.startViewTransition) return app.toggleTheme()
  const { left, top, width, height } = event.currentTarget.getBoundingClientRect()
  const root = document.documentElement
  root.style.setProperty('--phase-origin', `${left + width / 2}px ${top + height / 2}px`)
  root.classList.add('lc-phase')
  changingTheme = true
  try {
    const transition = document.startViewTransition(() => app.toggleTheme())
    await transition.finished
  } finally {
    changingTheme = false
    root.classList.remove('lc-phase')
    root.style.removeProperty('--phase-origin')
  }
}

function focusEffects() {
  if (document.activeElement === effectsTrigger.value) glassSwitch.value?.focus()
}

function closeEffects() {
  effectsOpen.value = false
  effectsTrigger.value?.focus()
}
</script>

<template>
  <el-dropdown trigger="click" @command="setLocale">
    <button class="lc-icon-button" type="button" :aria-label="t('语言')" :title="t('语言')">
      <Icon name="languages" :size="17" />
    </button>
    <template #dropdown>
      <el-dropdown-menu>
        <el-dropdown-item :command="AUTO_LOCALE" :disabled="localePreference === AUTO_LOCALE">{{ t('跟随系统') }}</el-dropdown-item>
        <el-dropdown-item command="zh_CN" lang="zh-CN" :disabled="localePreference === 'zh_CN'">简体中文</el-dropdown-item>
        <el-dropdown-item command="zh_HK" lang="zh-HK" :disabled="localePreference === 'zh_HK'">繁體中文（香港）</el-dropdown-item>
        <el-dropdown-item command="en_US" lang="en" :disabled="localePreference === 'en_US'">English</el-dropdown-item>
      </el-dropdown-menu>
    </template>
  </el-dropdown>
  <button class="lc-icon-button phase-button" type="button" :aria-label="themeLabel" :title="themeLabel"
    :class="{ night: app.dark }" @click="switchTheme">
    <span class="phase-sky" aria-hidden="true">
      <span class="phase-stars" />
      <span class="phase-orb" />
      <span class="phase-cloud" />
    </span>
  </button>
  <el-popover v-if="app.effectsAvailable" v-model:visible="effectsOpen" trigger="click" placement="bottom-end" role="dialog"
    :width="208" :show-arrow="false" :persistent="false" popper-class="appearance-effects-popover" @after-enter="focusEffects">
    <template #reference>
      <button ref="effectsTrigger" class="lc-icon-button appearance-effects-trigger" type="button"
        :class="{ 'effects-active': app.liquidGlassEnabled || app.fullMotionEnabled }"
        :aria-label="t('外观效果')" :title="t('外观效果')" :aria-expanded="effectsOpen" aria-haspopup="dialog"
        @keydown.esc.stop="closeEffects">
        <Icon name="sparkles" :size="17" />
      </button>
    </template>
    <GlassSurface v-if="app.liquidGlassEnabled" />
    <div class="appearance-effects" role="group" :aria-label="t('外观效果')" @keydown.esc.stop="closeEffects">
      <div class="appearance-effect">
        <span>{{ t('液态玻璃') }}</span>
        <el-switch ref="glassSwitch" :model-value="app.liquidGlass" :aria-label="t('液态玻璃')" @update:model-value="app.setLiquidGlass" />
      </div>
      <div class="appearance-effect">
        <span>{{ t('全动效') }}</span>
        <el-switch :model-value="app.fullMotion" :aria-label="t('全动效')" @update:model-value="app.setFullMotion" />
      </div>
    </div>
  </el-popover>
</template>

<style>
html.lc-phase::view-transition-old(root) { animation: none; z-index: 0; }
html.lc-phase::view-transition-new(root) { animation: lc-phase-change 370ms cubic-bezier(.22,.65,.25,1); z-index: 1; mix-blend-mode: normal; }
@keyframes lc-phase-change {
  from { clip-path: circle(0 at var(--phase-origin)); }
  to { clip-path: circle(150vmax at var(--phase-origin)); }
}
</style>

<style scoped>
.phase-button { width: 48px; }
.phase-sky {
  display: block; position: relative; width: 40px; height: 22px; overflow: hidden; border-radius: 20px;
  background: #77cbed; box-shadow: inset 0 0 0 1px #18326322; transition: background .28s;
}
.night .phase-sky { background: #253e6d; box-shadow: inset 0 0 0 1px #98bafb5e; }
.phase-orb {
  position: absolute; left: 4px; top: 4px; width: 14px; height: 14px; background: #fff1a8; border-radius: 100%;
  box-shadow: 0 0 0 3px #ffe08c4d, 0 0 0 6px #fffad226; overflow: hidden;
  transition: translate .36s var(--motion-spring-soft), background .25s, box-shadow .2s;
}
.phase-orb::after {
  content: ""; position: absolute; inset: 0; border-radius: inherit; background: #253e6d;
  translate: 115% -75%; transition: translate .28s var(--motion-out);
}
.night .phase-orb { background: #e4f5ff; translate: 18px; box-shadow: 0 0 7px #86b4f088; }
.night .phase-orb::after { translate: 35% -22%; }
.phase-stars {
  position: absolute; top: 6px; left: 13px; width: 2px; height: 2px; background: #fff; border-radius: 50%;
  box-shadow: -6px 4px #cee6ff, 4px 7px #86b4f0, -2px 9px #a5c8f6; opacity: 0; translate: 0 12px;
  transition: opacity .17s, translate .27s var(--motion-spring-soft);
}
.night .phase-stars { opacity: 1; translate: 0; }
.phase-cloud {
  position: absolute; right: -1px; bottom: -5px; width: 17px; height: 16px; background: #fff; border-radius: 50%;
  box-shadow: -9px 5px #fff, 9px -2px #fff; transition: translate .3s var(--motion-spring-soft);
}
.night .phase-cloud { translate: 0 17px; }
.phase-button:hover .phase-orb { scale: 1.08; }
.appearance-effects-trigger .lc-icon { transition: rotate var(--motion-standard) var(--motion-spring); }
.appearance-effects-trigger[aria-expanded="true"] .lc-icon { rotate: 32deg; }
.effects-active { color: var(--lc-text); background: var(--lc-selected-bg); box-shadow: var(--lc-selection-shadow); }
.appearance-effects { display: grid; }
.appearance-effect { display: flex; align-items: center; justify-content: space-between; gap: 12px; min-height: 36px; }
.appearance-effect + .appearance-effect { border-top: 1px solid var(--lc-line); }
.appearance-effect > span { min-width: 0; overflow-wrap: anywhere; }
@media (max-width: 899px) { .appearance-effect { min-height: 44px; } }
</style>
