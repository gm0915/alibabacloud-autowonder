import { i18n } from '@/shared/i18n';
/**
 * Front-end single source of truth for requirement/design document uploads, mirroring
 * RequirementDocumentService: platform per-file/request limits, same-name conflicts and the
 * user-facing copy. Count and total-size business limits were removed, so large selections are
 * split into request-sized batches instead of being rejected. Both the workitem card, the comment
 * composer and the scheduled task create page share these rules so picker, drag and paste behave
 * identically.
 */

// Platform single-file cap; must stay in sync with server `spring.servlet.multipart.max-file-size=100MB`.
export const DOCUMENT_MAX_FILE_BYTES = 100 * 1024 * 1024;
// Platform single-request cap; must stay in sync with server `spring.servlet.multipart.max-request-size=200MB`.
export const DOCUMENT_MAX_REQUEST_BYTES = 200 * 1024 * 1024;
// Client batching budget: leaves headroom under the 200 MB request cap for multipart header overhead.
export const DOCUMENT_REQUEST_BUDGET_BYTES = 180 * 1024 * 1024;

// Omit accept so file pickers allow every format, including files without an extension.
export const DOCUMENT_ACCEPT_ATTRIBUTE = undefined;

export const DOCUMENT_UPLOAD_MESSAGES = {
  get fileTooLarge() { return i18n.t('shared:upload.fileTooLarge'); },
  duplicate: (name: string) => i18n.t('shared:upload.duplicate', { name }),
  get directory() { return i18n.t('shared:upload.directory'); },
  get noLocalFile() { return i18n.t('shared:upload.noLocalFile'); },
  uploadProgress: (progress: DocumentUploadProgress) => i18n.t('shared:upload.progress', {
    batch: progress.batchIndex,
    total: progress.totalBatches,
    uploaded: progress.uploadedCount,
    totalCount: progress.totalCount,
  }),
  partialFailure: (uploaded: number, batch: number, reason: string) => i18n.t('shared:upload.partialFailure', { uploaded, batch, reason }),
};

const EXTENSION_BY_MIME_TYPE: Record<string, string> = {
  'image/png': '.png',
  'image/jpeg': '.jpg',
  'image/webp': '.webp',
  'image/gif': '.gif',
  'image/svg+xml': '.svg',
  'application/pdf': '.pdf',
  'text/markdown': '.md',
  'text/plain': '.txt',
  'text/html': '.html',
  'application/zip': '.zip',
  'application/x-zip-compressed': '.zip',
  'application/msword': '.doc',
  'application/vnd.ms-excel': '.xls',
  'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet': '.xlsx',
  'application/vnd.openxmlformats-officedocument.wordprocessingml.document': '.docx',
  'text/x-java-source': '.java',
  'text/x-python': '.py',
};

export interface DocumentSelectionContext {
  existingNames: readonly string[];
  /** Count limit removed; accepted for backwards compatibility and ignored. */
  existingCount?: number;
  /** Total-size limit removed; accepted for backwards compatibility and ignored. */
  existingTotalBytes?: number;
}

export type DocumentSelectionVerdict = { ok: true } | { ok: false; message: string };

export function validateDocumentSelection(
  files: readonly File[],
  context: DocumentSelectionContext,
): DocumentSelectionVerdict {
  if (files.length === 0) return { ok: true };
  if (files.some((file) => file.size > DOCUMENT_MAX_FILE_BYTES)) {
    return { ok: false, message: DOCUMENT_UPLOAD_MESSAGES.fileTooLarge };
  }
  const existingNames = new Set(context.existingNames.map((name) => name.toLowerCase()));
  const selectedNames = new Set<string>();
  for (const file of files) {
    const lower = file.name.toLowerCase();
    if (existingNames.has(lower) || selectedNames.has(lower)) {
      return { ok: false, message: DOCUMENT_UPLOAD_MESSAGES.duplicate(file.name) };
    }
    selectedNames.add(lower);
  }
  return { ok: true };
}

export interface UploadBatch<T> {
  items: T[];
  bytes: number;
}

/**
 * Splits items into ordered request batches whose total size stays within `budgetBytes`.
 * Order is preserved; a single item that alone reaches or exceeds the budget becomes its own batch.
 */
export function planDocumentUploadBatches<T extends { size: number }>(
  items: readonly T[],
  budgetBytes: number = DOCUMENT_REQUEST_BUDGET_BYTES,
): UploadBatch<T>[] {
  const batches: UploadBatch<T>[] = [];
  let currentItems: T[] = [];
  let currentBytes = 0;
  const flush = () => {
    if (currentItems.length === 0) return;
    batches.push({ items: currentItems, bytes: currentBytes });
    currentItems = [];
    currentBytes = 0;
  };
  for (const item of items) {
    if (currentItems.length > 0 && currentBytes + item.size > budgetBytes) flush();
    currentItems.push(item);
    currentBytes += item.size;
    if (item.size >= budgetBytes) flush();
  }
  flush();
  return batches;
}

export interface DocumentUploadProgress {
  /** Files uploaded so far (results returned by completed batches). */
  uploadedCount: number;
  /** Total files in the upload. */
  totalCount: number;
  /** 1-based index of the batch that is starting or just finished. */
  batchIndex: number;
  totalBatches: number;
}

export interface UploadDocumentsInBatchesOptions<R = unknown> {
  budgetBytes?: number;
  onProgress?: (progress: DocumentUploadProgress) => void;
  /** Called after each successful batch with all results uploaded so far, in original order. */
  onBatchUploaded?: (uploaded: R[]) => void;
}

/**
 * Raised when a batch fails after earlier batches (possibly zero) succeeded. `uploaded` carries the
 * merged results of successful batches in original item order, so callers can keep the persisted
 * mappings and retry only the remaining items; `cause` is the original failure of the failed batch.
 */
export class PartialDocumentUploadError<R = unknown> extends Error {
  readonly uploaded: R[];
  readonly totalCount: number;
  readonly failedBatchIndex: number;
  readonly totalBatches: number;

  constructor(details: {
    uploaded: R[];
    totalCount: number;
    failedBatchIndex: number;
    totalBatches: number;
    cause?: unknown;
  }) {
    super(
      DOCUMENT_UPLOAD_MESSAGES.partialFailure(
        details.uploaded.length,
        details.failedBatchIndex,
        documentUploadFailureReason(details.cause),
      ),
      { cause: details.cause },
    );
    this.name = 'PartialDocumentUploadError';
    this.uploaded = details.uploaded;
    this.totalCount = details.totalCount;
    this.failedBatchIndex = details.failedBatchIndex;
    this.totalBatches = details.totalBatches;
  }
}

/** User-facing reason of a failed upload: the underlying error message, or the generic fallback. */
export function documentUploadFailureReason(cause: unknown): string {
  if (cause instanceof Error && cause.message.trim()) return cause.message.trim();
  if (typeof cause === 'string' && cause.trim()) return cause.trim();
  return i18n.t('shared:upload.failed');
}

/**
 * Runs one request per planned batch, sequentially and in order. Results of successful batches are
 * merged in original item order. Progress fires when a batch starts and again after it succeeds.
 * A failing batch stops further batches and throws PartialDocumentUploadError with the merged
 * results so far, keeping the API contract identical to a single request when everything succeeds.
 */
export async function uploadDocumentsInBatches<T extends { size: number }, R>(
  items: readonly T[],
  uploadBatch: (batchItems: T[]) => Promise<R[]>,
  options: UploadDocumentsInBatchesOptions<R> = {},
): Promise<R[]> {
  const batches = planDocumentUploadBatches(items, options.budgetBytes);
  const totalBatches = batches.length;
  const totalCount = items.length;
  const uploaded: R[] = [];
  for (let index = 0; index < batches.length; index += 1) {
    const batch = batches[index];
    const batchIndex = index + 1;
    options.onProgress?.({ uploadedCount: uploaded.length, totalCount, batchIndex, totalBatches });
    try {
      const batchResults = await uploadBatch(batch.items);
      uploaded.push(...batchResults);
    } catch (cause) {
      throw new PartialDocumentUploadError<R>({
        uploaded: [...uploaded],
        totalCount,
        failedBatchIndex: batchIndex,
        totalBatches,
        cause,
      });
    }
    options.onBatchUploaded?.([...uploaded]);
    options.onProgress?.({ uploadedCount: uploaded.length, totalCount, batchIndex, totalBatches });
  }
  return uploaded;
}

let pastedNameSequence = 0;

function timestampLabel(now: number): string {
  const date = new Date(now);
  const pad = (value: number) => String(value).padStart(2, '0');
  return `${date.getFullYear()}${pad(date.getMonth() + 1)}${pad(date.getDate())}-${pad(date.getHours())}${pad(date.getMinutes())}${pad(date.getSeconds())}`;
}

function extensionOfName(name: string): string | undefined {
  const lower = name.toLowerCase();
  const dot = lower.lastIndexOf('.');
  return dot <= 0 || dot === lower.length - 1 ? undefined : lower.slice(dot);
}

/**
 * Chrome names every pasted screenshot `image.png` and Safari may omit the name entirely, so
 * clipboard images always get a timestamped, sequence-suffixed name; otherwise repeated pastes
 * would collide on the backend's same-name CONFLICT rule. Named non-image clipboard files keep
 * their name; unnamed files with an unrecognized MIME type use a generic binary extension.
 */
export function pastedFileForUpload(file: File, now: number = Date.now()): File {
  const mimeType = (file.type ?? '').toLowerCase();
  const name = (file.name ?? '').trim();
  const clipboardImage = mimeType.startsWith('image/');
  if (!clipboardImage && name !== '') return file;
  const extension = EXTENSION_BY_MIME_TYPE[mimeType] ?? extensionOfName(name) ?? '.bin';
  pastedNameSequence += 1;
  // Keep the established filename prefix: this becomes a persisted attachment name, not UI copy.
  const generated = `粘贴-${timestampLabel(now)}-${pastedNameSequence}${extension}`;
  return new File([file], generated, { type: file.type, lastModified: file.lastModified });
}

export interface DocumentTransferItemLike {
  kind?: string;
  type?: string;
  getAsFile?: () => File | null;
  webkitGetAsEntry?: () => { isDirectory?: boolean } | null;
}

export interface DocumentTransferLike {
  types?: ArrayLike<string> | null;
  files?: ArrayLike<File> | null;
  items?: ArrayLike<DocumentTransferItemLike> | null;
}

export function transferContainsFiles(transfer?: DocumentTransferLike | null): boolean {
  return Array.from(transfer?.types ?? []).includes('Files');
}

export interface DroppedDocuments {
  files: File[];
  containsDirectory: boolean;
}

export function documentsFromDataTransfer(transfer?: DocumentTransferLike | null): DroppedDocuments {
  const files: File[] = [];
  let containsDirectory = false;
  for (const item of Array.from(transfer?.items ?? [])) {
    if (item.kind !== 'file') continue;
    if (item.webkitGetAsEntry?.()?.isDirectory) {
      containsDirectory = true;
      continue;
    }
    const file = item.getAsFile?.();
    if (file) files.push(file);
  }
  if (files.length === 0 && !containsDirectory) {
    files.push(...Array.from(transfer?.files ?? []));
  }
  return { files, containsDirectory };
}

export function filesFromClipboard(clipboard?: DocumentTransferLike | null): File[] {
  const files: File[] = [];
  for (const item of Array.from(clipboard?.items ?? [])) {
    if (item.kind !== 'file') continue;
    const file = item.getAsFile?.();
    if (file) files.push(file);
  }
  if (files.length === 0) files.push(...Array.from(clipboard?.files ?? []));
  return files;
}
