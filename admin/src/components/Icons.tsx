interface IconProps {
  className?: string
}

function baseProps(className?: string) {
  return {
    viewBox: "0 0 20 20",
    fill: "none",
    stroke: "currentColor",
    strokeWidth: 1.7,
    strokeLinecap: "round" as const,
    strokeLinejoin: "round" as const,
    "aria-hidden": true,
    className: className ?? "h-4 w-4 shrink-0",
  }
}

export function BrandMark({ className }: IconProps) {
  return (
    <svg
      viewBox="0 0 32 32"
      fill="none"
      aria-hidden="true"
      className={className ?? "h-8 w-8 shrink-0"}
    >
      <rect width="32" height="32" rx="8" fill="#0F6B64" />
      <path
        d="M12.5 21.5a2.5 2.5 0 1 1-2.5-2.5c.46 0 .89.12 1.25.34V11.2l9.75-2.2v9.5a2.5 2.5 0 1 1-2.5-2.5c.46 0 .89.12 1.25.34v-4.96l-7.25 1.64v8.48Z"
        fill="#F7F7F5"
      />
    </svg>
  )
}

export function OverviewIcon({ className }: IconProps) {
  return (
    <svg {...baseProps(className)}>
      <rect x="3" y="3" width="6" height="6" rx="1.2" />
      <rect x="11" y="3" width="6" height="6" rx="1.2" />
      <rect x="3" y="11" width="6" height="6" rx="1.2" />
      <rect x="11" y="11" width="6" height="6" rx="1.2" />
    </svg>
  )
}

export function FolderIcon({ className }: IconProps) {
  return (
    <svg {...baseProps(className)}>
      <path d="M3 5.5A1.5 1.5 0 0 1 4.5 4h3.8l1.6 2h5.6A1.5 1.5 0 0 1 17 7.5v7A1.5 1.5 0 0 1 15.5 16h-11A1.5 1.5 0 0 1 3 14.5v-9Z" />
    </svg>
  )
}

export function MusicIcon({ className }: IconProps) {
  return (
    <svg {...baseProps(className)}>
      <path d="M8 14.5V5.5l8-2v9" />
      <circle cx="5.75" cy="14.5" r="2.25" />
      <circle cx="13.75" cy="12.5" r="2.25" />
    </svg>
  )
}

export function UsersIcon({ className }: IconProps) {
  return (
    <svg {...baseProps(className)}>
      <path d="M13.5 16.5v-1a3 3 0 0 0-3-3h-5a3 3 0 0 0-3 3v1" />
      <circle cx="8" cy="6.5" r="2.75" />
      <path d="M17.5 16.5v-1a2.75 2.75 0 0 0-2.1-2.67" />
      <path d="M13 3.9a2.75 2.75 0 0 1 0 5.2" />
    </svg>
  )
}

export function AuditIcon({ className }: IconProps) {
  return (
    <svg {...baseProps(className)}>
      <path d="M6 3.5h8a1.5 1.5 0 0 1 1.5 1.5v10A1.5 1.5 0 0 1 14 16.5H6A1.5 1.5 0 0 1 4.5 15V5A1.5 1.5 0 0 1 6 3.5Z" />
      <path d="M7.5 7.5h5M7.5 10.5h5M7.5 13.5h3" />
    </svg>
  )
}

export function UserShieldIcon({ className }: IconProps) {
  return (
    <svg {...baseProps(className)}>
      <path d="M10 2.75 16 5v4.6c0 3.7-2.55 6.35-6 7.65-3.45-1.3-6-3.95-6-7.65V5l6-2.25Z" />
      <path d="M7.75 10.1 9.35 11.7l3-3.2" />
    </svg>
  )
}

export function MenuIcon({ className }: IconProps) {
  return (
    <svg {...baseProps(className)}>
      <path d="M3.5 5.5h13M3.5 10h13M3.5 14.5h13" />
    </svg>
  )
}

export function CloseIcon({ className }: IconProps) {
  return (
    <svg {...baseProps(className)}>
      <path d="m5.5 5.5 9 9m0-9-9 9" />
    </svg>
  )
}

export function LogoutIcon({ className }: IconProps) {
  return (
    <svg {...baseProps(className)}>
      <path d="M7.5 16.5h-2a2 2 0 0 1-2-2v-9a2 2 0 0 1 2-2h2" />
      <path d="m12.5 13.5 3.5-3.5-3.5-3.5" />
      <path d="M16 10H7.5" />
    </svg>
  )
}

export function PlusIcon({ className }: IconProps) {
  return (
    <svg {...baseProps(className)}>
      <path d="M10 4.5v11M4.5 10h11" />
    </svg>
  )
}

export function RefreshIcon({ className }: IconProps) {
  return (
    <svg {...baseProps(className)}>
      <path d="M16 10a6 6 0 1 1-1.6-4.1" />
      <path d="M16 3.5v3.25h-3.25" />
    </svg>
  )
}

export function SearchIcon({ className }: IconProps) {
  return (
    <svg {...baseProps(className)}>
      <circle cx="9" cy="9" r="5" />
      <path d="m13 13 3.5 3.5" />
    </svg>
  )
}

export function CheckCircleIcon({ className }: IconProps) {
  return (
    <svg {...baseProps(className)}>
      <circle cx="10" cy="10" r="6.75" />
      <path d="m7.25 10.2 1.8 1.8 3.7-4" />
    </svg>
  )
}

export function AlertTriangleIcon({ className }: IconProps) {
  return (
    <svg {...baseProps(className)}>
      <path d="M9.13 3.85a1 1 0 0 1 1.74 0l5.65 9.9A1 1 0 0 1 15.65 15.25H4.35a1 1 0 0 1-.87-1.5l5.65-9.9Z" />
      <path d="M10 7.75v3.25M10 13.25h.01" />
    </svg>
  )
}

export function XCircleIcon({ className }: IconProps) {
  return (
    <svg {...baseProps(className)}>
      <circle cx="10" cy="10" r="6.75" />
      <path d="m7.75 7.75 4.5 4.5m0-4.5-4.5 4.5" />
    </svg>
  )
}

export function LockIcon({ className }: IconProps) {
  return (
    <svg {...baseProps(className)}>
      <rect x="4.25" y="9" width="11.5" height="7.5" rx="1.75" />
      <path d="M6.75 9V6.75a3.25 3.25 0 0 1 6.5 0V9" />
    </svg>
  )
}

export function DeviceIcon({ className }: IconProps) {
  return (
    <svg {...baseProps(className)}>
      <rect x="3.25" y="4" width="13.5" height="9.25" rx="1.5" />
      <path d="M7 16.25h6M10 13.25v3" />
    </svg>
  )
}

export function EyeIcon({ className }: IconProps) {
  return (
    <svg {...baseProps(className)}>
      <path d="M2.5 10s2.8-4.5 7.5-4.5S17.5 10 17.5 10s-2.8 4.5-7.5 4.5S2.5 10 2.5 10Z" />
      <circle cx="10" cy="10" r="2.1" />
    </svg>
  )
}

export function EyeOffIcon({ className }: IconProps) {
  return (
    <svg {...baseProps(className)}>
      <path d="M3 3l14 14" />
      <path d="M8.6 8.7a2.1 2.1 0 0 0 2.7 2.7" />
      <path d="M6.2 6.4C4.2 7.5 2.9 9.4 2.5 10c.7 1.1 3.3 4.5 7.5 4.5 1.3 0 2.5-.3 3.5-.8" />
      <path d="M11.6 5.7c3.1.6 5.2 3.2 5.9 4.3-.4.7-1.2 1.8-2.4 2.7" />
    </svg>
  )
}

export function GlobeIcon({ className }: IconProps) {
  return (
    <svg {...baseProps(className)}>
      <circle cx="10" cy="10" r="6.75" />
      <path d="M3.5 10h13M10 3.25c1.8 1.9 2.7 4.15 2.7 6.75s-.9 4.85-2.7 6.75c-1.8-1.9-2.7-4.15-2.7-6.75s.9-4.85 2.7-6.75Z" />
    </svg>
  )
}
