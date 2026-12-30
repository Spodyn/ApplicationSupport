import type { AnalyticsKpis, AnalyticsResult } from "@/lib/domain/analytics"
import type { ExportSheet } from "@/lib/services/analytics-export"
import { channelLabels } from "@/lib/domain/labels"

type Translate = (key: string, values?: Record<string, unknown>) => string

export const kpiLabels: Record<keyof AnalyticsKpis, string> = {
  created: "Utworzone",
  resolved: "Rozwiązane",
  ignored: "Zignorowane",
  claimed: "Przejęte",
  backlog: "Aktualny backlog",
  slaFirstResponsePercentage: "SLA – pierwsza odpowiedź",
  breachedSla: "Przekroczony SLA pierwszej odpowiedzi",
  historicalSupportBreachedCases: "Sprawy z historycznym naruszeniem SLA odpowiedzi",
  nextResponseBreachedCases: "Sprawy z naruszeniem SLA kolejnej odpowiedzi",
  averageClaimMinutes: "Śr. czas przejęcia",
  averageFirstResponseMinutes: "Śr. pierwsza odpowiedź",
  averageResolutionMinutes: "Śr. całkowity czas rozwiązania",
  averageWorkingResolutionMinutes: "Śr. czas pracy do rozwiązania",
  notApplicable: "Nie dotyczy",
  spam: "Spam",
}

/** Percentages are exported as shares from 0 to 1 and durations in minutes, unrounded. */
export function analyticsExportSheets(data: AnalyticsResult, t: Translate, customerLabel: (id: string | undefined, name: string) => string): ExportSheet[] {
  const kpiKeys = Object.keys(kpiLabels) as (keyof AnalyticsKpis)[]
  const sheets: ExportSheet[] = [
    {
      name: t("Zakres"),
      header: [t("Pole"), t("Wartość")],
      rows: [
        [t("Data od"), data.filters.dateFrom],
        [t("Data do"), data.filters.dateTo],
        [t("Strefa czasowa"), data.reportingTimezone],
        [t("Dane z"), data.lastUpdatedAt],
        [t("Jednostki"), t("Czasy w minutach; udziały od 0 do 1.")],
      ],
    },
    {
      name: t("Wskaźniki"),
      header: [t("Wskaźnik"), t("Wartość"), t("Poprzedni okres")],
      rows: kpiKeys.map((key) => [t(kpiLabels[key]), data.kpis[key], data.comparison?.kpis[key] ?? null]),
    },
    {
      name: t("Dziennie"),
      header: [t("Data"), t("Utworzone"), t("Rozwiązane"), "Backlog", t("W terminie"), t("Przekroczony termin"), t("Oczekujące"), t("Średnia"), t("Mediana / P50"), "P90"],
      rows: data.timeSeries.map((point, index) => {
        const sla = data.slaTimeSeries[index]
        const response = data.responseTimeSeries[index]
        return [point.date, point.created, point.resolved, point.backlog, sla?.met ?? null, sla?.breached ?? null, sla?.pending ?? null,
          response?.averageMinutes ?? null, response?.medianMinutes ?? null, response?.p90Minutes ?? null]
      }),
    },
    {
      name: t("Klienci"),
      header: [t("Klient"), t("Utworzone"), t("Rozwiązane"), t("Nie dotyczy"), "Spam", t("SLA – pierwsza odpowiedź"), t("Śr. odpowiedź"), t("Śr. rozwiązanie")],
      rows: data.clientPerformance.map((item) => [customerLabel(item.customerId, item.customerName), item.created, item.resolved,
        item.notApplicable, item.spam, item.slaPercentage, item.averageResponseMinutes, item.averageResolutionMinutes]),
    },
    {
      name: t("Tagi"),
      header: [t("Tag"), t("Rozwiązane"), t("Udział"), t("Poprzedni okres"), t("SLA – pierwsza odpowiedź"), t("Śr. rozwiązanie")],
      rows: data.tagPerformance.map((item) => [item.tag ?? t("Bez tagu"), item.resolved, item.share, item.previousResolved ?? null,
        item.slaPercentage, item.averageResolutionMinutes]),
    },
    {
      name: t("Użytkownicy"),
      header: [t("Użytkownik"), t("Aktualnie przypisane"), t("Przejęte"), t("Rozwiązane"), t("Nie dotyczy"), "Spam", t("Śr. przejęcie"), t("Mediana odpowiedzi"), t("P90 odpowiedzi"), t("Śr. rozwiązanie"), t("SLA – pierwsza odpowiedź")],
      rows: data.userPerformance.map((item) => [item.userName, item.currentlyAssigned, item.claimed, item.resolved, item.notApplicable,
        item.spam, item.averageClaimMinutes, item.medianResponseMinutes, item.p90ResponseMinutes, item.averageResolutionMinutes, item.slaPercentage]),
    },
    {
      name: t("Rozkłady"),
      header: [t("Wymiar"), t("Wartość"), t("Liczba"), t("Udział")],
      rows: [
        ...data.sourceDistribution.map((item) => [t("Źródło"), item.label, item.value, item.percentage]),
        ...data.statusDistribution.map((item) => [t("Status"), t(item.label), item.value, item.percentage]),
        ...data.backlogAgeDistribution.map((item) => [t("Wiek backlogu"), t(item.label), item.value, null]),
      ],
    },
  ]
  if (data.currentWork) {
    sheets.push({
      name: t("Aktualna praca"),
      header: ["Case", t("Klient"), t("Platforma"), t("Kanał"), t("Status"), t("Właściciel"), "SLA", t("Utworzono")],
      rows: data.currentWork.map((item) => [item.reference, customerLabel(item.customerId, item.customerName), channelLabels[item.platform],
        item.sourceChannel, t(item.statusLabel), item.userName ?? t("Nieprzypisany"),
        item.operationalDeadlineState ? `${item.operationalDeadlineKind ?? ""} ${item.operationalDeadlineState}`.trim() : null, item.createdAt]),
    })
  }
  return sheets
}
