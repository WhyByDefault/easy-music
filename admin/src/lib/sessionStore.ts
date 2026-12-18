import type {
  AdminStatus,
  AuditSummary,
  AuthUser,
  ServiceInfo,
  SessionMeta,
} from "../../contract/wire.ts"
import type { AuthPhase } from "./router.ts"

export interface ProtectedConsoleData {
  adminStatus: AdminStatus | null
  members: AuthUser[]
  membersNextCursor: string | null
  selectedMemberId: string | null
  memberSessions: Record<string, SessionMeta[]>
  ownSessions: SessionMeta[]
  auditItems: AuditSummary[]
  auditNextCursor: string | null
}

export interface AppSessionState {
  phase: AuthPhase
  user: AuthUser | null
  session: SessionMeta | null
  serviceInfo: ServiceInfo | null
  protectedData: ProtectedConsoleData
}

export function createEmptyProtectedData(): ProtectedConsoleData {
  return {
    adminStatus: null,
    members: [],
    membersNextCursor: null,
    selectedMemberId: null,
    memberSessions: {},
    ownSessions: [],
    auditItems: [],
    auditNextCursor: null,
  }
}

export function createInitialAppSessionState(): AppSessionState {
  return {
    phase: "booting",
    user: null,
    session: null,
    serviceInfo: null,
    protectedData: createEmptyProtectedData(),
  }
}

export type SessionAction =
  | { type: "SET_UNINITIALIZED"; serviceInfo?: ServiceInfo | null }
  | { type: "SET_UNAUTHENTICATED"; serviceInfo?: ServiceInfo | null }
  | {
      type: "SET_FORBIDDEN"
      user: AuthUser | null
      session: SessionMeta | null
      serviceInfo?: ServiceInfo | null
    }
  | {
      type: "SET_AUTHENTICATED"
      user: AuthUser
      session: SessionMeta
      adminStatus: AdminStatus | null
      serviceInfo?: ServiceInfo | null
    }
  | {
      type: "UPDATE_CURRENT_SESSION"
      user: AuthUser
      session: SessionMeta
    }
  | { type: "SET_ADMIN_STATUS"; adminStatus: AdminStatus }
  | { type: "SET_MEMBERS"; items: AuthUser[]; nextCursor: string | null; append: boolean }
  | { type: "PATCH_MEMBER_STATUS"; memberId: string; status: "active" | "disabled" }
  | { type: "SELECT_MEMBER"; memberId: string | null }
  | { type: "SET_MEMBER_SESSIONS"; memberId: string; items: SessionMeta[] }
  | { type: "SET_OWN_SESSIONS"; items: SessionMeta[] }
  | { type: "SET_AUDIT"; items: AuditSummary[]; nextCursor: string | null; append: boolean }
  | { type: "CLEAR_PROTECTED_ON_UNAUTHORIZED" }
  | { type: "CLEAR_PROTECTED_ON_FORBIDDEN" }
  | { type: "LOGOUT_COMPLETE" }

/**
 * 集中式会话与受保护数据状态机。
 * 任何退出、401 会话失效、403 权限变化、管理员自我停用/重置密码均会同步清空全部受保护内存数据。
 */
export function appSessionReducer(
  state: AppSessionState,
  action: SessionAction,
): AppSessionState {
  switch (action.type) {
    case "SET_UNINITIALIZED":
      return {
        phase: "uninitialized",
        user: null,
        session: null,
        serviceInfo: action.serviceInfo !== undefined ? action.serviceInfo : state.serviceInfo,
        protectedData: createEmptyProtectedData(),
      }
    case "SET_UNAUTHENTICATED":
      return {
        phase: "unauthenticated",
        user: null,
        session: null,
        serviceInfo: action.serviceInfo !== undefined ? action.serviceInfo : state.serviceInfo,
        protectedData: createEmptyProtectedData(),
      }
    case "SET_FORBIDDEN":
      return {
        phase: "forbidden",
        user: action.user,
        session: action.session,
        serviceInfo: action.serviceInfo !== undefined ? action.serviceInfo : state.serviceInfo,
        protectedData: createEmptyProtectedData(),
      }
    case "SET_AUTHENTICATED":
      return {
        phase: "authenticated",
        user: action.user,
        session: action.session,
        serviceInfo: action.serviceInfo !== undefined ? action.serviceInfo : state.serviceInfo,
        protectedData: {
          ...state.protectedData,
          adminStatus: action.adminStatus,
        },
      }
    case "UPDATE_CURRENT_SESSION":
      return {
        ...state,
        user: action.user,
        session: action.session,
      }
    case "SET_ADMIN_STATUS":
      if (state.phase !== "authenticated") return state
      return {
        ...state,
        protectedData: {
          ...state.protectedData,
          adminStatus: action.adminStatus,
        },
      }
    case "SET_MEMBERS": {
      if (state.phase !== "authenticated") return state
      const merged = action.append
        ? deduplicateById([...state.protectedData.members, ...action.items])
        : action.items
      return {
        ...state,
        protectedData: {
          ...state.protectedData,
          members: merged,
          membersNextCursor: action.nextCursor,
        },
      }
    }
    case "PATCH_MEMBER_STATUS": {
      if (state.phase !== "authenticated") return state
      return {
        ...state,
        protectedData: {
          ...state.protectedData,
          members: state.protectedData.members.map((item) =>
            item.id === action.memberId ? { ...item, status: action.status } : item,
          ),
        },
      }
    }
    case "SELECT_MEMBER":
      if (state.phase !== "authenticated") return state
      return {
        ...state,
        protectedData: {
          ...state.protectedData,
          selectedMemberId: action.memberId,
        },
      }
    case "SET_MEMBER_SESSIONS":
      if (state.phase !== "authenticated") return state
      return {
        ...state,
        protectedData: {
          ...state.protectedData,
          memberSessions: {
            ...state.protectedData.memberSessions,
            [action.memberId]: action.items,
          },
        },
      }
    case "SET_OWN_SESSIONS":
      if (state.phase !== "authenticated") return state
      return {
        ...state,
        protectedData: {
          ...state.protectedData,
          ownSessions: action.items,
        },
      }
    case "SET_AUDIT":
      if (state.phase !== "authenticated") return state
      return {
        ...state,
        protectedData: {
          ...state.protectedData,
          auditItems: action.append
            ? [...state.protectedData.auditItems, ...action.items]
            : action.items,
          auditNextCursor: action.nextCursor,
        },
      }
    case "CLEAR_PROTECTED_ON_UNAUTHORIZED":
    case "LOGOUT_COMPLETE":
      return {
        phase: "unauthenticated",
        user: null,
        session: null,
        serviceInfo: state.serviceInfo,
        protectedData: createEmptyProtectedData(),
      }
    case "CLEAR_PROTECTED_ON_FORBIDDEN":
      return {
        phase: "forbidden",
        user: state.user,
        session: state.session,
        serviceInfo: state.serviceInfo,
        protectedData: createEmptyProtectedData(),
      }
  }
}

function deduplicateById<T extends { id: string }>(items: T[]): T[] {
  const seen = new Set<string>()
  const out: T[] = []
  for (const item of items) {
    if (seen.has(item.id)) continue
    seen.add(item.id)
    out.push(item)
  }
  return out
}
