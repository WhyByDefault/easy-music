import type { ReactNode } from "react"
import { t, type Locale } from "../lib/i18n.ts"
import { StatusFeedback } from "./StatusFeedback.tsx"

export interface DataListColumn<T> {
  key: string
  header: string
  align?: "left" | "right"
  render: (item: T) => ReactNode
}

interface DataListProps<T> {
  locale: Locale
  items: readonly T[]
  totalRawCount: number
  getKey: (item: T) => string
  columns: readonly DataListColumn<T>[]
  renderCard: (item: T) => ReactNode
  loading: boolean
  error?: { kind: "error" | "aborted"; message: string; requestId?: string } | null
  emptyTitle: string
  emptyDescription: string
  emptyAction?: ReactNode
  noMatchTitle: string
  noMatchDescription: string
  onResetFilters?: () => void
  onRetry?: () => void
  hasMore?: boolean
  loadingMore?: boolean
  onLoadMore?: () => void
  toolbar?: ReactNode
  caption?: string
}

/**
 * 公共数据列表样板：桌面渲染语义表格，手机窄屏切换卡片（保留名称/状态/主操作），内置空态、无匹配、失败与分页加载。
 */
export function DataList<T>({
  locale,
  items,
  totalRawCount,
  getKey,
  columns,
  renderCard,
  loading,
  error,
  emptyTitle,
  emptyDescription,
  emptyAction,
  noMatchTitle,
  noMatchDescription,
  onResetFilters,
  onRetry,
  hasMore = false,
  loadingMore = false,
  onLoadMore,
  toolbar,
  caption,
}: DataListProps<T>) {
  return (
    <section className="em-surface rounded-xl overflow-hidden">
      {toolbar ? (
        <div className="border-b border-[#e2e5e0] bg-[#fafaf8] px-4 py-3">{toolbar}</div>
      ) : null}

      {loading && totalRawCount === 0 ? (
        <StatusFeedback kind="loading" locale={locale} />
      ) : error && totalRawCount === 0 ? (
        <div className="p-4">
          <StatusFeedback
            kind={error.kind}
            locale={locale}
            description={error.message}
            requestId={error.requestId}
            onRetry={onRetry}
          />
        </div>
      ) : totalRawCount === 0 ? (
        <div className="p-4">
          <StatusFeedback
            kind="empty"
            locale={locale}
            title={emptyTitle}
            description={emptyDescription}
            action={emptyAction}
          />
        </div>
      ) : (
        <>
          {items.length === 0 ? (
            <div className="p-4">
              <StatusFeedback
                kind="no-match"
                locale={locale}
                title={noMatchTitle}
                description={noMatchDescription}
                action={
                  onResetFilters ? (
                    <button
                      type="button"
                      className="em-btn em-btn-secondary em-btn-sm"
                      onClick={onResetFilters}
                    >
                      {t(locale, "app.clearFilter")}
                    </button>
                  ) : undefined
                }
              />
            </div>
          ) : (
            <>
              {/* 桌面表格 */}
              <div className="hidden md:block overflow-x-auto">
                <table className="w-full border-collapse text-left text-sm">
                  {caption ? <caption className="sr-only">{caption}</caption> : null}
                  <thead>
                    <tr className="border-b border-[#e2e5e0] bg-[#f7f7f5] text-xs font-semibold text-[#4a534e]">
                      {columns.map((col) => (
                        <th
                          key={col.key}
                          scope="col"
                          className={`px-4 py-3 ${col.align === "right" ? "text-right" : "text-left"}`}
                        >
                          {col.header}
                        </th>
                      ))}
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-[#e2e5e0]">
                    {items.map((item) => (
                      <tr key={getKey(item)} className="bg-white hover:bg-[#fafaf8]">
                        {columns.map((col) => (
                          <td
                            key={col.key}
                            className={`px-4 py-3.5 align-middle ${
                              col.align === "right" ? "text-right" : "text-left"
                            }`}
                          >
                            {col.render(item)}
                          </td>
                        ))}
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>

              {/* 手机窄屏卡片 */}
              <ul className="divide-y divide-[#e2e5e0] md:hidden" aria-label={caption}>
                {items.map((item) => (
                  <li key={getKey(item)} className="bg-white p-4">
                    {renderCard(item)}
                  </li>
                ))}
              </ul>
            </>
          )}

          {hasMore && onLoadMore ? (
            <div className="flex items-center justify-center border-t border-[#e2e5e0] bg-[#fafaf8] px-4 py-3">
              <button
                type="button"
                disabled={loadingMore}
                className="em-btn em-btn-secondary em-btn-sm"
                onClick={onLoadMore}
              >
                {loadingMore ? t(locale, "app.loadingMore") : t(locale, "app.loadMore")}
              </button>
            </div>
          ) : null}
        </>
      )}
    </section>
  )
}
