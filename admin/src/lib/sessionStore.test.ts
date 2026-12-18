import { describe, it } from "node:test"
import assert from "node:assert/strict"
import { appSessionReducer, createInitialAppSessionState } from "./sessionStore.ts"

const sampleAdmin = {
  id: "aaaaaaaaaaaaaaaaaaaaaa",
  username: "owner",
  displayName: "Family Admin",
  role: "admin" as const,
  status: "active" as const,
}

const sampleSession = {
  id: "bbbbbbbbbbbbbbbbbbbbbb",
  transport: "cookie" as const,
  deviceName: "Web Admin",
  accessExpiresAt: "2026-12-18T18:00:00Z",
  refreshExpiresAt: "2027-01-17T18:00:00Z",
  absoluteExpiresAt: "2027-03-18T18:00:00Z",
}

describe("sessionStore protected memory wiping", () => {
  it("immediately wipes all protected data when session becomes unauthorized or forbidden or logged out", () => {
    let state = createInitialAppSessionState()
    state = appSessionReducer(state, {
      type: "SET_AUTHENTICATED",
      user: sampleAdmin,
      session: sampleSession,
      adminStatus: { initialized: true, activeUsers: 2, activeAdmins: 1 },
    })
    state = appSessionReducer(state, {
      type: "SET_MEMBERS",
      items: [sampleAdmin],
      nextCursor: "cccccccccccccccccccccc",
      append: false,
    })
    state = appSessionReducer(state, { type: "SELECT_MEMBER", memberId: sampleAdmin.id })
    state = appSessionReducer(state, {
      type: "SET_MEMBER_SESSIONS",
      memberId: sampleAdmin.id,
      items: [sampleSession],
    })
    state = appSessionReducer(state, { type: "SET_OWN_SESSIONS", items: [sampleSession] })
    state = appSessionReducer(state, {
      type: "SET_AUDIT",
      items: [
        {
          occurredAt: "2026-12-18T17:00:00Z",
          action: "member.create",
          outcome: "success",
          code: "ok",
          requestId: "req-1",
        },
      ],
      nextCursor: "12",
      append: false,
    })

    assert.equal(state.protectedData.members.length, 1)
    assert.equal(state.protectedData.auditItems.length, 1)

    // 401 未授权清空全部受保护数据
    const unauth = appSessionReducer(state, { type: "CLEAR_PROTECTED_ON_UNAUTHORIZED" })
    assert.equal(unauth.phase, "unauthenticated")
    assert.equal(unauth.user, null)
    assert.equal(unauth.protectedData.adminStatus, null)
    assert.deepEqual(unauth.protectedData.members, [])
    assert.deepEqual(unauth.protectedData.memberSessions, {})
    assert.deepEqual(unauth.protectedData.ownSessions, [])
    assert.deepEqual(unauth.protectedData.auditItems, [])

    // 403 权限不足清空全部控制台数据，保留用户身份横幅
    const forbidden = appSessionReducer(state, { type: "CLEAR_PROTECTED_ON_FORBIDDEN" })
    assert.equal(forbidden.phase, "forbidden")
    assert.equal(forbidden.protectedData.adminStatus, null)
    assert.deepEqual(forbidden.protectedData.members, [])
    assert.deepEqual(forbidden.protectedData.auditItems, [])

    // 退出登录清空全部受保护数据
    const loggedOut = appSessionReducer(state, { type: "LOGOUT_COMPLETE" })
    assert.equal(loggedOut.phase, "unauthenticated")
    assert.equal(loggedOut.user, null)
    assert.deepEqual(loggedOut.protectedData.members, [])
  })

  it("patches loaded member status in place without losing pagination or selected member", () => {
    const secondPageMember = {
      id: "dddddddddddddddddddddd",
      username: "alice",
      displayName: "Alice",
      role: "member" as const,
      status: "active" as const,
    }
    let state = createInitialAppSessionState()
    state = appSessionReducer(state, {
      type: "SET_AUTHENTICATED",
      user: sampleAdmin,
      session: sampleSession,
      adminStatus: null,
    })
    assert.equal(state.protectedData.adminStatus, null)

    state = appSessionReducer(state, {
      type: "SET_MEMBERS",
      items: [sampleAdmin],
      nextCursor: "cursor-page-2",
      append: false,
    })
    state = appSessionReducer(state, {
      type: "SET_MEMBERS",
      items: [secondPageMember],
      nextCursor: "cursor-page-3",
      append: true,
    })
    state = appSessionReducer(state, {
      type: "SELECT_MEMBER",
      memberId: secondPageMember.id,
    })

    state = appSessionReducer(state, {
      type: "PATCH_MEMBER_STATUS",
      memberId: secondPageMember.id,
      status: "disabled",
    })
    assert.equal(state.protectedData.members.length, 2)
    assert.equal(state.protectedData.membersNextCursor, "cursor-page-3")
    assert.equal(state.protectedData.selectedMemberId, secondPageMember.id)
    assert.equal(state.protectedData.members[1]?.status, "disabled")
  })
})
