import { afterEach, describe, expect, it, vi } from 'vitest';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderHook, waitFor } from '@testing-library/react';
import { message } from 'antd';
import type { ReactNode } from 'react';

vi.mock('./api', () => ({
  uploadRequirementDocuments: vi.fn(),
}));

import * as api from './api';
import { useUploadRequirementDocuments } from './hooks';
import { PartialDocumentUploadError, type DocumentUploadProgress } from '@/shared/lib/documentUpload';
import { ApiError } from '@/shared/types/common';
import type { Artifact } from '@/shared/types/workitem';

const uploadMock = vi.mocked(api.uploadRequirementDocuments);

afterEach(() => {
  vi.restoreAllMocks();
  uploadMock.mockReset();
});

function sizedFile(name: string, megabytes: number): File {
  const created = new File(['x'], name, { type: 'application/octet-stream' });
  Object.defineProperty(created, 'size', { value: megabytes * 1024 * 1024 });
  return created;
}

function artifact(id: number, name: string): Artifact {
  return {
    id,
    workitemId: 42,
    dispatchId: null,
    name: `requirements/${name}`,
    type: 'REQUIREMENT_DOC',
    size: 1,
    gmtCreate: '',
  };
}

function renderUploadHook() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } });
  const invalidate = vi.spyOn(client, 'invalidateQueries');
  const wrapper = ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={client}>{children}</QueryClientProvider>
  );
  const { result } = renderHook(() => useUploadRequirementDocuments(42), { wrapper });
  return { result, invalidate };
}

describe('useUploadRequirementDocuments batching', () => {
  it('uploads oversized selections in ordered batches and resolves merged artifacts', async () => {
    uploadMock
      .mockResolvedValueOnce([artifact(1, 'first.bin')])
      .mockResolvedValueOnce([artifact(2, 'second.bin'), artifact(3, 'third.bin')]);
    const success = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    const { result, invalidate } = renderUploadHook();
    const progress: DocumentUploadProgress[] = [];

    const merged = await result.current.mutateAsync({
      files: [sizedFile('first.bin', 100), sizedFile('second.bin', 100), sizedFile('third.bin', 10)],
      onProgress: (value) => progress.push(value),
    });

    expect(uploadMock).toHaveBeenCalledTimes(2);
    expect(uploadMock.mock.calls[0][0]).toBe(42);
    expect(uploadMock.mock.calls[0][1].map((item) => item.name)).toEqual(['first.bin']);
    expect(uploadMock.mock.calls[1][1].map((item) => item.name)).toEqual(['second.bin', 'third.bin']);
    expect(merged.map((item) => item.id)).toEqual([1, 2, 3]);
    expect(progress.at(-1)).toEqual({ uploadedCount: 3, totalCount: 3, batchIndex: 2, totalBatches: 2 });
    expect(progress).toContainEqual({ uploadedCount: 1, totalCount: 3, batchIndex: 2, totalBatches: 2 });
    await waitFor(() => expect(success).toHaveBeenCalledWith('需求文档已上传'));
    expect(invalidate).toHaveBeenCalledWith({ queryKey: ['workitem', 42, 'requirement-documents'] });
  });

  it('calls the API once with the original files for a normal single-batch selection', async () => {
    uploadMock.mockResolvedValueOnce([artifact(1, 'spec.md'), artifact(2, 'notes.txt')]);
    vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    const { result } = renderUploadHook();
    const files = [new File(['a'], 'spec.md'), new File(['b'], 'notes.txt')];

    const merged = await result.current.mutateAsync({ files });

    expect(uploadMock).toHaveBeenCalledTimes(1);
    expect(uploadMock.mock.calls[0][1]).toEqual(files);
    expect(merged.map((item) => item.id)).toEqual([1, 2]);
  });

  it('shows the partial failure message and refreshes persisted batches when a later batch fails', async () => {
    uploadMock
      .mockResolvedValueOnce([artifact(1, 'first.bin')])
      .mockRejectedValueOnce(new ApiError('50000', 'storage down', null));
    const error = vi.spyOn(message, 'error').mockImplementation(() => undefined as never);
    const success = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    const { result, invalidate } = renderUploadHook();

    let caught: unknown;
    try {
      await result.current.mutateAsync({ files: [sizedFile('first.bin', 100), sizedFile('second.bin', 100)] });
    } catch (failure) {
      caught = failure;
    }

    expect(caught).toBeInstanceOf(PartialDocumentUploadError);
    const partial = caught as PartialDocumentUploadError<Artifact>;
    expect(partial.uploaded.map((item) => item.id)).toEqual([1]);
    expect(partial.totalCount).toBe(2);
    expect(partial.failedBatchIndex).toBe(2);
    expect(partial.totalBatches).toBe(2);
    expect(partial.message).toBe('已成功上传 1 个，第 2 批失败：storage down');
    await waitFor(() => expect(error).toHaveBeenCalledWith('已成功上传 1 个，第 2 批失败：storage down'));
    expect(invalidate).toHaveBeenCalledWith({ queryKey: ['workitem', 42, 'requirement-documents'] });
    expect(success).not.toHaveBeenCalled();
  });

  it('shows the failure reason when the first batch fails and skips the refresh when nothing was uploaded', async () => {
    uploadMock.mockRejectedValueOnce(new ApiError('50000', 'storage down', null));
    const error = vi.spyOn(message, 'error').mockImplementation(() => undefined as never);
    const { result, invalidate } = renderUploadHook();

    await expect(result.current.mutateAsync({ files: [new File(['a'], 'spec.md')] })).rejects.toBeInstanceOf(PartialDocumentUploadError);

    await waitFor(() => expect(error).toHaveBeenCalledWith('已成功上传 0 个，第 1 批失败：storage down'));
    expect(invalidate).not.toHaveBeenCalled();
  });
});
