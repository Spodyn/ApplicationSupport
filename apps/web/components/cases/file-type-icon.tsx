import { File, FileSpreadsheet, FileText, ImageIcon, Presentation } from "lucide-react"

import type { InboxAttachment } from "@/lib/domain/inbox"
import { fileExtension } from "@/lib/files/file-preview"
import { cn } from "@/lib/utils"

const kinds = {
  pdf: [FileText, "usi-c-br"], docx: [FileText, "usi-c-in"], txt: [FileText, "usi-c-pa"], md: [FileText, "usi-c-pa"],
  log: [FileText, "usi-c-pa"], json: [FileText, "usi-c-pa"],
  csv: [FileSpreadsheet, "usi-c-ok"], xlsx: [FileSpreadsheet, "usi-c-ok"], pptx: [Presentation, "usi-c-rk"],
} as const

export function fileDescription(file: InboxAttachment): string {
  return [fileExtension(file.fileName)?.toUpperCase(), file.size].filter(Boolean).join(" · ")
}

export function FileTypeIcon({ file, className }: { file: InboxAttachment; className?: string }) {
  const [Icon, tone] = file.type === "image" ? [ImageIcon, "usi-c-vi"] as const
    : kinds[fileExtension(file.fileName) as keyof typeof kinds] ?? [File, "usi-c-pa"] as const
  return <span aria-hidden="true" className={cn("inline-flex size-9 shrink-0 items-center justify-center rounded-md", tone, className)}>
    <Icon className="size-[18px]" />
  </span>
}
