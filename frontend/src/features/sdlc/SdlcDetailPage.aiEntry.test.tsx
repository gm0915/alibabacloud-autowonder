import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { SdlcDetailPage } from './SdlcDetailPage';
import { useAuthStore } from '@/shared/auth/store';

vi.mock('@/shared/realtime/useRealtime', () => ({ useRealtime: () => {} }));
vi.mock('./featureFlags', () => ({ SDLC_AI_ENABLED: true }));

function renderPage() {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={['/sdlcs/1']}>
        <Routes><Route path="/sdlcs/:id" element={<SdlcDetailPage />} /></Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe('SdlcDetailPage AI assist', () => {
  beforeEach(() => {
    useAuthStore.getState().clear();
    useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'O', description: '' }, 'READ_WRITE');
    server.use(http.get('/api/workspaces/current/members', () => HttpResponse.json({ success: true, data: [] })));
  });

  it('creates the AI session against the current workflow so its version records the parent', async () => {
    let created: unknown;
    server.use(
      http.get('/api/sdlcs/1', () => HttpResponse.json({
        success: true, data: { id: '1', name: '优化目标流程', status: 'DRAFT', steps: [] },
      })),
      http.post('/api/ai/sessions', async ({ request }) => {
        created = await request.json();
        return HttpResponse.json({ success: true, data: 300 });
      }),
      http.get('/api/ai/sessions/300', () => HttpResponse.json({
        success: true,
        data: {
          id: 300, scene: 'SDLC_GEN', bizRefType: 'SDLC', bizRefId: 1, status: 'WAIT_USER',
          resultJson: null, error: null, gmtCreate: '2026-01-01', messages: [],
        },
      })),
    );

    renderPage();
    fireEvent.click(await screen.findByRole('button', { name: 'AI 辅助' }));
    fireEvent.change(await screen.findByRole('textbox'), { target: { value: '优化评审步骤' } });
    fireEvent.click(screen.getByRole('button', { name: '发送' }));

    await waitFor(() => expect(created).toEqual({
      scene: 'SDLC_GEN', bizRefType: 'SDLC', bizRefId: 1, input: '优化评审步骤',
    }));
  });
});
