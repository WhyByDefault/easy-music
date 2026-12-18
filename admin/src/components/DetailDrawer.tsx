import { useEffect, useId, useRef, type ReactNode } from "react"
import { t, type Locale } from "../lib/i18n.ts"
import { CloseIcon } from "./Icons.tsx"

interface DetailDrawerProps {
  open: boolean
  locale: Locale
  title: string
  subtitle?: string
  busy?: boolean
  onClose: () => void
  children: ReactNode
}

/**
 * 侧边详情抽屉：用于桌面与手机端查看成员次要字段、状态操作、重置密码及设备会话。
 */
export function DetailDrawer({
  open,
  locale,
  title,
  subtitle,
  busy = false,
  onClose,
  children,
}: DetailDrawerProps) {
  const titleId = useId()
  const closeRef = useRef<HTMLButtonElement>(null)

  useEffect(() => {
    if (!open) return
    const previousFocus = document.activeElement as HTMLElement | null
    const previousOverflow = document.body.style.overflow
    document.body.style.overflow = "hidden"

    const rafId = window.requestAnimationFrame(() => {
      closeRef.current?.focus()
    })

    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === "Escape" && !busy) {
        event.preventDefault()
        onClose()
      }
    }

    document.addEventListener("keydown", onKeyDown)
    return () => {
      window.cancelAnimationFrame(rafId)
      document.removeEventListener("keydown", onKeyDown)
      document.body.style.overflow = previousOverflow
      previousFocus?.focus()
    }
  }, [open, busy, onClose])

  if (!open) return null

  return (
    <div
      className="fixed inset-0 z-40 flex justify-end bg-[#181b19]/45"
      role="presentation"
      onMouseDown={(event) => {
        if (event.target === event.currentTarget && !busy) {
          onClose()
        }
      }}
    >
      <div
        role="dialog"
        aria-modal="true"
        aria-labelledby={titleId}
        className="flex h-[100dvh] w-full max-w-lg flex-col bg-white border-l border-[#e2e5e0] shadow-xl em-safe-top em-safe-bottom"
      >
        <div className="flex items-start justify-between gap-3 border-b border-[#e2e5e0] px-5 py-4">
          <div className="min-w-0 flex-1">
            <h2 id={titleId} className="text-base font-semibold text-[#181b19] em-wrap-anywhere">
              {title}
            </h2>
            {subtitle ? (
              <p className="mt-0.5 text-xs text-[#4a534e] em-font-mono em-wrap-anywhere">{subtitle}</p>
            ) : null}
          </div>
          <button
            ref={closeRef}
            type="button"
            disabled={busy}
            aria-label={t(locale, "app.close")}
            className="flex h-11 w-11 shrink-0 items-center justify-center rounded-lg text-[#4a534e] hover:bg-[#f1f2ef] hover:text-[#181b19] disabled:opacity-40"
            onClick={onClose}
          >
            <CloseIcon className="h-5 w-5" />
          </button>
        </div>
        <div className="min-h-0 flex-1 overflow-y-auto px-5 py-5">{children}</div>
      </div>
    </div>
  )
}
