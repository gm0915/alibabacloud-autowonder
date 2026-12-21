import { afterEach, expect, it, vi } from 'vitest';
import { act, renderHook, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { message } from 'antd';
import { server } from '@/test/mocks/server';
import { i18n } from '@/shared/i18n';
import { PartialDocumentUploadError } from '@/shared/lib/documentUpload';
import { useDeleteScheduledTask, useDeleteScheduledTaskDocument, useRunScheduledTaskNow, useUploadScheduledTaskDocuments } from './hooks';

afterEach(async () => { vi.restoreAllMocks(); await act(() => i18n.changeLanguage('zh-CN')); });

function sizedFile(name: string, megabytes: number): File {
  const created = new File(['x'], name, { type: 'application/octet-stream' });
  Object.defineProperty(created, 'size', { value: megabytes * 1024 * 1024 });
  return created;
}

function artifact(id: number, name: string) {
  return { id, workitemId: null, dispatchId: null, name: `requirements/${name}`, type: 'REQUIREMENT_DOC', size: 1, gmtCreate: '' };
}

it('uses the current language for all four deferred mutation completions and retains payload/query contracts', async () => {
  let release!: () => void;
  const pending = new Promise<void>(resolve => { release = resolve; });
  const requests: { url: string; body?: unknown }[] = [];
  server.use(
    http.post('/api/scheduled-tasks/9/run-now', async ({ request }) => { requests.push({ url: request.url, body: await request.json() }); await pending; return HttpResponse.json({ success: true, code: '0', data: { id: 7 } }); }),
    http.delete('/api/scheduled-tasks/9', async ({ request }) => { requests.push({ url: request.url }); await pending; return HttpResponse.json({ success: true, code: '0', data: null }); }),
    http.post('/api/scheduled-tasks/9/documents', async ({ request }) => { requests.push({ url: request.url }); await pending; return HttpResponse.json({ success: true, code: '0', data: [] }); }),
    http.delete('/api/scheduled-tasks/9/documents/77', async ({ request }) => { requests.push({ url: request.url }); await pending; return HttpResponse.json({ success: true, code: '0', data: null }); }),
  );
  const success = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const invalidate = vi.spyOn(client, 'invalidateQueries');
  const { result } = renderHook(() => ({ run: useRunScheduledTaskNow(), remove: useDeleteScheduledTask(), upload: useUploadScheduledTaskDocuments(), document: useDeleteScheduledTaskDocument() }), { wrapper: ({ children }) => <QueryClientProvider client={client}>{children}</QueryClientProvider> });
  act(() => {
    result.current.run.mutate({ id: 9, version: 3, requestId: 'canonical-request-id' });
    result.current.remove.mutate({ id: 9, version: 3 });
    result.current.upload.mutate({ id: 9, files: [new File(['raw'], '原始.md', { type: 'text/markdown' })] });
    result.current.document.mutate({ id: 9, artifactId: 77 });
  });
  await waitFor(() => expect(requests).toHaveLength(4));
  expect(success).not.toHaveBeenCalled();
  await act(() => i18n.changeLanguage('en-US'));
  act(() => release());
  await waitFor(() => expect(success).toHaveBeenCalledTimes(4));
  expect(success.mock.calls.map(([text]) => text).sort()).toEqual(['Attachment deleted', 'Requirement documents uploaded', 'Run created', 'Scheduled task deleted'].sort());
  expect(requests.find(request => request.url.endsWith('/run-now'))?.body).toEqual({ version: 3, requestId: 'canonical-request-id' });
  expect(requests.some(request => new URL(request.url).searchParams.get('version') === '3')).toBe(true);
  expect(invalidate).toHaveBeenCalledWith({ queryKey: ['scheduled-tasks', 9, 'documents'] });
  expect(invalidate).toHaveBeenCalledWith({ queryKey: ['scheduled-task-runs', 9] });
});

it('uploads scheduled task documents in ordered batches, reports progress and merges artifacts', async () => {
  let requests = 0;
  const appendSpy = vi.spyOn(FormData.prototype, 'append');
  server.use(
    http.post('/api/scheduled-tasks/9/documents', () => {
      requests += 1;
      return HttpResponse.json({
        success: true,
        code: '0',
        data: requests === 1
          ? [artifact(1, 'first.bin')]
          : [artifact(2, 'second.bin'), artifact(3, 'third.bin')],
      });
    }),
  );
  const success = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const { result } = renderHook(() => useUploadScheduledTaskDocuments(), {
    wrapper: ({ children }) => <QueryClientProvider client={client}>{children}</QueryClientProvider>,
  });
  const progress: Array<{ uploadedCount: number; totalCount: number; batchIndex: number; totalBatches: number }> = [];
  const files = [sizedFile('first.bin', 100), sizedFile('second.bin', 100), sizedFile('third.bin', 10)];

  const merged = await result.current.mutateAsync({ id: 9, files, onProgress: (value) => progress.push(value) });

  expect(requests).toBe(2);
  expect(appendSpy.mock.calls.filter(([field]) => field === 'files').map(([, value]) => (value as File).name))
    .toEqual(['first.bin', 'second.bin', 'third.bin']);
  expect(merged.map((item) => item.id)).toEqual([1, 2, 3]);
  expect(progress.at(-1)).toEqual({ uploadedCount: 3, totalCount: 3, batchIndex: 2, totalBatches: 2 });
  expect(progress).toContainEqual({ uploadedCount: 1, totalCount: 3, batchIndex: 2, totalBatches: 2 });
  await waitFor(() => expect(success).toHaveBeenCalledWith('需求文档已上传'));
});

it('keeps merged artifacts and invalidates documents when a later batch fails', async () => {
  let requests = 0;
  server.use(
    http.post('/api/scheduled-tasks/9/documents', () => {
      requests += 1;
      if (requests === 1) return HttpResponse.json({ success: true, code: '0', data: [artifact(1, 'first.bin')] });
      return HttpResponse.json({ success: false, code: 'STORAGE_ERROR', message: 'storage down', traceId: null }, { status: 500 });
    }),
  );
  const errorSpy = vi.spyOn(message, 'error').mockImplementation(() => undefined as never);
  const successSpy = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
  const client = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } });
  const invalidate = vi.spyOn(client, 'invalidateQueries');
  const { result } = renderHook(() => useUploadScheduledTaskDocuments(), {
    wrapper: ({ children }) => <QueryClientProvider client={client}>{children}</QueryClientProvider>,
  });

  let caught: unknown;
  try {
    await result.current.mutateAsync({ id: 9, files: [sizedFile('first.bin', 100), sizedFile('second.bin', 100)] });
  } catch (error) {
    caught = error;
  }

  expect(caught).toBeInstanceOf(PartialDocumentUploadError);
  const partial = caught as PartialDocumentUploadError<{ id: number }>;
  expect(partial.uploaded.map((item) => item.id)).toEqual([1]);
  expect(partial.totalCount).toBe(2);
  expect(partial.failedBatchIndex).toBe(2);
  expect(partial.totalBatches).toBe(2);
  expect(partial.message).toBe('已成功上传 1 个，第 2 批失败：storage down');
  await waitFor(() => expect(invalidate).toHaveBeenCalledWith({ queryKey: ['scheduled-tasks', 9, 'documents'] }));
  expect(successSpy).not.toHaveBeenCalled();
  // The create page owns the failure toast; the hook only refreshes persisted batches.
  expect(errorSpy).not.toHaveBeenCalled();
});
