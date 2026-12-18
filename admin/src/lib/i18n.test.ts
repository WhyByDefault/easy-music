import { describe, it } from "node:test"
import assert from "node:assert/strict"
import {
  LOCALE_STORAGE_KEY,
  MESSAGES,
  persistLocale,
  resolveInitialLocale,
  translateProblemCode,
} from "./i18n.ts"

describe("i18n dictionary and locale persistence", () => {
  it("has complete key parity between zh-CN and en", () => {
    const zhKeys = Object.keys(MESSAGES["zh-CN"]).sort()
    const enKeys = Object.keys(MESSAGES.en).sort()
    assert.deepEqual(enKeys, zhKeys)
    for (const key of zhKeys) {
      assert.ok(MESSAGES["zh-CN"][key as keyof typeof MESSAGES["zh-CN"]].length > 0)
      assert.ok(MESSAGES.en[key as keyof typeof MESSAGES.en].length > 0)
    }
  })

  it("persists only locale preference to storage and resolves fallback cleanly", () => {
    const store = new Map<string, string>()
    const mockStorage = {
      getItem: (k: string) => store.get(k) ?? null,
      setItem: (k: string, v: string) => {
        store.set(k, v)
      },
    }
    assert.equal(resolveInitialLocale(mockStorage, "en-US"), "en")
    assert.equal(resolveInitialLocale(mockStorage, "zh-CN"), "zh-CN")
    persistLocale(mockStorage, "en")
    assert.equal(store.size, 1)
    assert.equal(store.get(LOCALE_STORAGE_KEY), "en")
    assert.equal(resolveInitialLocale(mockStorage, "zh-CN"), "en")
  })

  it("formats rate limit retry guidance in both locales", () => {
    assert.match(translateProblemCode("zh-CN", "rate_limited", "limit", 42), /42/)
    assert.match(translateProblemCode("en", "rate_limited", "limit", 42), /42/)
  })
})
