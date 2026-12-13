import { defineStore } from 'pinia'
import { api, url } from '../api'
import { t } from '../i18n.js'
import { evaluateMotionPolicy } from '../utils/motion-policy.js'

// Capture the initial page defaults before navigation or a branding update changes them.
const defaultBrand = document.title
const defaultLogo = document.querySelector('link[rel="icon"]').href

export const useApp = defineStore('app', {
  state: () => ({
    dark: document.documentElement.classList.contains('dark'),
    collapsed: localStorage.getItem('lc-collapsed') === '1',
    liquidGlass: localStorage.getItem('lc-liquid-glass') === '1',
    fullMotion: localStorage.getItem('lc-full-motion') === '1',
    ...evaluateMotionPolicy(globalThis.navigator, globalThis.window?.matchMedia?.('(prefers-reduced-motion: reduce)').matches),
    panels: [],
    panelsLoaded: false,
    panelsGeneration: 0,
    infoGeneration: 0,
    info: null
  }),
  getters: {
    brandName: state => typeof state.info?.brand === 'string' && state.info.brand.trim() || defaultBrand,
    logo: state => {
      const path = state.info?.logoUrl
      return typeof path === 'string' && /^\/[^/\\]/.test(path) ? new URL(url(path), document.baseURI).href : defaultLogo
    },
    hasCustomLogo() { return this.logo !== defaultLogo },
    effectsAvailable: (state) => state.info?.webUiEffects === true,
    liquidGlassEnabled: (state) => state.info?.webUiEffects === true && state.liquidGlass && state.heavyEffectsAllowed,
    fullMotionEnabled: (state) => state.info?.webUiEffects === true && state.fullMotion && state.heavyEffectsAllowed && !state.reducedMotion
  },
  actions: {
    setLiquidGlass(enabled) {
      this.liquidGlass = enabled
      localStorage.setItem('lc-liquid-glass', enabled ? '1' : '0')
    },
    setFullMotion(enabled) {
      this.fullMotion = enabled
      localStorage.setItem('lc-full-motion', enabled ? '1' : '0')
    },
    toggleTheme() {
      this.dark = !this.dark
      document.documentElement.classList.toggle('dark', this.dark)
      localStorage.setItem('lc-theme', this.dark ? 'dark' : 'light')
    },
    toggleCollapse() {
      this.collapsed = !this.collapsed
      localStorage.setItem('lc-collapsed', this.collapsed ? '1' : '0')
    },
    clearPanelCache() {
      this.panelsGeneration++
      this.panels = []
      this.panelsLoaded = false
    },
    async loadPanels() {
      const generation = ++this.panelsGeneration
      try {
        const panels = await api.get('/api/panels')
        if (generation !== this.panelsGeneration) return this.panels
        if (!Array.isArray(panels)) throw new Error(t('菜单接口返回格式错误'))
        this.panels = panels
        this.panelsLoaded = true
        return this.panels
      } catch (error) {
        if (generation !== this.panelsGeneration) return this.panels
        // Keep the last successful menu available during transient API or network failures.
        this.panelsLoaded = this.panels.length > 0
        throw error
      }
    },
    async loadInfo() {
      const generation = ++this.infoGeneration
      try {
        const info = await api.get('/api/auth/info', null, { noAuthRedirect: true })
        if (generation === this.infoGeneration) this.info = info
        return info
      } catch {
        return null
      }
    },
    findPanel(ns, id) {
      return this.panels.find((p) => p.namespace === ns && p.id === id)
    }
  }
})
