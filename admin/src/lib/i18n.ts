import type { ValidationErrorKey } from "./validation.ts"

export type Locale = "zh-CN" | "en"

export const LOCALE_STORAGE_KEY = "easymusic.admin.locale"

export interface StorageLike {
  getItem(key: string): string | null
  setItem(key: string, value: string): void
}

export function resolveInitialLocale(
  storage?: StorageLike | null,
  navigatorLanguage?: string | null,
): Locale {
  try {
    const saved = storage?.getItem(LOCALE_STORAGE_KEY)
    if (saved === "zh-CN" || saved === "en") {
      return saved
    }
  } catch {
    // 隐私模式或存储受限时回退到浏览器语言
  }
  const lang = (navigatorLanguage ?? "").toLowerCase()
  if (lang.startsWith("en")) {
    return "en"
  }
  return "zh-CN"
}

export function persistLocale(storage: StorageLike | null | undefined, locale: Locale): void {
  try {
    storage?.setItem(LOCALE_STORAGE_KEY, locale)
  } catch {
    // 忽略受限存储写入失败，保持内存语言切换生效
  }
}

const zhMessages = {
  // Brand & common
  "app.name": "EasyMusic 管理后台",
  "app.subtitle": "家庭音乐服务端控制台",
  "app.loading": "正在检查服务状态…",
  "app.skipToMain": "跳到主内容",
  "app.menuOpen": "打开导航菜单",
  "app.menuClose": "关闭导航菜单",
  "app.languageLabel": "界面语言",
  "app.localeZh": "简体中文",
  "app.localeEn": "English",
  "app.signOut": "退出登录",
  "app.signingOut": "正在退出…",
  "app.signedInAs": "当前管理员",
  "app.versionLabel": "服务版本",
  "app.retry": "重试",
  "app.cancel": "取消",
  "app.confirm": "确认",
  "app.close": "关闭",
  "app.refresh": "刷新",
  "app.loadMore": "加载更多",
  "app.loadingMore": "正在加载…",
  "app.clearFilter": "重置筛选",
  "app.search": "搜索",
  "app.requestId": "追踪号",
  "app.none": "—",
  "app.neverLoggedIn": "尚未登录",
  "app.currentSession": "当前设备",
  "app.showPassword": "显示密码",
  "app.hidePassword": "隐藏密码",

  // Navigation (only implemented V17/V18 sections)
  "nav.sectionLabel": "主导航",
  "nav.users": "成员管理",
  "nav.audit": "治理审计",
  "nav.account": "我的账号",

  // Roles & statuses
  "role.admin": "管理员",
  "role.member": "普通成员",
  "status.active": "启用",
  "status.disabled": "已停用",
  "transport.cookie": "浏览器会话",
  "transport.bearer": "客户端令牌",
  "outcome.success": "成功",
  "outcome.failure": "失败",
  "outcome.denied": "已拒绝",

  // Bootstrap / Setup page
  "setup.title": "初始化管理员账号",
  "setup.description": "当前实例尚未完成首次设置。请输入部署时生成的初始化令牌，创建唯一初始管理员。",
  "setup.tokenLabel": "初始化令牌",
  "setup.tokenHint": "位于数据目录 bootstrap.token 或部署环境变量 EASYMUSIC_BOOTSTRAP_TOKEN。",
  "setup.tokenPlaceholder": "粘贴初始化令牌",
  "setup.usernameLabel": "管理员用户名",
  "setup.usernameHint": "3–32 位小写字母、数字，可包含 . _ -，须以字母或数字开头。",
  "setup.usernamePlaceholder": "例如 owner",
  "setup.displayNameLabel": "显示名称（选填）",
  "setup.displayNamePlaceholder": "例如 家庭管理员",
  "setup.passwordLabel": "管理员密码",
  "setup.passwordHint": "至少 10 个字符，建议混合大小写、数字与符号。",
  "setup.passwordPlaceholder": "输入至少 10 位密码",
  "setup.confirmPasswordLabel": "确认密码",
  "setup.confirmPasswordPlaceholder": "再次输入密码",
  "setup.submit": "完成初始化并登录",
  "setup.submitting": "正在初始化…",
  "setup.alreadyInitializedAction": "前往登录页",

  // Login page
  "login.title": "管理员登录",
  "login.description": "仅管理员账号可进入本控制台。普通成员请使用原生客户端。",
  "login.usernameLabel": "用户名",
  "login.usernamePlaceholder": "输入用户名",
  "login.passwordLabel": "密码",
  "login.passwordPlaceholder": "输入密码",
  "login.submit": "登录后台",
  "login.submitting": "正在验证…",
  "login.sessionExpiredNotice": "会话已失效或已退出，请重新登录。",

  // Forbidden page
  "forbidden.title": "无管理员权限",
  "forbidden.description": "当前登录账号为普通成员，无法查看或操作后台数据。如需使用音乐服务，请前往原生客户端；如需切换管理员账号，请先退出当前会话。",
  "forbidden.accountSummary": "当前账号",
  "forbidden.signOutAction": "退出并切换账号",

  // Members page
  "users.title": "成员管理",
  "users.subtitle": "创建家庭成员账号、启停访问权限、重置密码并管理活跃设备。后台不展示成员个人收听记录。",
  "users.statActiveUsers": "启用账号",
  "users.statActiveAdmins": "启用管理员",
  "users.statLoaded": "已加载成员",
  "users.createButton": "新建成员",
  "users.searchPlaceholder": "按用户名或显示名筛选已加载成员…",
  "users.roleFilterLabel": "角色筛选",
  "users.statusFilterLabel": "状态筛选",
  "users.filterAll": "全部",
  "users.colMember": "成员",
  "users.colRole": "角色",
  "users.colStatus": "状态",
  "users.colLastLogin": "最近登录",
  "users.colActions": "操作",
  "users.manageAction": "详情与设备",
  "users.selfBadge": "本人",
  "users.emptyTitle": "暂无成员数据",
  "users.emptyBody": "尚未加载到成员记录，可尝试刷新或创建新成员。",
  "users.noMatchTitle": "无匹配成员",
  "users.noMatchBody": "没有符合当前筛选条件的已加载成员。",
  "users.privacyNote": "隐私边界：成员列表仅返回账号标识、角色、状态与最近登录时间，不包含任何个人收听历史。",

  // Create member dialog/drawer
  "createMember.title": "新建家庭成员",
  "createMember.description": "本系统不开放公开注册与邀请码，仅由管理员手动创建账号。",
  "createMember.usernameLabel": "用户名",
  "createMember.usernameHint": "3–32 位小写字母、数字，可含 . _ -，创建后用于登录。",
  "createMember.displayNameLabel": "显示名称（选填）",
  "createMember.displayNamePlaceholder": "留空则默认使用用户名",
  "createMember.roleLabel": "角色",
  "createMember.roleMemberDesc": "仅可使用客户端听歌与管理本人密码/设备",
  "createMember.roleAdminDesc": "可进入本后台治理家庭账号与服务",
  "createMember.passwordLabel": "初始密码",
  "createMember.passwordHint": "至少 10 个字符。创建后请通过安全方式告知成员。",
  "createMember.confirmPasswordLabel": "确认初始密码",
  "createMember.submit": "创建成员",
  "createMember.submitting": "正在创建…",
  "createMember.success": "已创建成员账号并刷新列表。",

  // Member detail drawer
  "memberDetail.title": "成员详情",
  "memberDetail.memberId": "成员标识",
  "memberDetail.username": "用户名",
  "memberDetail.displayName": "显示名称",
  "memberDetail.role": "角色",
  "memberDetail.status": "账号状态",
  "memberDetail.lastLogin": "最近登录",
  "memberDetail.statusSection": "账号启停",
  "memberDetail.disableButton": "停用账号",
  "memberDetail.enableButton": "重新启用",
  "memberDetail.disableHint": "停用后将立即吊销该成员全部活跃会话，阻止新登录。",
  "memberDetail.enableHint": "重新启用后成员可使用原有密码再次登录，旧会话不会恢复。",
  "memberDetail.resetSection": "重置密码",
  "memberDetail.resetNewPassword": "新密码",
  "memberDetail.resetConfirmPassword": "确认新密码",
  "memberDetail.resetButton": "重置密码",
  "memberDetail.resetHint": "重置密码将立即撤销该成员所有设备会话。",
  "memberDetail.sessionsSection": "活跃设备与会话",
  "memberDetail.sessionsEmptyTitle": "当前无活跃设备",
  "memberDetail.sessionsEmptyBody": "该成员目前没有未过期的登录会话。",
  "memberDetail.revokeSession": "撤销设备",
  "memberDetail.deviceUnnamed": "未命名设备",
  "memberDetail.sessionAccessExp": "访问令牌到期",
  "memberDetail.sessionRefreshExp": "续期到期",
  "memberDetail.sessionAbsExp": "最长有效期至",
  "memberDetail.statusUpdated": "成员状态已更新。",
  "memberDetail.passwordResetDone": "成员密码已重置，旧会话已全部失效。",
  "memberDetail.sessionRevoked": "已撤销该设备会话。",

  // Confirm dialogs
  "confirm.disableTitle": "确认停用成员账号",
  "confirm.disableBody": "停用后将立即注销该成员所有活跃设备。若当前为最后一位启用管理员，服务端会拒绝停用。",
  "confirm.disableSelfWarning": "警告：您正在停用当前登录的管理员账号，确认后将立即退出登录并清空当前页面。",
  "confirm.disableAction": "确认停用",
  "confirm.enableTitle": "确认启用成员账号",
  "confirm.enableBody": "启用后该成员可重新使用有效凭据登录；先前已被吊销的旧会话仍保持失效。",
  "confirm.enableAction": "确认启用",
  "confirm.resetTitle": "确认重置成员密码",
  "confirm.resetBody": "重置密码会立即吊销该成员的全部活跃会话，成员需使用新密码重新登录。",
  "confirm.resetSelfWarning": "警告：您正在重置本人管理员密码，确认后当前会话将立即失效并返回登录页。",
  "confirm.resetAction": "确认重置密码",
  "confirm.revokeTitle": "确认撤销设备会话",
  "confirm.revokeBody": "撤销后该设备将立即失去访问权限且无法续期。",
  "confirm.revokeSelfWarning": "警告：您正在撤销当前浏览器会话，确认后将立即退出登录。",
  "confirm.revokeAction": "确认撤销",

  // Audit page
  "audit.title": "治理审计摘要",
  "audit.subtitle": "按时间倒序展示脱敏后的账号与安全治理记录，不包含密码、令牌或私人收听明细。",
  "audit.searchPlaceholder": "按动作、错误码或追踪号筛选…",
  "audit.outcomeFilterLabel": "结果筛选",
  "audit.colTime": "发生时间",
  "audit.colAction": "操作",
  "audit.colOutcome": "结果",
  "audit.colCode": "状态码",
  "audit.colRequestId": "追踪号",
  "audit.emptyTitle": "暂无审计记录",
  "audit.emptyBody": "系统尚未产生可展示的治理审计记录。",
  "audit.noMatchTitle": "无匹配审计记录",
  "audit.noMatchBody": "请调整关键词或结果筛选条件。",

  // Account page
  "account.title": "我的账号与设备",
  "account.subtitle": "修改当前管理员密码或管理本人已登录设备。",
  "account.profileSection": "账号信息",
  "account.passwordSection": "修改本人密码",
  "account.passwordDesc": "修改成功后会自动轮换当前浏览器会话凭据，并立即注销您的其他全部设备。",
  "account.currentPasswordLabel": "当前密码",
  "account.newPasswordLabel": "新密码",
  "account.confirmNewPasswordLabel": "确认新密码",
  "account.changePasswordSubmit": "更新密码",
  "account.changePasswordSubmitting": "正在更新…",
  "account.changePasswordSuccess": "密码已更新，当前会话已轮换，其他设备已注销。",
  "account.sessionsSection": "我的活跃设备",
  "account.sessionsEmptyTitle": "暂无其他设备记录",
  "account.sessionsEmptyBody": "未读取到活跃会话，请刷新重试。",

  // Status feedback states
  "feedback.errorTitle": "请求失败",
  "feedback.abortedTitle": "请求已中断",
  "feedback.abortedBody": "操作被取消或连接中断，您可以安全重试。",
  "feedback.networkError": "无法连接服务器，请检查服务运行状态与网络。",
  "feedback.contractError": "服务响应与接口契约不匹配，已阻止渲染异常数据。",
  "feedback.rateLimitRetry": "请求过于频繁，请约 {seconds} 秒后再试。",

  // Validation errors
  "val.setup_token_required": "请输入初始化令牌。",
  "val.setup_token_length": "初始化令牌长度应为 16–256 个字符。",
  "val.username_required": "请输入用户名。",
  "val.username_format": "用户名须为 3–32 位小写字母或数字，可含 . _ - 且以字母或数字开头。",
  "val.display_name_length": "显示名称不能超过 64 个字符。",
  "val.password_required": "请输入密码。",
  "val.password_min_length": "密码至少需要 10 个字符。",
  "val.password_max_length": "密码长度超出上限（最多 128 个字符 / 512 字节）。",
  "val.password_confirm_mismatch": "两次输入的密码不一致。",
  "val.current_password_required": "请输入当前密码。",

  // Backend error codes
  "err.invalid_bootstrap_token": "初始化令牌不正确，请核对数据目录中的 bootstrap.token 或环境变量。",
  "err.already_initialized": "系统已完成初始化，请直接使用管理员账号登录。",
  "err.invalid_credentials": "用户名或密码不正确。",
  "err.unauthorized": "当前会话未认证或已失效，请重新登录。",
  "err.session_expired": "会话已过期，请重新登录。",
  "err.session_revoked": "会话已被撤销，请重新登录。",
  "err.forbidden": "当前账号缺少管理员权限。",
  "err.csrf_rejected": "跨站安全校验未通过，请刷新页面后重试。",
  "err.rate_limited": "请求过于频繁，请稍后重试。",
  "err.username_conflict": "该用户名已被占用，请更换其他用户名。",
  "err.last_active_admin": "系统必须至少保留一位启用状态的管理员，无法停用。",
  "err.validation_error": "输入内容未通过服务端校验，请检查标红字段。",
  "err.not_found": "目标账号或设备会话不存在，可能已被变更。",
  "err.service_unavailable": "服务暂时不可用，请稍后重试。",

  // Audit action labels
  "auditAction.bootstrap.admin": "首次初始化管理员",
  "auditAction.auth.login": "账号登录",
  "auditAction.auth.logout": "主动退出登录",
  "auditAction.auth.refresh": "会话续期",
  "auditAction.auth.change_password": "本人修改密码",
  "auditAction.auth.revoke_session": "本人撤销设备",
  "auditAction.member.create": "创建成员账号",
  "auditAction.member.enable": "启用成员账号",
  "auditAction.member.disable": "停用成员账号",
  "auditAction.member.reset_password": "重置成员密码",
  "auditAction.member.revoke_session": "管理员撤销设备",
} as const

export type MessageKey = keyof typeof zhMessages

const enMessages: Record<MessageKey, string> = {
  // Brand & common
  "app.name": "EasyMusic Admin",
  "app.subtitle": "Home Music Server Console",
  "app.loading": "Checking service status…",
  "app.skipToMain": "Skip to main content",
  "app.menuOpen": "Open navigation menu",
  "app.menuClose": "Close navigation menu",
  "app.languageLabel": "Interface language",
  "app.localeZh": "简体中文",
  "app.localeEn": "English",
  "app.signOut": "Sign out",
  "app.signingOut": "Signing out…",
  "app.signedInAs": "Signed in as",
  "app.versionLabel": "Server version",
  "app.retry": "Retry",
  "app.cancel": "Cancel",
  "app.confirm": "Confirm",
  "app.close": "Close",
  "app.refresh": "Refresh",
  "app.loadMore": "Load more",
  "app.loadingMore": "Loading…",
  "app.clearFilter": "Reset filters",
  "app.search": "Search",
  "app.requestId": "Request ID",
  "app.none": "—",
  "app.neverLoggedIn": "Never signed in",
  "app.currentSession": "Current device",
  "app.showPassword": "Show password",
  "app.hidePassword": "Hide password",

  // Navigation
  "nav.sectionLabel": "Primary navigation",
  "nav.users": "Members",
  "nav.audit": "Audit Log",
  "nav.account": "My Account",

  // Roles & statuses
  "role.admin": "Admin",
  "role.member": "Member",
  "status.active": "Active",
  "status.disabled": "Disabled",
  "transport.cookie": "Browser session",
  "transport.bearer": "Client token",
  "outcome.success": "Success",
  "outcome.failure": "Failure",
  "outcome.denied": "Denied",

  // Bootstrap / Setup page
  "setup.title": "Initialize Administrator",
  "setup.description": "This server is not initialized yet. Enter the one-time setup token to create the initial administrator account.",
  "setup.tokenLabel": "Setup token",
  "setup.tokenHint": "Found in data directory bootstrap.token or EASYMUSIC_BOOTSTRAP_TOKEN.",
  "setup.tokenPlaceholder": "Paste setup token",
  "setup.usernameLabel": "Admin username",
  "setup.usernameHint": "3–32 lowercase letters or digits; may include . _ - after the first character.",
  "setup.usernamePlaceholder": "e.g. owner",
  "setup.displayNameLabel": "Display name (optional)",
  "setup.displayNamePlaceholder": "e.g. Family Admin",
  "setup.passwordLabel": "Admin password",
  "setup.passwordHint": "At least 10 characters. Mix letters, numbers, and symbols.",
  "setup.passwordPlaceholder": "Enter at least 10 characters",
  "setup.confirmPasswordLabel": "Confirm password",
  "setup.confirmPasswordPlaceholder": "Re-enter password",
  "setup.submit": "Complete setup & sign in",
  "setup.submitting": "Initializing…",
  "setup.alreadyInitializedAction": "Go to sign in",

  // Login page
  "login.title": "Administrator Sign In",
  "login.description": "Only administrator accounts can access this console. Standard members use the native client.",
  "login.usernameLabel": "Username",
  "login.usernamePlaceholder": "Enter username",
  "login.passwordLabel": "Password",
  "login.passwordPlaceholder": "Enter password",
  "login.submit": "Sign in",
  "login.submitting": "Signing in…",
  "login.sessionExpiredNotice": "Your session expired or was signed out. Please sign in again.",

  // Forbidden page
  "forbidden.title": "Administrator Access Required",
  "forbidden.description": "This account has the standard member role and cannot access administrative views. Use the native client for music playback, or sign out to switch to an administrator account.",
  "forbidden.accountSummary": "Current account",
  "forbidden.signOutAction": "Sign out and switch account",

  // Members page
  "users.title": "Members",
  "users.subtitle": "Create household accounts, toggle account status, reset passwords, and revoke active devices. Personal listening history is never exposed here.",
  "users.statActiveUsers": "Active accounts",
  "users.statActiveAdmins": "Active admins",
  "users.statLoaded": "Loaded members",
  "users.createButton": "New member",
  "users.searchPlaceholder": "Filter loaded members by username or name…",
  "users.roleFilterLabel": "Role filter",
  "users.statusFilterLabel": "Status filter",
  "users.filterAll": "All",
  "users.colMember": "Member",
  "users.colRole": "Role",
  "users.colStatus": "Status",
  "users.colLastLogin": "Last sign-in",
  "users.colActions": "Actions",
  "users.manageAction": "Manage",
  "users.selfBadge": "You",
  "users.emptyTitle": "No members found",
  "users.emptyBody": "No member records were returned. Try refreshing or creating a member.",
  "users.noMatchTitle": "No matching members",
  "users.noMatchBody": "No loaded members match the current search or filter criteria.",
  "users.privacyNote": "Privacy boundary: member records include only identity, role, status, and last sign-in timestamp—never personal listening history.",

  // Create member
  "createMember.title": "Create Household Member",
  "createMember.description": "Public registration and invite codes are disabled. Only administrators create accounts.",
  "createMember.usernameLabel": "Username",
  "createMember.usernameHint": "3–32 lowercase letters or digits; may include . _ -.",
  "createMember.displayNameLabel": "Display name (optional)",
  "createMember.displayNamePlaceholder": "Defaults to username if blank",
  "createMember.roleLabel": "Role",
  "createMember.roleMemberDesc": "Client music playback and own password/device management only",
  "createMember.roleAdminDesc": "Full access to this administration console",
  "createMember.passwordLabel": "Initial password",
  "createMember.passwordHint": "At least 10 characters. Share securely with the member.",
  "createMember.confirmPasswordLabel": "Confirm initial password",
  "createMember.submit": "Create member",
  "createMember.submitting": "Creating…",
  "createMember.success": "Member created and list refreshed.",

  // Member detail drawer
  "memberDetail.title": "Member Details",
  "memberDetail.memberId": "Member ID",
  "memberDetail.username": "Username",
  "memberDetail.displayName": "Display name",
  "memberDetail.role": "Role",
  "memberDetail.status": "Status",
  "memberDetail.lastLogin": "Last sign-in",
  "memberDetail.statusSection": "Account Status",
  "memberDetail.disableButton": "Disable account",
  "memberDetail.enableButton": "Enable account",
  "memberDetail.disableHint": "Disabling immediately revokes all active sessions and blocks sign-in.",
  "memberDetail.enableHint": "Enabling allows sign-in again; previously revoked sessions stay invalid.",
  "memberDetail.resetSection": "Reset Password",
  "memberDetail.resetNewPassword": "New password",
  "memberDetail.resetConfirmPassword": "Confirm new password",
  "memberDetail.resetButton": "Reset password",
  "memberDetail.resetHint": "Resetting immediately revokes all active sessions for this member.",
  "memberDetail.sessionsSection": "Active Devices & Sessions",
  "memberDetail.sessionsEmptyTitle": "No active devices",
  "memberDetail.sessionsEmptyBody": "This member has no active sessions.",
  "memberDetail.revokeSession": "Revoke",
  "memberDetail.deviceUnnamed": "Unnamed device",
  "memberDetail.sessionAccessExp": "Access expires",
  "memberDetail.sessionRefreshExp": "Refresh expires",
  "memberDetail.sessionAbsExp": "Absolute expiry",
  "memberDetail.statusUpdated": "Member status updated.",
  "memberDetail.passwordResetDone": "Password reset and all previous sessions revoked.",
  "memberDetail.sessionRevoked": "Device session revoked.",

  // Confirm dialogs
  "confirm.disableTitle": "Disable member account?",
  "confirm.disableBody": "All active sessions for this member will be revoked immediately. The server blocks disabling the last active administrator.",
  "confirm.disableSelfWarning": "Warning: You are disabling your own administrator account. You will be signed out immediately.",
  "confirm.disableAction": "Disable account",
  "confirm.enableTitle": "Enable member account?",
  "confirm.enableBody": "This member will be allowed to sign in again with valid credentials.",
  "confirm.enableAction": "Enable account",
  "confirm.resetTitle": "Reset member password?",
  "confirm.resetBody": "All active sessions for this member will be revoked immediately. They must sign in with the new password.",
  "confirm.resetSelfWarning": "Warning: You are resetting your own password. Your current session will end immediately.",
  "confirm.resetAction": "Reset password",
  "confirm.revokeTitle": "Revoke device session?",
  "confirm.revokeBody": "This device will immediately lose access and cannot refresh its session.",
  "confirm.revokeSelfWarning": "Warning: You are revoking your current browser session and will be signed out immediately.",
  "confirm.revokeAction": "Revoke session",

  // Audit page
  "audit.title": "Governance Audit Summary",
  "audit.subtitle": "Recent sanitized security and account governance events. Passwords, tokens, and listening history are never logged.",
  "audit.searchPlaceholder": "Filter by action, status code, or request ID…",
  "audit.outcomeFilterLabel": "Outcome filter",
  "audit.colTime": "Timestamp",
  "audit.colAction": "Action",
  "audit.colOutcome": "Outcome",
  "audit.colCode": "Code",
  "audit.colRequestId": "Request ID",
  "audit.emptyTitle": "No audit entries",
  "audit.emptyBody": "No governance audit events have been recorded yet.",
  "audit.noMatchTitle": "No matching audit entries",
  "audit.noMatchBody": "Adjust your search query or outcome filter.",

  // Account page
  "account.title": "My Account & Devices",
  "account.subtitle": "Update your administrator password or revoke your own active sessions.",
  "account.profileSection": "Account Summary",
  "account.passwordSection": "Change Password",
  "account.passwordDesc": "Rotates your current browser session credentials and revokes all of your other devices.",
  "account.currentPasswordLabel": "Current password",
  "account.newPasswordLabel": "New password",
  "account.confirmNewPasswordLabel": "Confirm new password",
  "account.changePasswordSubmit": "Update password",
  "account.changePasswordSubmitting": "Updating…",
  "account.changePasswordSuccess": "Password updated. Your current session was rotated and other devices were signed out.",
  "account.sessionsSection": "My Active Devices",
  "account.sessionsEmptyTitle": "No active sessions",
  "account.sessionsEmptyBody": "No active sessions were returned. Try refreshing.",

  // Status feedback states
  "feedback.errorTitle": "Request failed",
  "feedback.abortedTitle": "Request interrupted",
  "feedback.abortedBody": "The request was canceled or interrupted before completion. You can safely retry.",
  "feedback.networkError": "Unable to reach the server. Check connectivity and server availability.",
  "feedback.contractError": "Server response did not match the API contract. Rendering was blocked safely.",
  "feedback.rateLimitRetry": "Too many requests. Please wait about {seconds} seconds and try again.",

  // Validation errors
  "val.setup_token_required": "Enter the setup token.",
  "val.setup_token_length": "Setup token must be 16–256 characters.",
  "val.username_required": "Enter a username.",
  "val.username_format": "Use 3–32 lowercase letters or digits; . _ - allowed after the first character.",
  "val.display_name_length": "Display name must be 64 characters or fewer.",
  "val.password_required": "Enter a password.",
  "val.password_min_length": "Password must be at least 10 characters.",
  "val.password_max_length": "Password exceeds the maximum length (128 characters / 512 bytes).",
  "val.password_confirm_mismatch": "Passwords do not match.",
  "val.current_password_required": "Enter your current password.",

  // Backend error codes
  "err.invalid_bootstrap_token": "Invalid setup token. Check bootstrap.token or EASYMUSIC_BOOTSTRAP_TOKEN.",
  "err.already_initialized": "This server is already initialized. Sign in with an administrator account.",
  "err.invalid_credentials": "Incorrect username or password.",
  "err.unauthorized": "Your session is missing or invalid. Please sign in again.",
  "err.session_expired": "Your session expired. Please sign in again.",
  "err.session_revoked": "Your session was revoked. Please sign in again.",
  "err.forbidden": "Administrator permission is required.",
  "err.csrf_rejected": "Cross-site security check failed. Refresh the page and try again.",
  "err.rate_limited": "Too many requests. Please wait before retrying.",
  "err.username_conflict": "That username already exists. Choose another username.",
  "err.last_active_admin": "At least one active administrator must remain enabled.",
  "err.validation_error": "One or more fields did not pass validation.",
  "err.not_found": "The target account or device session no longer exists.",
  "err.service_unavailable": "Service temporarily unavailable. Try again shortly.",

  // Audit action labels
  "auditAction.bootstrap.admin": "Initial admin bootstrap",
  "auditAction.auth.login": "Sign in",
  "auditAction.auth.logout": "Sign out",
  "auditAction.auth.refresh": "Session refresh",
  "auditAction.auth.change_password": "Own password change",
  "auditAction.auth.revoke_session": "Own device revoked",
  "auditAction.member.create": "Member created",
  "auditAction.member.enable": "Member enabled",
  "auditAction.member.disable": "Member disabled",
  "auditAction.member.reset_password": "Member password reset",
  "auditAction.member.revoke_session": "Admin revoked device",
}

export const MESSAGES: Record<Locale, Record<MessageKey, string>> = {
  "zh-CN": zhMessages,
  en: enMessages,
}

export function t(locale: Locale, key: MessageKey): string {
  return MESSAGES[locale][key]
}

export function translateValidation(locale: Locale, key: ValidationErrorKey): string {
  const fullKey = `val.${key}` as MessageKey
  return MESSAGES[locale][fullKey]
}

export function translateProblemCode(
  locale: Locale,
  code: string | undefined,
  fallbackDetail: string,
  retryAfterSeconds?: number,
): string {
  if (code === "rate_limited" && retryAfterSeconds && retryAfterSeconds > 0) {
    return t(locale, "feedback.rateLimitRetry").replace("{seconds}", String(retryAfterSeconds))
  }
  if (code) {
    const key = `err.${code}` as MessageKey
    if (key in MESSAGES[locale]) {
      return MESSAGES[locale][key]
    }
  }
  return fallbackDetail
}

export function translateAuditAction(locale: Locale, action: string): string {
  const key = `auditAction.${action}` as MessageKey
  if (key in MESSAGES[locale]) {
    return MESSAGES[locale][key]
  }
  return action
}
