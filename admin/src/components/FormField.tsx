import { useId, useState, type InputHTMLAttributes, type ReactNode } from "react"
import { t, type Locale } from "../lib/i18n.ts"
import { EyeIcon, EyeOffIcon } from "./Icons.tsx"

interface FormFieldProps {
  label: string
  htmlFor?: string
  hint?: string
  error?: string
  required?: boolean
  children: ReactNode
}

/**
 * 公共表单字段样板：统一标签、提示、紧贴字段的校验/服务端错误展示与无障碍关联。
 */
export function FormField({
  label,
  htmlFor,
  hint,
  error,
  required,
  children,
}: FormFieldProps) {
  return (
    <div className="space-y-1.5">
      <label
        htmlFor={htmlFor}
        className="flex items-center gap-1 text-sm font-medium text-[#181b19]"
      >
        <span>{label}</span>
        {required ? (
          <span className="text-[#b42318]" aria-hidden="true">
            *
          </span>
        ) : null}
      </label>
      {children}
      {error ? (
        <p role="alert" className="text-xs font-medium text-[#b42318] em-wrap-anywhere">
          {error}
        </p>
      ) : hint ? (
        <p className="text-xs text-[#5b645f] em-wrap-anywhere">{hint}</p>
      ) : null}
    </div>
  )
}

interface TextFieldProps extends Omit<InputHTMLAttributes<HTMLInputElement>, "id"> {
  label: string
  hint?: string
  error?: string
  locale?: Locale
  passwordToggle?: boolean
}

export function TextField({
  label,
  hint,
  error,
  required,
  locale = "zh-CN",
  passwordToggle = false,
  type = "text",
  className = "",
  ...inputProps
}: TextFieldProps) {
  const id = useId()
  const [revealed, setRevealed] = useState(false)
  const resolvedType = passwordToggle ? (revealed ? "text" : "password") : type

  return (
    <FormField label={label} htmlFor={id} hint={hint} error={error} required={required}>
      <div className="relative">
        <input
          {...inputProps}
          id={id}
          type={resolvedType}
          required={required}
          aria-invalid={error ? "true" : undefined}
          className={`em-input ${passwordToggle ? "pr-12" : ""} ${className}`}
        />
        {passwordToggle ? (
          <button
            type="button"
            className="absolute right-0.5 top-1/2 flex h-10 w-10 -translate-y-1/2 items-center justify-center rounded-md text-[#4a534e] hover:bg-[#f1f2ef] hover:text-[#181b19]"
            aria-label={revealed ? t(locale, "app.hidePassword") : t(locale, "app.showPassword")}
            aria-pressed={revealed}
            onClick={() => setRevealed((prev) => !prev)}
          >
            {revealed ? <EyeOffIcon className="h-4 w-4" /> : <EyeIcon className="h-4 w-4" />}
          </button>
        ) : null}
      </div>
    </FormField>
  )
}
