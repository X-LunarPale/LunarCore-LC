<script setup>
import { computed, nextTick, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Check, Eye, EyeOff } from 'lucide-vue-next'
import AppearanceControls from '../components/AppearanceControls.vue'
import GlassSurface from '../components/GlassSurface.vue'
import { useAuth } from '../stores/auth'
import { useApp } from '../stores/app'
import { url } from '../api'
import { t } from '../i18n'
import { loginDestination } from '../utils/login-destination'

const auth = useAuth()
const app = useApp()
const router = useRouter()
const route = useRoute()
const logo = computed(() => url(app.info?.logoUrl || '/favicon.svg'))
const brandName = computed(() => app.info?.brand || 'LunarCore 琉月')
const mode = ref('password')
const loading = ref(false)
const challenge = ref('')
const secondFactor = ref('')
const error = ref('')
const usernameInput = ref()
const passwordInput = ref()
const codeInput = ref()
const factorInput = ref()
const form = reactive({ username: '', password: '', code: '' })
const revealPassword = ref(false)
const validGameCode = computed(() => /^[A-Za-z0-9]{6,10}$/.test(form.code.trim()))

onMounted(async () => {
  app.loadInfo()
  await nextTick()
  usernameInput.value?.focus()
})
watch([mode, challenge], async () => {
  error.value = ''
  revealPassword.value = false
  await nextTick()
  focusCurrentInput()
})
function focusCurrentInput() {
  if (challenge.value) factorInput.value?.focus()
  else if (mode.value === 'password') usernameInput.value?.focus()
  else codeInput.value?.focus()
}

function returnToLogin() {
  if (loading.value) return
  challenge.value = ''
  secondFactor.value = ''
}
async function submit() {
  if (loading.value) return
  error.value = ''
  if (challenge.value && !secondFactor.value.trim()) {
    error.value = t('请输入动态验证码或恢复码')
    factorInput.value?.focus()
    return
  }
  if (!challenge.value && mode.value === 'password' && (!form.username.trim() || !form.password)) {
    error.value = t('请输入用户名和密码')
    if (!form.username.trim()) usernameInput.value?.focus()
    else passwordInput.value?.focus()
    return
  }
  if (!challenge.value && mode.value === 'game' && !validGameCode.value) {
    error.value = t('请输入游戏内获取的验证码')
    codeInput.value?.focus()
    return
  }
  loading.value = true
  revealPassword.value = false
  try {
    const result = challenge.value
      ? await auth.completeTotp(challenge.value, secondFactor.value.trim())
      : mode.value === 'password'
        ? await auth.login(form.username.trim(), form.password)
        : await auth.gameLogin(form.code.trim())
    if (result?.totpRequired && result.challenge) {
      challenge.value = result.challenge
      secondFactor.value = ''
      form.password = ''
      form.code = ''
      return
    }
    if (!result?.token) throw new Error(t('登录响应无效，请重试'))
    app.panelsLoaded = false
    await router.replace(loginDestination(route.query.redirect, path => router.resolve(path)))
  } catch (failure) {
    error.value = failure.message || t('登录失败，请重试')
    if (challenge.value) {
      secondFactor.value = ''
      await nextTick()
      factorInput.value?.focus()
    }
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="login-page">
    <header class="login-header">
      <AppearanceControls />
    </header>
    <main class="login-main">
      <section class="login-form lc-pane-in" data-lc-glass="clear" aria-labelledby="login-title">
        <GlassSurface v-if="app.liquidGlassEnabled" />
        <h1 id="login-title" class="login-brand"><img :src="logo" alt="" /><span>{{ challenge ? t('两步验证') : brandName }}</span></h1>
        <p v-if="route.query.expired" class="session-expired" role="status">{{ t('会话已过期，请重新登录。') }}</p>
        <el-segmented v-if="!challenge" v-model="mode" :aria-label="t('登录')" :disabled="loading" :options="[{ label: t('密码'), value: 'password' }, { label: t('游戏验证码'), value: 'game' }]" block class="login-modes" />
        <el-form :disabled="loading" label-position="top" size="large" :aria-describedby="error ? 'login-error' : undefined" @submit.prevent="submit">
          <Transition name="login-mode">
            <div v-if="challenge" key="factor" class="login-fields">
              <el-form-item :label="t('动态验证码或恢复码')">
                <el-input ref="factorInput" v-model="secondFactor" maxlength="20" autocomplete="one-time-code" autocapitalize="none" :spellcheck="false" @input="error = ''">
                  <template #prefix><Icon name="shield-check" :size="17" /></template>
                </el-input>
              </el-form-item>
            </div>
            <div v-else-if="mode === 'password'" key="password" class="login-fields password-fields">
              <el-form-item :label="t('用户名')">
                <el-input ref="usernameInput" v-model="form.username" autocomplete="username" autocapitalize="none" :spellcheck="false" @input="error = ''">
                  <template #prefix><Icon name="user-round" :size="17" /></template>
                </el-input>
              </el-form-item>
              <el-form-item :label="t('密码')">
                <el-input ref="passwordInput" v-model="form.password" :type="revealPassword ? 'text' : 'password'" autocomplete="current-password" autocapitalize="none" :spellcheck="false" @input="error = ''">
                  <template #prefix><Icon name="key-round" :size="17" /></template>
                  <template #suffix>
                    <button type="button" class="lc-icon-button reveal" :disabled="loading" :aria-label="revealPassword ? t('隐藏密码') : t('显示密码')" @mousedown.prevent @click="revealPassword = !revealPassword">
                      <component :is="revealPassword ? EyeOff : Eye" aria-hidden="true" :size="18" />
                    </button>
                  </template>
                </el-input>
              </el-form-item>
            </div>
            <div v-else key="game" class="login-fields">
              <el-form-item :label="t('游戏验证码')">
                <el-input ref="codeInput" v-model="form.code" maxlength="10" autocomplete="one-time-code" autocapitalize="none" :spellcheck="false" @input="error = ''">
                  <template #prefix><Icon name="gamepad-2" :size="17" /></template>
                  <template #suffix><Check v-if="validGameCode" class="valid-code" aria-hidden="true" :size="18" /></template>
                </el-input>
              </el-form-item>
              <details class="login-help game-help"><summary>{{ t('获取验证码') }}</summary><p><code>/lc web bind</code> {{ t('获取验证码。游戏账号需先在“个人设置”中与 Web 账号绑定。') }}</p></details>
            </div>
          </Transition>
          <div v-if="error" id="login-error" class="login-error lc-pane-in" role="alert"><Icon name="circle-alert" :size="16" /><span>{{ error }}</span></div>
          <el-button type="primary" native-type="submit" :loading="loading" class="login-submit">{{ challenge ? t('验证并登录') : t('登录') }}<Icon v-if="!loading" name="arrow-right" :size="17" /></el-button>
          <el-button v-if="challenge" text :disabled="loading" class="return-button" @click="returnToLogin"><Icon name="undo-2" :size="15" />{{ t('返回登录') }}</el-button>
        </el-form>
        <details v-if="!challenge && mode === 'password'" class="login-help"><summary>{{ t('管理员登录帮助') }}</summary><p>{{ t('按控制台提示查看初始密码。忘记密码时，可在控制台执行') }} <code>/lc web resetadmin</code></p></details>
      </section>
    </main>
  </div>
</template>

<style scoped>
.login-page { min-height:100dvh; display:grid; grid-template-columns:minmax(0,1fr); grid-template-rows:auto 1fr; background:var(--lc-surface); }
.login-header { display:flex; align-items:center; justify-content:flex-end; gap:6px; min-height:56px; padding:8px 20px; }
.login-main { display:grid; place-items:center; padding:24px 24px max(48px,10dvh); }
.login-form { width:min(100%,374px); min-width:0; }
.login-brand { display:flex; align-items:center; gap:12px; min-width:0; margin:0 0 28px; font-size:26px; font-weight:650; line-height:1.3; }
.login-brand img { width:38px; height:38px; flex:none; object-fit:contain; }
.login-brand span { min-width:0; overflow-wrap:anywhere; }
.login-modes { height:44px; margin-bottom:22px; border:1px solid var(--lc-line); }
.login-form :deep(.el-input__wrapper) { min-height:46px; border-radius:10px; background:var(--lc-surface); }
.login-form :deep(.el-form-item__label) { font-size:14px; }
.login-fields { min-height:198px; display:flow-root; }
.login-fields.password-fields { --slide-from:-12px; }
.login-mode-leave-active { display:none; }
.login-mode-enter-active { animation:slide-mode var(--motion-standard) var(--motion-spring-soft); }
.login-form :deep(.el-input__prefix) { transition:color var(--motion-fast),translate var(--motion-standard) var(--motion-spring); }
.login-form :deep(.is-focus .el-input__prefix) { color:var(--lc-accent); translate:1px 0; }
.reveal { margin-right:-8px; color:var(--lc-text-soft); }
.reveal svg { animation:blink var(--motion-standard) var(--motion-spring); }
.valid-code { color:var(--el-color-success); animation:lc-selection-in var(--motion-standard) var(--motion-spring); }
.login-help[open] p { animation:lc-pane-in var(--motion-standard) var(--motion-spring-soft); }
.login-error.lc-pane-in { animation:invalid-entry 300ms ease-out; }
.login-submit :deep(.lc-icon) { transition:translate var(--motion-standard) var(--motion-spring); }
.login-submit:is(:hover,:focus-visible) :deep(.lc-icon) { translate:4px 0; }
@keyframes slide-mode { from { opacity:0; translate:var(--slide-from,12px) 0; } }
@keyframes blink { from { scale:1 .1; } }
@keyframes invalid-entry { 20%,60% { translate:3px 0; } 40%,80% { translate:-2px 0; } }
.login-submit { width:100%; min-height:46px; border-radius:10px; font-size:15px; font-weight:650; }
.login-help { margin-top:20px; font-size:13px; color:var(--lc-text-soft); }
.login-help summary { cursor:pointer; width:fit-content; }
.login-help summary:hover,code { color:var(--lc-accent); }
.login-help p { line-height:1.8; margin:8px 0; }
.login-error,.session-expired { display:flex; align-items:center; gap:8px; margin:0 0 16px; color:var(--el-color-danger); overflow-wrap:anywhere; }
.session-expired { color:var(--el-color-warning); }
.return-button { margin:12px 0 0; }
@media(max-width:600px) {
  .login-header { padding:8px 16px; }
  .login-main { align-items:start; padding:32px 22px; }
  .login-brand { font-size:24px; margin-bottom:20px; }
  .login-fields { min-height:0; }
}
</style>
