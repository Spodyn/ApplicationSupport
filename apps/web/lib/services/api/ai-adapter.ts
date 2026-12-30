import type {
  ApiAiSettingsServiceAdminView, ApiAiSettingsServiceStatus, ApiTranslationServiceCaseTranslations, ApiTranslationServiceItem, ApiTransport,
} from "@usi/api-client/generated"
import { createApiClient } from "@usi/api-client/generated"
import { groupTranslations, type AiAdminSettings, type AiStatus, type CaseTranslations, type MessageTranslation } from "@/lib/domain/ai"
import type { AiRepository } from "../ai"
import { browserApiTransport } from "./http-transport"

export function mapAiStatus(view: ApiAiSettingsServiceStatus): AiStatus {
  return {
    aiAvailable: view.aiAvailable,
    aiQuotaExhausted: view.aiQuotaExhausted,
    translationAvailable: view.translationAvailable,
    translationLimitReached: view.translationLimitReached,
    targetLanguage: view.targetLanguage ?? "pl",
    topics: view.topics ?? [],
    caseTagsAvailable: view.caseTagsAvailable ?? false,
    aiLimitReached: view.aiLimitReached ?? false,
  }
}

export function mapAiAdminSettings(view: ApiAiSettingsServiceAdminView): AiAdminSettings {
  return {
    aiEnabled: view.aiEnabled,
    translationEnabled: view.translationEnabled,
    translationMonthlyLimit: view.translationMonthlyLimit,
    topics: view.topics ?? [],
    version: view.version,
    aiConfigured: view.aiConfigured,
    aiProvider: view.aiProvider ?? undefined,
    aiQuotaExhausted: view.aiQuotaExhausted,
    translationConfigured: view.translationConfigured,
    translationUsedThisMonth: view.translationUsedThisMonth,
    translationWarning: view.translationWarning,
    tagOnClose: view.tagOnClose ?? false,
    aiLimitCents: view.aiLimitCents ?? 0,
    aiCostMicroUsd: view.aiCostMicroUsd ?? 0,
    aiRequestsThisMonth: view.aiRequestsThisMonth ?? 0,
  }
}

export function mapMessageTranslation(view: ApiTranslationServiceItem): MessageTranslation {
  return {
    messageId: view.messageId ?? "",
    direction: view.direction === "OUTBOUND" ? "outbound" : "inbound",
    sourceLanguage: view.sourceLanguage ?? undefined,
    targetLanguage: view.targetLanguage ?? undefined,
    text: view.text ?? undefined,
  }
}

export function mapCaseTranslations(view: ApiTranslationServiceCaseTranslations): CaseTranslations {
  return groupTranslations(view.targetLanguage ?? "pl", (view.items ?? []).map(mapMessageTranslation))
}

export function createAiRepository(transport: ApiTransport): AiRepository {
  const client = createApiClient(transport)
  return {
    async status() {
      return mapAiStatus(await client.apiAiControllerStatus())
    },
    async adminSettings() {
      return mapAiAdminSettings(await client.apiAiControllerAdminSettings())
    },
    async saveSettings(input) {
      return mapAiAdminSettings(await client.apiAiControllerUpdateSettings({ body: input }))
    },
    async saveOwnLimit(limitCents) {
      await client.apiAiLimitControllerOwn({ body: { limitCents } })
    },
    async summary(caseId) {
      return (await client.apiAiControllerSummary({ caseId })).text ?? ""
    },
    async replySuggestion(caseId, draft) {
      return (await client.apiAiControllerReplySuggestion({ caseId, body: draft?.trim() ? { draft } : {} })).text ?? ""
    },
    async insights(caseIds) {
      if (!caseIds.length) return []
      return (await client.apiAiControllerInsights({ caseId: caseIds })).flatMap((insight) => insight.caseId
        ? [{ caseId: insight.caseId, topic: insight.topic ?? undefined, urgent: insight.urgent }] : [])
    },
    async caseTranslations(caseId) {
      return mapCaseTranslations(await client.apiTranslationControllerCaseTranslations({ caseId }))
    },
    async translateMessage(messageId) {
      return mapMessageTranslation(await client.apiTranslationControllerTranslate({ messageId }))
    },
    async previewTranslation(text, targetLanguage) {
      return (await client.apiTranslationControllerPreview({ body: { text, targetLanguage } })).text ?? ""
    },
    async recordOrigin(messageId, originalText, targetLanguage) {
      await client.apiTranslationControllerRecordOrigin({ messageId, body: { originalText, targetLanguage } })
    },
  }
}

export const apiAiRepository = createAiRepository(browserApiTransport)
