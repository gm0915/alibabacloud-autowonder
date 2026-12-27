import { describe, expect, it, vi } from 'vitest';
import {
  DOCUMENT_ACCEPT_ATTRIBUTE,
  DOCUMENT_MAX_FILE_BYTES,
  DOCUMENT_REQUEST_BUDGET_BYTES,
  DOCUMENT_UPLOAD_MESSAGES,
  PartialDocumentUploadError,
  documentsFromDataTransfer,
  filesFromClipboard,
  pastedFileForUpload,
  planDocumentUploadBatches,
  transferContainsFiles,
  uploadDocumentsInBatches,
  validateDocumentSelection,
} from './documentUpload';

function file(name: string, options: { size?: number; type?: string } = {}): File {
  const created = new File([new Uint8Array(4)], name, { type: options.type ?? 'application/octet-stream' });
  if (options.size !== undefined) Object.defineProperty(created, 'size', { value: options.size });
  return created;
}

function bytes(megabytes: number): number {
  return megabytes * 1024 * 1024;
}

const emptyContext = { existingNames: [] };

describe('documentUpload rules', () => {
  it('does not restrict the file picker by extension', () => {
    expect(DOCUMENT_ACCEPT_ATTRIBUTE).toBeUndefined();
  });

  it.each(['notes.xlsx', 'legacy.xls', 'data.csv', 'slides.pptx', 'custom.backup', 'README'])('accepts %s without a format whitelist', (name) => {
    expect(validateDocumentSelection([file(name)], emptyContext)).toEqual({ ok: true });
  });

  it('accepts an empty selection and a supported batch within every limit', () => {
    expect(validateDocumentSelection([], emptyContext)).toEqual({ ok: true });
    expect(validateDocumentSelection(
      [file('plan.md'), file('shot.png', { type: 'image/png' })],
      { existingNames: ['old.md', 'old.png'] },
    )).toEqual({ ok: true });
  });

  it('preserves the filename and bytes of arbitrary clipboard files', () => {
    const attachment = file('data.custom');
    expect(pastedFileForUpload(attachment)).toBe(attachment);
    expect(pastedFileForUpload(file('README'))).toHaveProperty('name', 'README');
  });

  it('accepts a file exactly at the 100 MB platform limit and rejects one above it', () => {
    expect(validateDocumentSelection([file('at-limit.pdf', { size: DOCUMENT_MAX_FILE_BYTES })], emptyContext)).toEqual({ ok: true });
    expect(validateDocumentSelection([file('big.pdf', { size: bytes(100) + 1 })], emptyContext)).toEqual({
      ok: false,
      message: DOCUMENT_UPLOAD_MESSAGES.fileTooLarge,
    });
    expect(DOCUMENT_UPLOAD_MESSAGES.fileTooLarge).toContain('100 MB');
  });

  it('no longer caps the document count at ten', () => {
    const eleven = Array.from({ length: 11 }, (_, index) => file(`doc-${index}.md`));
    expect(validateDocumentSelection(eleven, emptyContext)).toEqual({ ok: true });
    expect(validateDocumentSelection([file('extra.md')], {
      existingNames: eleven.map((item) => item.name),
      existingCount: 11,
    })).toEqual({ ok: true });
  });

  it('no longer caps the total selection size at 20 MB', () => {
    const heavy = Array.from({ length: 6 }, (_, index) => file(`heavy-${index}.pdf`, { size: bytes(4) }));
    expect(validateDocumentSelection(heavy, {
      existingNames: ['old.md'],
      existingTotalBytes: bytes(19),
    })).toEqual({ ok: true });
  });

  it('rejects names that already exist or repeat inside the selection', () => {
    expect(validateDocumentSelection([file('Plan.md')], { existingNames: ['plan.md'] })).toEqual({
      ok: false,
      message: DOCUMENT_UPLOAD_MESSAGES.duplicate('Plan.md'),
    });
    expect(validateDocumentSelection([file('same.md'), file('same.md')], emptyContext)).toEqual({
      ok: false,
      message: DOCUMENT_UPLOAD_MESSAGES.duplicate('same.md'),
    });
  });
});

describe('planDocumentUploadBatches', () => {
  it('returns no batches for an empty selection', () => {
    expect(planDocumentUploadBatches([])).toEqual([]);
  });

  it('keeps a selection that exactly fills the budget in one batch', () => {
    const items = [file('a.bin', { size: bytes(100) }), file('b.bin', { size: bytes(80) })];
    const batches = planDocumentUploadBatches(items, bytes(180));
    expect(batches).toHaveLength(1);
    expect(batches[0].items).toEqual(items);
    expect(batches[0].bytes).toBe(bytes(180));
  });

  it('starts a new batch when the next item would exceed the budget, preserving order', () => {
    const a = file('a.bin', { size: bytes(100) });
    const b = file('b.bin', { size: bytes(100) });
    const c = file('c.bin', { size: bytes(10) });
    const batches = planDocumentUploadBatches([a, b, c], bytes(180));
    expect(batches.map((batch) => batch.items.map((item) => item.name))).toEqual([['a.bin'], ['b.bin', 'c.bin']]);
    expect(batches.map((batch) => batch.bytes)).toEqual([bytes(100), bytes(110)]);
  });

  it('puts an item at or above the budget in its own batch', () => {
    const small = file('small.bin', { size: bytes(1) });
    const huge = file('huge.bin', { size: bytes(180) });
    const over = file('over.bin', { size: bytes(300) });
    const tail = file('tail.bin', { size: bytes(2) });
    const batches = planDocumentUploadBatches([small, huge, over, tail], bytes(180));
    expect(batches.map((batch) => batch.items.map((item) => item.name))).toEqual([['small.bin'], ['huge.bin'], ['over.bin'], ['tail.bin']]);
    expect(batches.map((batch) => batch.bytes)).toEqual([bytes(1), bytes(180), bytes(300), bytes(2)]);
  });

  it('defaults to the 180 MB request budget', () => {
    expect(DOCUMENT_REQUEST_BUDGET_BYTES).toBe(bytes(180));
    const items = [file('a.bin', { size: bytes(100) }), file('b.bin', { size: bytes(100) })];
    expect(planDocumentUploadBatches(items)).toHaveLength(2);
  });
});

describe('uploadDocumentsInBatches', () => {
  it('returns an empty result without calling the uploader for an empty selection', async () => {
    const uploadBatch = vi.fn(async (_batch: File[]) => [] as string[]);
    await expect(uploadDocumentsInBatches<File, string>([], uploadBatch)).resolves.toEqual([]);
    expect(uploadBatch).not.toHaveBeenCalled();
  });

  it('uploads batches sequentially, reports progress and merges results in original order', async () => {
    const items = [
      file('a.bin', { size: bytes(60) }),
      file('b.bin', { size: bytes(60) }),
      file('c.bin', { size: bytes(60) }),
    ];
    const progress: unknown[] = [];
    const mergedSnapshots: string[][] = [];
    const calls: string[][] = [];
    const uploadBatch = vi.fn(async (batch: File[]) => {
      calls.push(batch.map((item) => item.name));
      return batch.map((item) => `artifact:${item.name}`);
    });

    const results = await uploadDocumentsInBatches(items, uploadBatch, {
      budgetBytes: 100 * 1024 * 1024,
      onProgress: (value) => progress.push(value),
      onBatchUploaded: (uploaded) => mergedSnapshots.push([...uploaded]),
    });

    expect(results).toEqual(['artifact:a.bin', 'artifact:b.bin', 'artifact:c.bin']);
    expect(mergedSnapshots).toEqual([
      ['artifact:a.bin'],
      ['artifact:a.bin', 'artifact:b.bin'],
      ['artifact:a.bin', 'artifact:b.bin', 'artifact:c.bin'],
    ]);
    expect(calls).toEqual([['a.bin'], ['b.bin'], ['c.bin']]);
    expect(progress).toEqual([
      { uploadedCount: 0, totalCount: 3, batchIndex: 1, totalBatches: 3 },
      { uploadedCount: 1, totalCount: 3, batchIndex: 1, totalBatches: 3 },
      { uploadedCount: 1, totalCount: 3, batchIndex: 2, totalBatches: 3 },
      { uploadedCount: 2, totalCount: 3, batchIndex: 2, totalBatches: 3 },
      { uploadedCount: 2, totalCount: 3, batchIndex: 3, totalBatches: 3 },
      { uploadedCount: 3, totalCount: 3, batchIndex: 3, totalBatches: 3 },
    ]);
  });

  it('calls the uploader once with the same files array for a single batch', async () => {
    const items = [file('spec.md'), file('notes.txt')];
    const uploadBatch = vi.fn(async (batch: File[]) => batch.map((item) => item.name));
    const results = await uploadDocumentsInBatches(items, uploadBatch);
    expect(uploadBatch).toHaveBeenCalledTimes(1);
    expect(uploadBatch.mock.calls[0][0]).toEqual(items);
    expect(results).toEqual(['spec.md', 'notes.txt']);
  });

  it('stops on a failing batch and throws a partial error carrying uploaded results and reason', async () => {
    const items = [
      file('a.bin', { size: bytes(60) }),
      file('b.bin', { size: bytes(60) }),
      file('c.bin', { size: bytes(60) }),
    ];
    const uploadBatch = vi.fn(async (batch: File[]) => {
      if (batch[0].name === 'b.bin') throw new Error('storage down');
      return batch.map((item) => `artifact:${item.name}`);
    });

    let caught: unknown;
    try {
      await uploadDocumentsInBatches(items, uploadBatch, { budgetBytes: 100 * 1024 * 1024 });
    } catch (error) {
      caught = error;
    }

    expect(caught).toBeInstanceOf(PartialDocumentUploadError);
    const partial = caught as PartialDocumentUploadError<string>;
    expect(partial.name).toBe('PartialDocumentUploadError');
    expect(partial.uploaded).toEqual(['artifact:a.bin']);
    expect(partial.totalCount).toBe(3);
    expect(partial.failedBatchIndex).toBe(2);
    expect(partial.totalBatches).toBe(3);
    expect((partial.cause as Error).message).toBe('storage down');
    expect(partial.message).toBe('已成功上传 1 个，第 2 批失败：storage down');
    expect(uploadBatch).toHaveBeenCalledTimes(2);
  });

  it('falls back to the generic failure reason when the batch error has no message', async () => {
    const items = [file('a.bin', { size: bytes(10) })];
    let caught: unknown;
    try {
      await uploadDocumentsInBatches(items, async () => { throw new Error('   '); });
    } catch (error) {
      caught = error;
    }
    expect(caught).toBeInstanceOf(PartialDocumentUploadError);
    expect((caught as Error).message).toBe('已成功上传 0 个，第 1 批失败：上传失败');
  });
});

describe('pastedFileForUpload', () => {
  it('regenerates a unique supported name for consecutive screenshot pastes', () => {
    const shot = new File(['png'], 'image.png', { type: 'image/png' });

    const first = pastedFileForUpload(shot, 1_700_000_000_000);
    const second = pastedFileForUpload(shot, 1_700_000_000_000);

    expect(first.name).toMatch(/^粘贴-\d{8}-\d{6}-\d+\.png$/);
    expect(second.name).toMatch(/^粘贴-\d{8}-\d{6}-\d+\.png$/);
    expect(first.name).not.toBe(second.name);
    expect(first.type).toBe('image/png');
    expect(first.size).toBe(shot.size);
  });

  it('derives the extension from the clipboard MIME type when the name is missing', () => {
    const jpeg = new File(['jpg'], '', { type: 'image/jpeg' });
    expect(pastedFileForUpload(jpeg, 1).name).toMatch(/^粘贴-\d{8}-\d{6}-\d+\.jpg$/);
  });

  it('keeps named non-image clipboard files untouched', () => {
    const pdf = new File(['pdf'], 'report.pdf', { type: 'application/pdf' });
    expect(pastedFileForUpload(pdf, 1)).toBe(pdf);
  });

  it('gives pasted GIF images and unnamed binary files usable names', () => {
    expect(pastedFileForUpload(file('anim.gif', { type: 'image/gif' }), 1).name).toMatch(/\.gif$/);
    expect(pastedFileForUpload(file(''), 1).name).toMatch(/\.bin$/);
  });
});

describe('transfer helpers', () => {
  it('detects file drags through the data transfer types', () => {
    expect(transferContainsFiles({ types: ['Files'] })).toBe(true);
    expect(transferContainsFiles({ types: ['text/plain'] })).toBe(false);
    expect(transferContainsFiles(undefined)).toBe(false);
  });

  it('collects dropped files from data transfer items', () => {
    const dropped = file('plan.md');
    expect(documentsFromDataTransfer({ types: ['Files'], items: [{ kind: 'file', getAsFile: () => dropped }] })).toEqual({
      files: [dropped],
      containsDirectory: false,
    });
  });

  it('flags dropped directories instead of forwarding them as files', () => {
    expect(documentsFromDataTransfer({
      types: ['Files'],
      items: [{ kind: 'file', webkitGetAsEntry: () => ({ isDirectory: true }) }],
    })).toEqual({ files: [], containsDirectory: true });
  });

  it('falls back to dataTransfer.files when items are unavailable', () => {
    const dropped = file('plan.md');
    expect(documentsFromDataTransfer({ types: ['Files'], files: [dropped] })).toEqual({
      files: [dropped],
      containsDirectory: false,
    });
  });

  it('returns no files for dragged page content that is not a local file', () => {
    expect(documentsFromDataTransfer({ types: ['text/uri-list'], items: [{ kind: 'string' }] })).toEqual({
      files: [],
      containsDirectory: false,
    });
  });

  it('collects clipboard files and ignores text entries', () => {
    const shot = new File(['png'], 'image.png', { type: 'image/png' });
    expect(filesFromClipboard({ items: [{ kind: 'string' }, { kind: 'file', getAsFile: () => shot }] })).toEqual([shot]);
  });

  it('returns an empty list for plain-text clipboard payloads', () => {
    expect(filesFromClipboard({ items: [{ kind: 'string', type: 'text/plain' }] })).toEqual([]);
  });

  it('falls back to clipboardData.files when items are unavailable', () => {
    const shot = new File(['png'], 'image.png', { type: 'image/png' });
    expect(filesFromClipboard({ files: [shot] })).toEqual([shot]);
  });
});
