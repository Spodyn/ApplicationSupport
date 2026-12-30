"use client"

import { SmilePlus } from "lucide-react"
import type { InboxMessage } from "@/lib/domain/inbox"
import { useT } from "@/lib/i18n/provider"
import { userError } from "@/lib/i18n/errors"
import { notify } from "@/components/design-system/notify"
import { useMessageReaction } from "@/lib/services/queries"
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuTrigger } from "@/components/ui/dropdown-menu"

/** The server accepts exactly these (DEC-TEAMS-PERSONAL-001). */
export const quickReactions = [
  { emoji: "👍", label: "Lubię to" },
  { emoji: "❤️", label: "Serce" },
  { emoji: "😆", label: "Śmiech" },
  { emoji: "😮", label: "Zaskoczenie" },
  { emoji: "😢", label: "Smutek" },
  { emoji: "😡", label: "Złość" },
] as const

type Reaction = NonNullable<InboxMessage["reactions"]>[number]

/** Reactions below a message; the connected account's own one can be taken back or joined. */
export function MessageReactions({ message, caseId, readOnly }: { message: InboxMessage; caseId: string; readOnly?: boolean }) {
  if (!message.reactions?.length || message.deleted) return null
  const active = message.canReact && !readOnly
  return <ul data-message-reactions className="mt-1.5 flex flex-wrap gap-1">
    {message.reactions.map((reaction) => <li key={reaction.emoji}>
      {active && quickReactions.some((quick) => quick.emoji === reaction.emoji)
        ? <ToggleReaction reaction={reaction} caseId={caseId} messageId={message.id} />
        : <span className="usi-react" data-own={reaction.own || undefined} title={reaction.authors.join(", ") || undefined}>{reaction.emoji} {reaction.count}</span>}
    </li>)}
  </ul>
}

function ToggleReaction({ reaction, caseId, messageId }: { reaction: Reaction; caseId: string; messageId: string }) {
  const t = useT()
  const change = useMessageReaction(caseId, messageId)
  return <button type="button" className="usi-react" data-own={reaction.own || undefined} aria-pressed={reaction.own}
    aria-label={t(reaction.own ? "Cofnij reakcję {{emoji}}, łącznie {{count}}" : "Dodaj reakcję {{emoji}}, łącznie {{count}}", { emoji: reaction.emoji, count: reaction.count })}
    title={reaction.authors.join(", ") || undefined} disabled={change.isPending}
    onClick={() => change.mutate({ emoji: reaction.emoji, active: !reaction.own }, { onError: (failure) => notify.error(userError(failure)) })}>
    {reaction.emoji} {reaction.count}
  </button>
}

export function ReactionPicker({ message, caseId }: { message: InboxMessage; caseId: string }) {
  const t = useT()
  const change = useMessageReaction(caseId, message.id)
  return <DropdownMenu>
    <DropdownMenuTrigger render={<button type="button" aria-label={t("Dodaj reakcję")} title={t("Dodaj reakcję")} disabled={change.isPending} />}>
      <SmilePlus aria-hidden="true" className="size-3.5" />
    </DropdownMenuTrigger>
    <DropdownMenuContent align="end" className="flex w-auto min-w-0 gap-0.5">
      {quickReactions.map(({ emoji, label }) => {
        const own = message.reactions?.some((reaction) => reaction.emoji === emoji && reaction.own) ?? false
        return <DropdownMenuItem key={emoji} aria-label={t(label)} title={t(label)} className={own ? "bg-accent text-lg" : "text-lg"}
          onClick={() => change.mutate({ emoji, active: !own }, { onError: (failure) => notify.error(userError(failure)) })}>{emoji}</DropdownMenuItem>
      })}
    </DropdownMenuContent>
  </DropdownMenu>
}
