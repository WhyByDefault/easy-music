/**
 * 引用计数的背景滚动锁。
 * 多个弹窗或抽屉叠层打开时共享同一 CSS 类（body.em-scroll-lock），
 * 仅在最外层完全关闭后才恢复页面滚动，避免内联 style.overflow 恢复错位。
 */
let activeScrollLocks = 0

export function acquireScrollLock(): () => void {
  if (typeof document === "undefined") {
    return () => {}
  }
  activeScrollLocks += 1
  if (activeScrollLocks === 1) {
    document.body.classList.add("em-scroll-lock")
  }
  let released = false
  return () => {
    if (released) return
    released = true
    activeScrollLocks = Math.max(0, activeScrollLocks - 1)
    if (activeScrollLocks === 0) {
      document.body.classList.remove("em-scroll-lock")
    }
  }
}
