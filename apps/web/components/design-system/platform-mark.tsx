import { Mail, MessageCircle, MessagesSquare, Send, UsersRound } from "lucide-react"
import type { Channel } from "@/lib/domain/shared"
import { channelLabels } from "@/lib/domain/labels"
import { cn } from "@/lib/utils"

const sizes = {
  xs: { box: "size-[22px] rounded-[6px]", grid: "size-3.5 gap-[1.5px]", icon: "size-3.5" },
  sm: { box: "size-6 rounded-[6px]", grid: "size-3.5 gap-[1.5px]", icon: "size-3.5" },
  lg: { box: "size-10 rounded-[var(--usi-r)]", grid: "size-5 gap-[2.2px]", icon: "size-5" },
}

/** The provider tile used on queue cards, tables and integration cards. */
export function PlatformMark({ channel, size = "sm", className }: {
  channel: Channel
  size?: keyof typeof sizes
  className?: string
}) {
  const style = sizes[size]
  return (
    <span role="img" aria-label={channelLabels[channel]} data-platform={channel}
      className={cn("inline-flex shrink-0 items-center justify-center border border-border bg-surface2", style.box, className)}>
      {channel === "slack" ? (
        <span aria-hidden="true" className={cn("grid grid-cols-2", style.grid)}>
          <span className="rounded-[2px] bg-[#36C5F0]" /><span className="rounded-[2px] bg-[#2EB67D]" />
          <span className="rounded-[2px] bg-[#E01E5A]" /><span className="rounded-[2px] bg-[#ECB22E]" />
        </span>
      ) : channel === "teams" || channel === "teams_personal" ? (
        <UsersRound aria-hidden="true" className={cn(style.icon, "text-channel-teams")} strokeWidth={2} />
      ) : channel === "telegram" ? (
        <Send aria-hidden="true" className={cn(style.icon, "text-channel-telegram")} strokeWidth={2} />
      ) : channel === "whatsapp" ? (
        <MessageCircle aria-hidden="true" className={cn(style.icon, "text-[var(--usi-okt)]")} strokeWidth={2} />
      ) : channel === "discord" ? (
        <MessagesSquare aria-hidden="true" className={cn(style.icon, "text-[var(--usi-viot)]")} strokeWidth={2} />
      ) : (
        <Mail aria-hidden="true" className={cn(style.icon, "text-primary")} strokeWidth={2} />
      )}
    </span>
  )
}
