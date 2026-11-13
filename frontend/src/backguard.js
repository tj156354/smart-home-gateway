// 系统侧滑 / 浏览器返回 / 硬件返回键的统一兜底：history 跑道守卫。
// 无桥 WebView 壳里系统侧滑等于 WebView goBack：history 里没有自己的“跑道”条目时，
// 一划就直接离开页面回壳的探测页。故挂载时铺一叠 guard 条目接住返回，交给应用内
// 返回链消费（关弹窗→页内层级→页签栈→两段式退出），消费后补铺跑道。
//
// 2026-11-11 第三次重写（旧版表现“系统侧滑只生效一次，软件内连续侧滑正常”）：
// 诊断日志铁证——pop 后 setTimeout(0) 补铺时 `levels` 记账 +1 但 history.length 没变，
// 要等 1 秒 tick 才真正补上。根因是本 WebView 在 popstate 之后紧邻的宏任务里调用
// pushState 会被“静默忽略”（不抛错、length 与 state 都不变），而旧 pushOne 仅靠
// try/catch 判定成功，导致记账虚高、跑道实际没补回；快速连续侧滑时缓冲来不及回满即断链。
// 软件内侧滑（FilesPage 的 touch 手势）直接调 goUp、完全不碰 history，故不受影响、连续生效。
// 本版对策：
//  1) pushState 推入带唯一 id 的 state 后立即回读 history.state 校验，id 对不上即判失败，
//     levels 不虚增——精确记账是后续一切判断的地基；
//  2) 补铺移出 popstate 回调并多时机重试（宏任务 0/60/160ms + 下一帧 rAF），
//     总有一个落在“导航忽略窗口”之外把跑道补回；
//  3) 巡检周期从 1 秒缩到 250ms，快于人手连续侧滑间隔，作为补铺兜底；
//  4) guard 缓冲加深到 12 条，即便某次补铺全失败也够连续侧滑逐级返回，不再“只生效一次”。
import { diag } from './diag'

// 深缓冲：挂载即铺满一叠 guard，快速连续系统侧滑也有余量；补铺被忽略时靠它兜底
const GUARD_TARGET = 12
// 高频巡检：pop 后补铺若被忽略，250ms 内重试补满，远快于人手连续侧滑间隔
const TICK_MS = 250

// chain：应用内返回链，返回 'stay'=留在应用内（需补铺跑道）/ 'leave'=放行退出（不再补铺）
export function createBackGuard(chain) {
  let levels = 0 // 当前已铺 guard 条数（精确记账：仅 pushState 真生效才 +1）
  let seq = 0 // guard 唯一序号，用于回读 history.state 验证 pushState 是否被静默忽略
  let timer = 0
  let alive = true

  // 推入带唯一 id 的 state 后立即回读 history.state：id 对不上说明 pushState 被静默忽略
  // （部分 WebView 在 popstate 回调及其后的宏任务里会这样），判为失败、levels 不增。
  function pushOne() {
    const id = ++seq
    try {
      window.history.pushState({ guard: true, id }, '')
    } catch {
      return false
    }
    return window.history.state?.id === id
  }

  function topUp(tag) {
    let added = 0
    while (levels < GUARD_TARGET && pushOne()) {
      levels++
      added++
    }
    if (added) diag(`guard:${tag} +${added} levels=${levels} len=${window.history.length}`)
  }

  function onPop(event) {
    if (!event.state?.guard) return
    levels = Math.max(0, levels - 1)
    diag(`pop:guard levels=${levels} len=${window.history.length}`)
    let result = 'stay'
    try {
      result = chain()
    } catch (error) {
      diag(`pop:err:${error?.message}`)
    }
    if (result === 'leave') return
    // 补铺移出 popstate 回调；此 WebView 里紧接的 pushState 常被忽略，故多时机重试，
    // 再靠高频 tick 兜底，确保跑道尽快回满、连续侧滑不断链。
    const retry = () => { if (alive && levels < GUARD_TARGET) topUp('pop') }
    window.setTimeout(retry, 0)
    window.setTimeout(retry, 60)
    window.setTimeout(retry, 160)
    window.requestAnimationFrame?.(retry)
  }

  // 页内右滑等应用内手势：不消费 history，只走返回链
  function onRequestBack() {
    diag('req-back')
    try {
      chain()
    } catch (error) {
      diag(`req:err:${error?.message}`)
    }
  }

  // 锚点：把应用加载时的当前条目标成 guard 态，退出时一次跨过整叠 guard + 锚点回落到应用前
  window.history.replaceState({ guard: true, id: ++seq }, '')
  topUp('mount')
  window.addEventListener('popstate', onPop)
  window.addEventListener('app-request-back', onRequestBack)
  timer = window.setInterval(() => { if (alive && levels < GUARD_TARGET) topUp('tick') }, TICK_MS)
  diag(`guard:init levels=${levels} len=${window.history.length}`)

  return {
    // 退出时需一次跨过整条跑道（guard + 锚点）回落到应用前一条历史
    exitDepth: () => levels + 1,
    destroy() {
      alive = false
      window.clearInterval(timer)
      window.removeEventListener('popstate', onPop)
      window.removeEventListener('app-request-back', onRequestBack)
    }
  }
}
