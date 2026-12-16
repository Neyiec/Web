/*
 * 实时推送的订阅管理。
 *
 * 分工：App.vue 负责建连接、断线重连；页面只关心"我要看哪件商品"。
 * 这里多存一份 watching 集合，是为了处理两种情况：
 *   1) 页面先 mount、连接还没 open —— 指令发不出去，等 open 时补发；
 *   2) 断线重连 —— 新连接上没有任何订阅，必须按集合重放一遍。
 * 少了这个集合，用户切一次 Wi-Fi 就再也收不到价格推送，而且完全没有报错。
 *
 * 服务端的订阅指令是白名单的：{"type":"watch"|"unwatch","itemId":N}，
 * 其他消息会被直接断开连接，所以这里只发这两种。
 */

let socket
const watching = new Set()

function send(payload) {
  if (socket && socket.readyState === WebSocket.OPEN) {
    socket.send(JSON.stringify(payload))
  }
}

function replay() {
  watching.forEach((itemId) => send({ type: 'watch', itemId }))
}

/** App.vue 每次连上（含重连）都调用一次。 */
export function bind(connection) {
  socket = connection
  connection.addEventListener('open', replay)
  replay()
}

/** 连接被主动断开时调用，避免往一个已关闭的 socket 上发消息。 */
export function unbind() {
  socket = undefined
}

export function watch(itemId) {
  const id = Number(itemId)
  if (!id) return
  watching.add(id)
  send({ type: 'watch', itemId: id })
}

export function unwatch(itemId) {
  const id = Number(itemId)
  if (!id) return
  watching.delete(id)
  send({ type: 'unwatch', itemId: id })
}
