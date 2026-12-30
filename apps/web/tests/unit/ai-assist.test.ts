import { describe, expect, it } from "vitest"
import {
  aiProblemText, groupTranslations, languageName, parseTopics, replyLanguage, topicsProblem, translationUsagePercent,
} from "@/lib/domain/ai"
import { createAiRepository, mapAiStatus } from "@/lib/services/api/ai-adapter"

describe("AI assistance and translation (DEC-AI-GEMINI-001, DEC-TRANSLATION-001)", () => {
  it("parses one topic per line without blanks or case-insensitive repeats and validates the limits", () => {
    expect(parseTopics(" Awaria \n\nawaria\nRozliczenia, faktury\n")).toEqual(["Awaria", "Rozliczenia, faktury"])
    expect(topicsProblem(Array.from({ length: 31 }, (_, index) => `T${index}`))).toBe("Możesz dodać najwyżej {{max}} tematów.")
    expect(topicsProblem(["x".repeat(61)])).toBe("Temat może mieć najwyżej {{length}} znaków.")
    expect(topicsProblem(["Awaria"])).toBeUndefined()
  })

  it("reports the share of the monthly translation limit, capped at 100%", () => {
    expect(translationUsagePercent(400_000, 500_000)).toBe(80)
    expect(translationUsagePercent(900_000, 500_000)).toBe(100)
    expect(translationUsagePercent(0, 500_000)).toBe(0)
  })

  it("names the daily AI limit and the monthly translation limit instead of a generic error", () => {
    expect(aiProblemText("RATE_LIMITED", "ai")).toBe("Limit AI na dziś wyczerpany")
    expect(aiProblemText("RATE_LIMITED", "translation")).toBe("Osiągnięto miesięczny limit tłumaczeń.")
    expect(aiProblemText("CONFLICT", "ai")).toBe("Funkcje AI są wyłączone.")
    expect(aiProblemText("ACCESS_DENIED", "ai")).toBeUndefined()
  })

  it("offers the reply language of the latest customer message in another language", () => {
    const translations = groupTranslations("pl", [
      { messageId: "m1", direction: "inbound", sourceLanguage: "de" },
      { messageId: "m3", direction: "inbound", sourceLanguage: "en", targetLanguage: "pl", text: "Dzień dobry" },
      { messageId: "m4", direction: "outbound", targetLanguage: "en", text: "Oryginał odpowiedzi" },
    ])
    expect(translations.inbound.m3.text).toBe("Dzień dobry")
    expect(translations.outbound.m4.text).toBe("Oryginał odpowiedzi")
    expect(replyLanguage(translations, ["m1", "m2", "m3"])).toBe("en")
    expect(replyLanguage(translations, ["m1", "m2"])).toBe("de")
    expect(replyLanguage(translations, ["m2"])).toBeUndefined()
    expect(languageName("en", "pl")).toBe("angielski")
    expect(languageName("de", "en")).toBe("German")
  })

  it("keeps the API boundary: unavailable by default and every call goes to the server", async () => {
    expect(mapAiStatus({ aiAvailable: false, aiQuotaExhausted: false, translationAvailable: false, translationLimitReached: false })).toEqual({
      aiAvailable: false, aiQuotaExhausted: false, translationAvailable: false, translationLimitReached: false, targetLanguage: "pl", topics: [], caseTagsAvailable: false,
    })
    const calls: Array<{ method: string; path: string; body?: unknown; query?: unknown }> = []
    const repository = createAiRepository({
      request: async <T,>(request: { method: string; path: string; body?: unknown; query?: unknown }) => {
        calls.push({ method: request.method, path: request.path, body: request.body, query: request.query })
        if (request.path.endsWith("/ai-insights")) return [{ caseId: "c1", topic: "Awaria", urgent: true }, { urgent: false }] as T
        if (request.path.endsWith("/translation")) return { messageId: "m1", direction: "INBOUND", sourceLanguage: "en", targetLanguage: "pl", text: "Cześć" } as T
        return { text: "ok" } as T
      },
    } as never)
    expect(await repository.insights([])).toEqual([])
    expect(await repository.insights(["c1", "c2"])).toEqual([{ caseId: "c1", topic: "Awaria", urgent: true }])
    expect(await repository.replySuggestion("c1", "  ")).toBe("ok")
    expect(await repository.replySuggestion("c1", "Sprawdzę")).toBe("ok")
    expect(await repository.translateMessage("m1")).toEqual({ messageId: "m1", direction: "inbound", sourceLanguage: "en", targetLanguage: "pl", text: "Cześć" })
    await repository.recordOrigin("m9", "Dzień dobry", "en")
    expect(calls).toEqual([
      { method: "GET", path: "/api/v1/cases/ai-insights", body: undefined, query: { caseId: ["c1", "c2"] } },
      { method: "POST", path: "/api/v1/cases/c1/ai/reply-suggestion", body: {}, query: undefined },
      { method: "POST", path: "/api/v1/cases/c1/ai/reply-suggestion", body: { draft: "Sprawdzę" }, query: undefined },
      { method: "POST", path: "/api/v1/messages/m1/translation", body: undefined, query: undefined },
      { method: "POST", path: "/api/v1/messages/m9/translation-origin", body: { originalText: "Dzień dobry", targetLanguage: "en" }, query: undefined },
    ])
  })
})
