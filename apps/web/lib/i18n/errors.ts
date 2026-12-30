import { translate } from "./catalog"
import { ApiHttpError } from "@/lib/services/api/http-transport"
import { aiProblemText } from "@/lib/domain/ai"

const problems: Record<string, string> = {
  VALIDATION_FAILED: "Nieprawidłowe żądanie. Sprawdź wprowadzone wartości.",
  INVALID_CURSOR: "Dane zmieniły się. Odśwież widok i spróbuj ponownie.",
  PASSWORD_INCORRECT: "Hasło jest nieprawidłowe.",
  TWO_FACTOR_CODE_INVALID: "Kod się nie zgadza. Wpisz aktualny kod z aplikacji.",
  TWO_FACTOR_REQUIRED: "Podaj kod z aplikacji na telefonie.",
  TWO_FACTOR_SETUP_REQUIRED: "Najpierw ustaw drugi krok logowania.",
  AUTHENTICATION_REQUIRED: "Wymagane logowanie.",
  ACCESS_DENIED: "Nie masz uprawnień do wykonania tej akcji.",
  RESOURCE_NOT_FOUND: "Nie znaleziono zasobu.",
  CONFLICT: "Dane zmieniły się. Odśwież widok i spróbuj ponownie.",
  TEAMS_CONVERSATION_MODE_AMBIGUOUS: "Kanał ma kilka aktywnych zgłoszeń. Rozwiąż je przed zmianą trybu konwersacji.",
  TEAMS_CONVERSATION_MODE_ACTIVE_CHANNEL_CASE: "Rozwiąż aktywne zgłoszenie kanału przed przejściem na tryb wątków.",
  TEAMS_CONVERSATION_MODE_DELIVERY_PENDING: "Zakończ oczekujące wysyłki wiadomości przed zmianą trybu konwersacji.",
  CASE_ALREADY_CLAIMED: "Case został już przejęty przez innego agenta.",
  RATE_LIMITED: "Zbyt wiele żądań. Spróbuj ponownie później.",
  PROVIDER_FAILURE: "Błąd dostawcy. Spróbuj ponownie później.",
}
/** Stable problem codes are localized at presentation; diagnostics remain intact. */
export function userError(error: unknown): string {
  if (error instanceof ApiHttpError) return translate(problems[error.problem?.code ?? ""] ?? "Nie udało się wykonać żądania. Spróbuj ponownie.")
  return error instanceof Error ? translate(error.message) : translate("Spróbuj ponownie.")
}

/** The stable problem code of an API error, if any. */
export function problemCode(error: unknown): string | undefined {
  return error instanceof ApiHttpError ? error.problem?.code : undefined
}

/** AI and translation errors name the limit or the switched-off feature instead of the generic text. */
export function aiError(error: unknown, feature: "ai" | "translation"): string {
  const text = aiProblemText(problemCode(error), feature)
  return text ? translate(text) : userError(error)
}
