import type { AiAdminSettings, AiSettingsInput, AiStatus, CaseInsight, CaseTranslations, MessageTranslation } from "@/lib/domain/ai"

/** DEC-AI-GEMINI-001 / DEC-TRANSLATION-001: provider calls happen on the server; the browser never sees a key. */
export interface AiRepository {
  status(): Promise<AiStatus>
  adminSettings(): Promise<AiAdminSettings>
  saveSettings(input: AiSettingsInput): Promise<AiAdminSettings>
  /** The limit of the owner's own installation, in cents. */
  saveOwnLimit(limitCents: number): Promise<void>
  summary(caseId: string): Promise<string>
  replySuggestion(caseId: string, draft?: string): Promise<string>
  insights(caseIds: string[]): Promise<CaseInsight[]>
  caseTranslations(caseId: string): Promise<CaseTranslations>
  translateMessage(messageId: string): Promise<MessageTranslation>
  previewTranslation(text: string, targetLanguage: string): Promise<string>
  recordOrigin(messageId: string, originalText: string, targetLanguage: string): Promise<void>
}
