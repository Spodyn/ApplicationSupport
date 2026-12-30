import type { Channel as ApiChannel } from "@usi/api-client/generated/types.gen"
import type { Channel } from "@/lib/domain/shared"

export function mapApiChannel(channel: ApiChannel): Channel {
  switch (channel) {
    case "SLACK":
      return "slack"
    case "TEAMS":
      return "teams"
    case "TELEGRAM":
      return "telegram"
    case "EMAIL":
      return "email"
    case "WHATSAPP":
      return "whatsapp"
    case "DISCORD":
      return "discord"
    case "TEAMS_PERSONAL":
      return "teams_personal"
    default:
      return assertNever(channel)
  }
}

function assertNever(value: never): never {
  throw new Error(`Unsupported API channel: ${String(value)}`)
}
