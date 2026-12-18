declare module "node:test" {
  export function describe(name: string, fn: () => void | Promise<void>): void
  export function it(name: string, fn: () => void | Promise<void>): void
}

declare module "node:assert/strict" {
  interface AssertStrict {
    equal<T>(actual: unknown, expected: T, message?: string): asserts actual is T
    deepEqual<T>(actual: unknown, expected: T, message?: string): asserts actual is T
    ok(value: unknown, message?: string): asserts value
    match(value: string, regExp: RegExp, message?: string): void
    rejects(
      block: (() => Promise<unknown>) | Promise<unknown>,
      error?: RegExp | ((err: unknown) => boolean),
      message?: string,
    ): Promise<void>
  }
  const assert: AssertStrict
  export default assert
}
