import { afterEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { message } from 'antd';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';

vi.mock('@/shared/auth/useAccessCommand', () => ({
  useAccessCommand: () => vi.fn((_required: unknown, _action: string, command: () => unknown) => command()),
}));

import { RequirementDocumentsCard } from './RequirementDocumentsCard';

function sizedFile(name: string): File {
  const created = new File(['x'], name, { type: 'application/octet-stream' });
  Object.defineProperty(created, 'size', { value: 100 * 1024 * 1024 });
  return created;
}

function artifact(id: number, name: string) {
  return { id, workitemId: 42, dispatchId: null, name: `requirements/${name}`, type: 'REQUIREMENT_DOC', size: 1, gmtCreate: '' };
}

afterEach(() => {
  vi.restoreAllMocks();
});

describe('RequirementDocumentsCard batched upload', () => {
  it('shows the partial failure message and refreshes persisted batches when a later batch fails', async () => {
    let requests = 0;
    const errorSpy = vi.spyOn(message, 'error').mockImplementation(() => undefined as never);
    server.use(http.post('/api/workitems/42/requirement-documents', () => {
      requests += 1;
      if (requests === 1) {
        return HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: [artifact(1, 'first.bin')] });
      }
      return HttpResponse.json({ success: false, code: 'STORAGE_ERROR', message: 'storage down', traceId: null }, { status: 500 });
    }));
    const client = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } });
    const invalidate = vi.spyOn(client, 'invalidateQueries');
    render(
      <QueryClientProvider client={client}>
        <RequirementDocumentsCard workitemId={42} documents={[]} />
      </QueryClientProvider>,
    );

    fireEvent.change(screen.getByTestId('requirement-document-file-input'), {
      target: { files: [sizedFile('first.bin'), sizedFile('second.bin')] },
    });

    await waitFor(() => expect(errorSpy).toHaveBeenCalledWith('已成功上传 1 个，第 2 批失败：storage down'));
    expect(requests).toBe(2);
    expect(invalidate).toHaveBeenCalledWith({ queryKey: ['workitem', 42, 'requirement-documents'] });
  });
});
