<script setup>
import { onMounted, onUnmounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { account, loadAccount, logout } from './session'
import { bind, unbind } from './live'

const router = useRouter()
const notice = ref('')
let socket
let retry

function connect() {
  if (!account.value?.roles.includes('STUDENT')) return
  const scheme = location.protocol === 'https:' ? 'wss:' : 'ws:'
  const connection = new WebSocket(scheme + '//' + location.host + '/ws')
  socket = connection
  /*
   * 把连接交给 live.js 管理订阅。它会在 open 时重放当前页面订阅过的商品：
   * 重连后的新连接是一条干净的连接，不重放就收不到任何价格推送。
   */
  bind(connection)
  connection.onopen = () => window.dispatchEvent(new Event('market-reconnect'))
  connection.onmessage = (message) => {
    const event = JSON.parse(message.data)
    if (event.type === 'auction-settled') {
      notice.value = event.outcome === 'SETTLED'
        ? '拍卖已成交，可在面交预约中查看。'
        : '拍卖已结束，本场流拍。'
    }
    /*
     * 需求-12：拍卖成交后买家取消预约，商品会被下架（OFF_SHELF），
     * 卖家必须改了再提交审核才能重新上架 —— 所以必须主动告诉他，不能等他下次打开"我的发布"才发现。
     */
    if (event.type === 'reservation-closed') {
      notice.value = '有一位买家取消了拍卖成交的预约，该商品已下架；修改后重新提交审核即可再次上架。'
    }
    window.dispatchEvent(new CustomEvent('market-update', { detail: event }))
  }
  connection.onclose = () => {
    if (socket !== connection) return
    retry = setTimeout(async () => {
      try {
        await loadAccount()
        if (socket === connection) connect()
      } catch {
        if (socket === connection) connect()
      }
    }, 3000)
  }
}

function disconnect() {
  clearTimeout(retry)
  const previous = socket
  socket = null
  unbind()
  previous?.close()
}

watch(() => account.value?.id, () => {
  disconnect()
  connect()
})

onMounted(() => loadAccount().catch((error) => { notice.value = error.message }))
onUnmounted(disconnect)

async function signOut() {
  try {
    await logout()
    router.push('/')
  } catch (error) {
    notice.value = error.message
  }
}
</script>

<template>
  <header class="site-header">
    <nav class="shell header-content" aria-label="主导航">
      <RouterLink class="brand" to="/">校园二手平台</RouterLink>
      <div class="nav-links">
        <template v-if="account">
          <template v-if="account.roles.includes('STUDENT')">
            <RouterLink to="/seller">我的发布</RouterLink>
            <RouterLink to="/messages">消息</RouterLink>
            <RouterLink to="/reservations">面交预约</RouterLink>
          </template>
          <RouterLink v-if="account.roles.includes('ADMIN')" to="/reviews">商品审核</RouterLink>
          <span class="muted">{{ account.nickname }}</span>
          <button type="button" @click="signOut">退出</button>
        </template>
        <template v-else>
          <RouterLink to="/login">登录</RouterLink>
          <RouterLink to="/register">注册</RouterLink>
        </template>
      </div>
    </nav>
  </header>
  <div v-if="notice" class="shell notice banner" role="status">
    <span>{{ notice }}</span>
    <button type="button" @click="notice = ''">关闭</button>
  </div>
  <RouterView />
</template>
