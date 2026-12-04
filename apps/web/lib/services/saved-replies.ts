import type { SavedReply, SavedReplyCatalog, SavedReplyInput } from "@/lib/domain/saved-replies"

export interface SavedReplyRepository {
  /** Team replies plus the current user's personal ones, with the active business-hours summary. */
  list(includeArchived?: boolean): Promise<SavedReplyCatalog>
  create(input: SavedReplyInput): Promise<SavedReply>
  update(id: string, input: SavedReplyInput): Promise<SavedReply>
  setArchived(id: string, archived: boolean): Promise<SavedReply>
  /** Counts an insertion into the composer for the usage statistics. */
  recordUse(id: string): Promise<void>
}
