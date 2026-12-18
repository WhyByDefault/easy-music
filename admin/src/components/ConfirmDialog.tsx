import { useEffect, useId, useRef, type ReactNode } from "react"
import { t, type Locale } from "../lib/i18n.ts"
import { AlertTriangleIcon, CloseIcon } from "./Icons.tsx"

interface ConfirmDialogProps {
  open: boolean
  locale: Locale
  title: string
  description: string
  warning?: string
  confirmLabel: string
  cancelLabel?: string
  tone?: "danger" | "primary"
  busy?: boolean
  errorBanner?: ReactNode
  onConfirm: () => void
  onCancel: () => void
}

/**
 * 二次确认弹窗样板：支持 Esc 取消、背景滚锁、初始焦点落在安全按钮、焦点恢复及提交态防误关。
 */
export function ConfirmDialog({
  open,
  locale,
  title,
  description,
  warning,
  confirmLabel,
  cancelLabel,
  tone = "danger",
  busy = false,
  errorBanner,
  onConfirm,
  onCancel,
}: ConfirmDialogProps) {
  const titleId = useId()
  const descId = useId()
  const panelRef = useRef<HTMLDivElement>(null)
  const cancelBtnRef = useRef<HTMLButtonElement>(null)

  useEffect(() => {
    if (!open) return
    const previousFocus = document.activeElement as HTMLElement | null
    const previousOverflow = document.body.style.overflow
    document.body.style.overflow = "hidden"

    const rafId = window.requestAnimationFrame(() => {
      cancelBtnRef.current?.focus()
    })

    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === "Escape" && !busy) {
        event.preventDefault()
        onCancel()
        return
      }
      if (event.key === "Tab" && panelRef.current) {
        const focusables = panelRef.current.querySelectorAll<HTMLElement>(
          'button:not([disabled]), [href], input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])',
        )
        if (focusables.length === 0) return
        const first = focusables[0]
        const last = focusables[focusables.length - 1]
        if (event.shiftKey && document.activeElement === first) {
          event.preventDefault()
          last?.focus()
        } else if (!event.shiftKey && document.activeElement === last) {
          event.preventDefault()
          first?.focus()
        }
      }
    }

    document.addEventListener("keydown", onKeyDown)
    return () => {
      window.cancelAnimationFrame(rafId)
      document.removeEventListener("keydown", onKeyDown)
      document.body.style.overflow = previousOverflow
      previousFocus?.focus()
    }
  }, [open, busy, onCancel])

  if (!open) return null

  return (
    <div
      className="fixed inset-0 z-50 flex items-center justify-center bg-[#181b19]/50 p-4"
      role="presentation"
      onMouseDown={(event) => {
        if (event.target === event.currentTarget && !busy) {
          onCancel()
        }
      }}
    >
      <div
        ref={panelRef}
        role="alertdialog"
        aria-modal="true"
        aria-labelledby={titleId}
        aria-describedby={descId}
        className="em-dialog-panel w-full max-w-md p-6"
      >
        <div className="flex items-start justify-between gap-3">
          <div className="flex items-start gap-3">
            <div
              className={`mt-0.5 flex h-9 w-9 shrink-0 items-center justify-center rounded-full border ${
                tone === "danger"
                  ? "border-[#fecaca] bg-[#fef2f2] text-[#b42318]"
                  : "border-[#b5ded8] bg-[#e8f4f2] text-[#0f6b64]"
              }`}
            >
              <AlertTriangleIcon className="h-4 w-4" />
            </div>
            <div className="min-w-0">
              <h2 id={titleId} className="text-base font-semibold text-[#181b19]">
                {title}
              </h2>
              <p id={descId} className="mt-1.5 text-sm text-[#4a534e] em-wrap-anywhere">
                {description}
              </p>
            </div>
          </div>
          <button
            type="button"
            disabled={busy}
            aria-label={t(locale, "app.close")}
            className="flex h-9 w-9 shrink-0 items-center justify-center rounded-lg text-[#4a534e] hover:bg-[#f1f2ef] hover:text-[#181b19] disabled:opacity-40"
            onClick={onCancel}
          >
            <CloseIcon className="h-4 w-4" />
          </button>
        </div>

        {warning ? (
          <div className="mt-4 rounded-lg border border-[#fecaca] bg-[#fef2f2] px-3.5 py-2.5 text-xs font-medium text-[#991b1b] em-wrap-anywhere">
            {warning}
          </div>
        ) : null}

        {errorBanner ? <div className="mt-4">{errorBanner}</div> : null}

        <div className="mt-6 flex flex-wrap justify-end gap-2">
          <button
            ref={cancelBtnRef}
            type="button"
            disabled={busy}
            className="em-btn em-btn-secondary"
            onClick={onCancel}
          >
            {cancelLabel ?? t(locale, "app.cancel")}
          </button>
          <button
            type="button"
            disabled={busy}
            className={`em-btn ${tone === "danger" ? "em-btn-danger" : "em-btn-primary"}`}
            onClick={onConfirm}
          >
            {confirmLabel}
          </button>
        </div>
      </div>
    </div>
  )
}
