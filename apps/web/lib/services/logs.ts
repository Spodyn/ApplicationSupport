import type { LogFilters, LogKind, LogOptions, LogPage } from "@/lib/domain/logs"

export interface LogRepository {
  search(kind: LogKind, filters: LogFilters, cursor?: string, limit?: number): Promise<LogPage>
  options(kind: LogKind): Promise<LogOptions>
}
