import type { FileViewer } from "@/lib/files/file-preview"
import type {
  Channel,
  MessageDeliveryStatus,
  SlaState,
  User,
} from "@/lib/domain/shared"

export const inboxStatuses = [
  "new",
  "verification",
  "waiting_for_customer",
  "partially_ignored",
  "ignored",
  "resolved",
] as const

// DEC-SCREEN-REVIEW-P2-001 (#28): the same words as the Case badge (inboxStatusLabels), so the inbox filter and
// Statistics name a status the way the Case list does.
export const inboxWorkflowStatusLabels = {
  NEW: "Nowe",
  OPEN: "W trakcie weryfikacji",
  WAITING_ON_CUSTOMER: "Oczekuje na klienta",
  RESOLVED: "Rozwiązane",
} as const

export type InboxWorkflowStatus = keyof typeof inboxWorkflowStatusLabels

export type InboxStatus = (typeof inboxStatuses)[number]

export const terminalInboxStatuses = ["ignored", "resolved"] as const satisfies
  readonly InboxStatus[]

export const inboxStateTransitionTargets = {
  new: ["verification", "partially_ignored", "ignored", "resolved"],
  verification: ["waiting_for_customer", "resolved"],
  waiting_for_customer: ["new", "resolved"],
  partially_ignored: ["new", "verification", "ignored", "resolved"],
  ignored: [],
  resolved: [],
} as const satisfies Readonly<Record<InboxStatus, readonly InboxStatus[]>>

export const inboxOwnershipByStatus = {
  new: "unassigned",
  verification: "required",
  waiting_for_customer: "unassigned",
  partially_ignored: "unassigned",
  ignored: "unassigned",
  resolved: "preserve_if_assigned",
} as const satisfies Readonly<
  Record<InboxStatus, "unassigned" | "required" | "preserve_if_assigned">
>

export interface InboxCustomer {
  id: string
  name: string
  contactName: string
}

export interface InboxActivity {
  id: string
  label: string
  createdAt: string
  author?: string
  action?: string
  snoozedAt?: string
  snoozedUntil?: string
  historicalSlaBreach?: boolean
}

export interface InboxCase {
  id: string
  reference: string
  subject: string
  platform: Channel
  sourceChannel: string
  customer: InboxCustomer
  status: InboxStatus
  workflowStatus?: InboxWorkflowStatus
  closureReason?: "IGNORED"
  owner?: Pick<User, "id" | "fullName">
  lastMessageId?: string
  lastMessageDeleted?: boolean
  lastMessageAt?: string
  lastMessageAuthor?: string
  lastMessageKind?: InboxMessage["kind"]
  lastMessageFile?: string
  integration?: { name: string; workspace?: string; externalChannelId: string; telegramAccount?: boolean }
  availableActions?: string[]
  /** WhatsApp only: when the 24-hour reply window after the customer's last message closes (DEC-WHATSAPP-CHANNEL-001). */
  replyWindowClosesAt?: string
  unreadForCurrentUser: boolean
  snoozedForCurrentUserUntil?: string
  snoozedForCurrentUserAt?: string
  currentUserRestrictedByIgnore: boolean
  currentUserHasActiveIgnoreVote?: boolean
  lastMessagePreview: string
  /** Excerpt of the newest message or internal note matching the active search. */
  searchMatch?: string
  createdAt: string
  updatedAt: string
  sla: {
    state: SlaState | "unknown"
    dueAt?: string
    kind?: "FRT" | "NRT"
    previouslyBreached?: boolean
    remainingBusinessSeconds?: number
    operational?: import("./operational-sla").OperationalDeadline
  }
  ignoreVotes: {
    current: number
    required: 2
    voters: string[]
  }
  metadata: {
    priority: "Nieustalony" | "Niski" | "Średni" | "Wysoki" | "Krytyczny"
    category: string
    product: string
    environment: string
    tags: string[]
  }
  relatedCase?: {
    id?: string
    reference: string
    subject: string
  }
  waitingUntil?: string
  resolutionCategory?: string
  activity: InboxActivity[]
}

export interface InboxAttachment {
  id: string
  fileName: string
  size: string
  type: "image" | "document" | "archive"
  downloadUrl?: string
  previewUrl?: string
  /** How the built-in viewer shows this file; missing when it can only be downloaded. */
  viewer?: FileViewer
  scanStatus?: string
  failureStage?: string
  processingStage?: string
  requiredSlackScope?: string
  errorCode?: string
}

export interface InboxMessage {
  /** Server projection: the provider can deliver a reply to this exact message. */
  replyable?: boolean
  reactions?: { emoji: string; count: number; own: boolean; authors: string[] }[]
  /** Server projection: this person can react as the connected account. */
  canReact?: boolean
  mutation?: {
    isAuthor: boolean; canEdit: boolean; canDelete: boolean; revision: number
    editUnavailable?: string; deleteUnavailable?: string
    operationId?: string; action?: "edit" | "delete"
    state?: "queued" | "running" | "retry" | "confirmed" | "failed" | "uncertain"
    errorCode?: string; canRetry: boolean
  }
  recoverySource?: "manual" | "automatic"
  addedAt?: string
  id: string
  kind: "customer" | "support" | "system" | "internal_note"
  sender?: string
  body: string
  /** "markdown" when the body carries formatting (DEC-RICH-TEXT-001); plain text otherwise. */
  format?: "markdown"
  createdAt: string
  edited?: boolean
  deleted?: boolean
  attachments?: InboxAttachment[]
  codeBlock?: {
    language: string
    content: string
  }
  deliveryStatus?: MessageDeliveryStatus
  retryAllowed?: boolean
  deliveryErrorCode?: string
  nextRetryAt?: string
}

export const inboxStatusLabels: Record<InboxStatus, string> = {
  new: "Nowe",
  verification: "W trakcie weryfikacji",
  waiting_for_customer: "Oczekuje na klienta",
  partially_ignored: "Częściowo zignorowane",
  ignored: "Zignorowane",
  resolved: "Rozwiązane",
}
