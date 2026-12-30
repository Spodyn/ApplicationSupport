"use client"

import { useEffect, useState, type ReactNode } from "react"
import { ChevronLeft, ChevronRight, Download, FileQuestion, Minus, Plus, X } from "lucide-react"

import { Button, buttonVariants } from "@/components/ui/button"
import { Dialog, DialogClose, DialogContent, DialogTitle } from "@/components/ui/dialog"
import { Spinner } from "@/components/ui/spinner"
import type { InboxAttachment } from "@/lib/domain/inbox"
import {
  readCsv, readText, readWord, readWorkbook, MAX_ROWS,
  type SheetPreview, type TextPreview, type WordBlock, type WordRun,
} from "@/lib/files/file-preview"
import { useT } from "@/lib/i18n/provider"
import { browserApiTransport } from "@/lib/services/api/http-transport"
import { cn } from "@/lib/utils"
import { fileDescription, FileTypeIcon } from "./file-type-icon"

/** Shows one accepted file at a time; the arrows go through the files of the same message. */
export function FileViewer({ files, openId, onOpenChange }: {
  files: InboxAttachment[]
  openId: string | null
  onOpenChange: (id: string | null) => void
}) {
  const t = useT()
  const index = files.findIndex((file) => file.id === openId)
  const file = files[index]
  const step = (by: number) => onOpenChange(files[(index + by + files.length) % files.length].id)

  return <Dialog open={Boolean(file)} onOpenChange={(open) => { if (!open) onOpenChange(null) }}>
    {file && <DialogContent showCloseButton={false} data-file-viewer={file.viewer ?? "none"}
      className="flex h-[calc(100dvh-1rem)] w-[calc(100%-1rem)] max-w-none flex-col gap-0 overflow-hidden p-0 sm:h-[92dvh] sm:w-[min(1180px,calc(100%-3rem))] sm:max-w-none"
      onKeyDown={(event) => {
        // Arrows inside a zoomed picture, a table or a text scroll it, as usual.
        if (files.length < 2 || (event.target as HTMLElement).closest("[data-viewer-scroll]")) return
        if (event.key === "ArrowRight") step(1)
        else if (event.key === "ArrowLeft") step(-1)
      }}>
      <header className="flex shrink-0 items-center gap-3 border-b border-line2 bg-card px-3 py-2.5 sm:px-4">
        <FileTypeIcon file={file} />
        <div className="min-w-0 flex-1">
          <DialogTitle className="truncate text-sm leading-5" title={file.fileName}>{file.fileName}</DialogTitle>
          <p className="truncate text-xs text-ink2">{fileDescription(file)}</p>
        </div>
        {files.length > 1 && <div className="flex shrink-0 items-center gap-1">
          <Button variant="ghost" size="icon-sm" aria-label={t("Poprzedni plik")} onClick={() => step(-1)}><ChevronLeft /></Button>
          <span className="text-xs whitespace-nowrap text-ink2 tabular-nums">{index + 1} / {files.length}</span>
          <Button variant="ghost" size="icon-sm" aria-label={t("Następny plik")} onClick={() => step(1)}><ChevronRight /></Button>
        </div>}
        <a className={buttonVariants({ variant: "default", size: "sm" })} href={file.downloadUrl} download
          aria-label={t("Pobierz oryginał")}>
          <Download aria-hidden="true" /><span className="hidden sm:inline">{t("Pobierz")}</span>
        </a>
        <DialogClose render={<Button variant="ghost" size="icon-sm" aria-label={t("Zamknij")} />}><X /></DialogClose>
      </header>
      <FileContent key={file.id} file={file} />
    </DialogContent>}
  </Dialog>
}

function FileContent({ file }: { file: InboxAttachment }) {
  const t = useT()
  if (file.viewer === "image" && file.previewUrl) return <ImageView src={file.previewUrl} name={file.fileName} />
  if (file.viewer && file.viewer !== "image") return <LoadedFile file={file} />
  return <Message title={t("Tego pliku nie da się pokazać w aplikacji")}
    text={t("Pobierz go i otwórz w programie na swoim komputerze.")} />
}

type Content =
  | { kind: "pdf"; url: string }
  | { kind: "text"; value: TextPreview }
  | { kind: "sheets"; value: SheetPreview[] }
  | { kind: "word"; value: WordBlock[] }

async function load(file: InboxAttachment): Promise<Content> {
  if (file.viewer === "pdf") {
    // The viewer shows the last segment as the title; these characters are refused in an address.
    const url = `${file.downloadUrl}/pdf/${encodeURIComponent(file.fileName.replace(/[%;\\/]/g, "_"))}`
    // A frame cannot report a failed request, so the answer is checked first and its body left unread.
    const response = await fetch(url, { credentials: "same-origin", cache: "no-store" })
    await response.body?.cancel()
    if (!response.ok) throw new Error("PDF_UNAVAILABLE")
    return { kind: "pdf", url }
  }
  const blob = await browserApiTransport.request<Blob>({ method: "GET", path: file.downloadUrl!, responseType: "blob" })
  const bytes = new Uint8Array(await blob.arrayBuffer())
  if (file.viewer === "table") return { kind: "sheets", value: [readCsv(bytes)] }
  if (file.viewer === "sheet") return { kind: "sheets", value: await readWorkbook(bytes) }
  if (file.viewer === "word") return { kind: "word", value: await readWord(bytes) }
  return { kind: "text", value: readText(bytes) }
}

function LoadedFile({ file }: { file: InboxAttachment }) {
  const t = useT()
  const [content, setContent] = useState<Content | "loading" | "failed">("loading")
  const [attempt, setAttempt] = useState(0)

  useEffect(() => {
    let current = true
    load(file).then((loaded) => { if (current) setContent(loaded) }, () => { if (current) setContent("failed") })
    return () => { current = false }
    // The same attachment never changes its bytes; a refreshed message list must not reload an open file.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [file.id, attempt])

  if (content === "loading") return <Stage><div role="status" className="m-auto flex items-center gap-2 text-ink2">
    <Spinner />{t("Otwieranie pliku…")}
  </div></Stage>
  if (content === "failed") return <Message title={t("Nie udało się otworzyć pliku")}
    text={t("Spróbuj ponownie albo pobierz plik.")}>
    <Button variant="outline" onClick={() => { setContent("loading"); setAttempt((value) => value + 1) }}>{t("Spróbuj ponownie")}</Button>
  </Message>
  if (content.kind === "pdf") {
    return navigator.pdfViewerEnabled === false
      ? <Message title={t("Ta przeglądarka nie pokazuje plików PDF")} text={t("Pobierz go i otwórz w programie na swoim komputerze.")} />
      : <iframe className="min-h-0 w-full flex-1 bg-surface2" src={`${content.url}#navpanes=0&view=FitH`} title={file.fileName} />
  }
  if (content.kind === "text") return <Stage note={content.value.truncated ? t("Widać tylko początek pliku. Pobierz go, aby zobaczyć całość.") : undefined}>
    <Sheet><pre className="font-mono text-[13px] leading-6 whitespace-pre-wrap [overflow-wrap:anywhere]">{content.value.text}</pre></Sheet>
  </Stage>
  if (content.kind === "word") return <Stage note={t("Uproszczony podgląd. Układ strony może się różnić od oryginału.")}>
    <Sheet><div className="space-y-2 text-[15px] leading-7"><WordBlocks blocks={content.value} /></div></Sheet>
  </Stage>
  return <Sheets sheets={content.value} csv={file.viewer === "table"} />
}

function Stage({ children, note, footer }: { children: ReactNode; note?: string; footer?: ReactNode }) {
  return <>
    <div data-viewer-scroll tabIndex={0} className="flex min-h-0 flex-1 overflow-auto bg-surface2 outline-none">{children}</div>
    {footer}
    {note && <p className="shrink-0 border-t border-line2 bg-card px-4 py-2 text-xs text-ink2">{note}</p>}
  </>
}

/** A page on the grey stage, so text and Word files read like a document. */
function Sheet({ children }: { children: ReactNode }) {
  return <div className="mx-auto my-0 h-fit min-h-full w-full max-w-[820px] min-w-0 bg-card px-5 py-6 text-foreground sm:my-6 sm:min-h-[calc(100%-3rem)] sm:rounded-md sm:border sm:border-line2 sm:px-14 sm:py-12 sm:shadow-sm">{children}</div>
}

function Message({ title, text, children }: { title: string; text: string; children?: ReactNode }) {
  return <div className="flex min-h-0 flex-1 flex-col items-center justify-center gap-3 bg-surface2 px-6 text-center">
    <FileQuestion className="size-10 text-ink2" strokeWidth={1.5} aria-hidden="true" />
    <p className="text-base font-semibold">{title}</p>
    <p className="max-w-sm text-ink2">{text}</p>
    {children}
  </div>
}

const zoomSteps = [0.25, 0.5, 0.75, 1, 1.5, 2, 3, 4]

function ImageView({ src, name }: { src: string; name: string }) {
  const t = useT()
  const [failed, setFailed] = useState(false)
  const [natural, setNatural] = useState(0)
  const [shown, setShown] = useState(0)
  /** Undefined fits the picture to the window; a number is its real scale. */
  const [zoom, setZoom] = useState<number>()
  if (failed) return <Message title={t("Podgląd obrazu jest niedostępny.")} text={t("Spróbuj ponownie albo pobierz plik.")} />
  const scale = zoom ?? (natural ? shown / natural : 1)
  const change = (direction: 1 | -1) => setZoom((direction > 0
    ? zoomSteps.find((value) => value > scale + 0.01) : zoomSteps.findLast((value) => value < scale - 0.01)) ?? scale)
  return <Stage footer={<div className="flex shrink-0 items-center justify-center gap-1 border-t border-line2 bg-card px-3 py-1.5">
    <Button variant="ghost" size="icon-sm" aria-label={t("Pomniejsz")} disabled={scale <= zoomSteps[0]} onClick={() => change(-1)}><Minus /></Button>
    <span className="w-12 text-center text-xs tabular-nums" aria-live="polite">{Math.round(scale * 100)}%</span>
    <Button variant="ghost" size="icon-sm" aria-label={t("Powiększ")} disabled={scale >= zoomSteps.at(-1)!} onClick={() => change(1)}><Plus /></Button>
    <Button variant="ghost" size="sm" aria-pressed={zoom === undefined} onClick={() => setZoom(undefined)}>{t("Dopasuj")}</Button>
  </div>}>
    <div className={cn("flex p-4", zoom === undefined ? "size-full" : "m-auto w-fit")}>
      {/* The session-protected same-origin URL must go directly to the browser rather than through the image optimizer. */}
      {/* eslint-disable-next-line @next/next/no-img-element */}
      <img src={src} alt={name} onError={() => setFailed(true)}
        ref={(element) => {
          if (!element) return
          const observer = new ResizeObserver(() => { if (element.naturalWidth) setShown(element.clientWidth) })
          observer.observe(element)
          return () => observer.disconnect()
        }}
        onLoad={(event) => { setNatural(event.currentTarget.naturalWidth); setShown(event.currentTarget.clientWidth) }}
        onDoubleClick={() => setZoom(zoom === undefined ? Math.max(1, scale * 2) : undefined)}
        style={zoom === undefined || !natural ? undefined : { width: natural * zoom, maxWidth: "none" }}
        className={cn("rounded-sm", zoom === undefined && "m-auto max-h-full max-w-full object-contain")} />
    </div>
  </Stage>
}

function Sheets({ sheets, csv }: { sheets: SheetPreview[]; csv: boolean }) {
  const t = useT()
  const [selected, setSelected] = useState(0)
  const sheet = sheets[selected]
  if (!sheet) return <Message title={t("Ten arkusz jest pusty")} text={t("Pobierz go i otwórz w programie na swoim komputerze.")} />
  const width = sheet.rows.reduce((most, row) => Math.max(most, row.length), 0)
  const cell = "border-r border-b border-line2 px-2.5 py-1.5 text-left align-top font-normal"
  const side = "bg-surface2 text-center text-xs text-ink2"
  return <Stage
    note={sheet.truncated ? t("Widać tylko część danych (do {{count}} wierszy). Pobierz plik, aby zobaczyć całość.", { count: MAX_ROWS })
      : csv ? undefined : t("Podgląd wartości, bez wykresów i kolorów z oryginału.")}
    footer={sheets.length > 1 && <div role="tablist" aria-label={t("Arkusze")} className="flex shrink-0 gap-1 overflow-x-auto border-t border-line2 bg-card px-3 py-1.5">
      {sheets.map((item, index) => <Button key={index} role="tab" aria-selected={index === selected} size="sm"
        variant={index === selected ? "outline" : "ghost"} onClick={() => setSelected(index)}>{item.name}</Button>)}
    </div>}>
    {width === 0 ? <p className="m-auto text-ink2">{t("Ten arkusz jest pusty")}</p>
      : <table key={selected} className="h-fit min-w-full border-separate border-spacing-0 bg-card text-[13px]">
        <thead><tr>
          <th className={cn(cell, side, "sticky top-0 left-0 z-20")} />
          {Array.from({ length: width }, (_, column) => <th key={column} scope="col" className={cn(cell, side, "sticky top-0 z-10")}>{columnName(column)}</th>)}
        </tr></thead>
        <tbody>{sheet.rows.map((row, index) => <tr key={index}>
          <th scope="row" className={cn(cell, side, "sticky left-0 z-10 tabular-nums")}>{index + 1}</th>
          {Array.from({ length: width }, (_, column) => <td key={column}
            className={cn(cell, "max-w-[420px] min-w-20 whitespace-pre-wrap break-words")}>{row[column]}</td>)}
        </tr>)}</tbody>
      </table>}
  </Stage>
}

function columnName(index: number): string {
  return (index >= 26 ? String.fromCharCode(64 + Math.floor(index / 26)) : "") + String.fromCharCode(65 + index % 26)
}

const headingSizes = ["text-2xl", "text-xl", "text-lg"]

function WordBlocks({ blocks }: { blocks: WordBlock[] }) {
  return blocks.map((block, index) => {
    if (block.kind === "table") return <div key={index} className="overflow-x-auto py-2">
      <table className="w-full border-collapse text-sm leading-6"><tbody>{block.rows.map((row, at) => <tr key={at}>
        {row.map((cell, column) => <td key={column} className="border border-line2 px-2.5 py-1.5 align-top"><WordBlocks blocks={cell} /></td>)}
      </tr>)}</tbody></table>
    </div>
    const className = cn("min-h-[1em] whitespace-pre-wrap [overflow-wrap:anywhere]",
      block.heading && cn("pt-3 font-semibold", headingSizes[block.heading - 1] ?? "text-base"),
      block.align === "center" && "text-center", block.align === "right" && "text-right", block.align === "justify" && "text-justify")
    const content = block.runs.map((run, at) => <Run key={at} run={run} />)
    if (block.heading) return <p key={index} role="heading" aria-level={Math.min(block.heading + 2, 6)} className={className}>{content}</p>
    if (block.list !== undefined) return <div key={index} className="flex gap-2.5" style={{ paddingLeft: 12 + Math.min(block.list, 8) * 20 }}>
      <span aria-hidden="true">•</span><p className={cn(className, "min-w-0 flex-1")}>{content}</p>
    </div>
    return <p key={index} className={className}>{content}</p>
  })
}

function Run({ run }: { run: WordRun }) {
  // Pictures come from the document itself as data URLs.
  // eslint-disable-next-line @next/next/no-img-element
  if (run.image) return <img src={run.image} alt="" className="my-2 inline-block max-w-full" />
  return <span className={cn(run.bold && "font-semibold", run.italic && "italic")}
    style={run.underline || run.strike ? { textDecorationLine: [run.underline && "underline", run.strike && "line-through"].filter(Boolean).join(" ") } : undefined}>{run.text}</span>
}
