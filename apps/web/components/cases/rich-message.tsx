import { Fragment, type ReactNode } from "react"
import type { InboxMessage } from "@/lib/domain/inbox"
import { parseRichText, richNodes, type RichNode } from "@/lib/domain/rich-text"
import { renderSlackEmoji, safeHref } from "@/lib/security/external-message"
import { SafeExternalMessage } from "./safe-external-message"

/** Renders the stored formatted text as elements; provider HTML never reaches the browser (DEC-RICH-TEXT-001). */
export function RichMessage({ content, slack }: { content: string; slack?: boolean }) {
  const text = content.replace(/[\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F]/g, "")
  return <>{render(richNodes(parseRichText(text)), Boolean(slack))}</>
}

function render(nodes: RichNode[], emoji: boolean): ReactNode {
  return nodes.map((node, index) => {
    if (node.text !== undefined) return <Fragment key={index}>{emoji ? renderSlackEmoji(node.text) : node.text}</Fragment>
    const literal = node.style === "CODE" || node.style === "PRE"
    const children = render(node.children ?? [], emoji && !literal)
    switch (node.style) {
      case "BOLD": return <strong key={index}>{children}</strong>
      case "ITALIC": return <em key={index}>{children}</em>
      case "UNDERLINE": return <u key={index}>{children}</u>
      case "STRIKE": return <s key={index}>{children}</s>
      case "CODE": return <code key={index}>{children}</code>
      case "PRE": return <pre key={index} tabIndex={0}>{children}</pre>
      case "QUOTE": return <blockquote key={index}>{children}</blockquote>
      case "MENTION": return <span key={index} className="usi-mention" data-mention={mentionKind(node.value)}>{children}</span>
      default: {
        const href = node.value && safeHref(node.value)
        return href ? <a key={index} href={href} target="_blank" rel="noreferrer noopener" className="text-link underline underline-offset-2">{children}</a>
          : <Fragment key={index}>{children}</Fragment>
      }
    }
  })
}

/** Whole channels and groups stand out more than one person. */
function mentionKind(id = "") {
  return id.startsWith("#") ? "channel" : id.startsWith("!") ? "group" : "person"
}

/** Message text in its own format; older plain Slack messages keep their previous reading. */
export function MessageBody({ message, slack }: { message: Pick<InboxMessage, "body" | "format" | "kind">; slack: boolean }) {
  return message.format === "markdown" ? <RichMessage content={message.body} slack={slack} />
    : <SafeExternalMessage slack={message.kind === "customer" && slack} content={message.body} />
}
