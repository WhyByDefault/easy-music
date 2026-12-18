import type { ReactNode } from "react"
import { AlertTriangleIcon, CheckCircleIcon, UserShieldIcon, XCircleIcon } from "./Icons.tsx"

export type BadgeTone = "success" | "warning" | "danger" | "accent" | "neutral"

interface StatusBadgeProps {
  tone: BadgeTone
  label: string
  icon?: ReactNode
}

const TONE_CLASSES: Record<BadgeTone, string> = {
  success: "bg-[#ecfdf3] text-[#166534] border-[#bbf7d0]",
  warning: "bg-[#fffbeb] text-[#92400e] border-[#fde68a]",
  danger: "bg-[#fef2f2] text-[#991b1b] border-[#fecaca]",
  accent: "bg-[#e8f4f2] text-[#0f6b64] border-[#b5ded8]",
  neutral: "bg-[#f1f2ef] text-[#3d4540] border-[#d7dcd8]",
}

/**
 * 语义状态徽章：始终结合图标与文字表达状态，禁止仅靠颜色传达语义。
 */
export function StatusBadge({ tone, label, icon }: StatusBadgeProps) {
  const defaultIcon =
    icon ??
    (tone === "success" ? (
      <CheckCircleIcon className="h-3.5 w-3.5 shrink-0" />
    ) : tone === "warning" ? (
      <AlertTriangleIcon className="h-3.5 w-3.5 shrink-0" />
    ) : tone === "danger" ? (
      <XCircleIcon className="h-3.5 w-3.5 shrink-0" />
    ) : tone === "accent" ? (
      <UserShieldIcon className="h-3.5 w-3.5 shrink-0" />
    ) : null)

  return (
    <span
      className={`inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 text-xs font-medium leading-5 ${TONE_CLASSES[tone]}`}
    >
      {defaultIcon}
      <span>{label}</span>
    </span>
  )
}
