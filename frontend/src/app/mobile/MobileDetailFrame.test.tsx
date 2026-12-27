import { useRef, useState } from 'react';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { createMemoryRouter, Outlet, RouterProvider, useLocation } from 'react-router-dom';
import { describe, expect, it, vi } from 'vitest';
import { DetailDock, DetailTopAction, useDetailBack, useMobileEditGuard, useDetailEditor } from '@/shared/ui/MobileDetail';
import { PageBackButton } from '@/shared/ui/PageBackButton';
import { MobileDetailFrame, detailScreen } from './MobileDetailFrame';

vi.mock('@/shared/layout/DisplayModeProvider', () => ({
  useDisplayMode: () => ({ isMobile: true, isMobileBrowser: true, setMode: vi.fn() }),
}));

function Layout() {
  const ref = useRef<HTMLElement>(null);
  const { pathname } = useLocation();
  return <MobileDetailFrame workspace={1} screen={detailScreen(pathname)} scrollRef={ref} header={<header>List</header>}>
    <main ref={ref}><Outlet /></main>
  </MobileDetailFrame>;
}

function Editor() {
  const [dirty, setDirty] = useState(false);
  const release = useMobileEditGuard(dirty);
  const back = useDetailBack('/agents/1');
  return <>
    <input onChange={() => setDirty(true)} />
    <DetailTopAction><button onClick={() => { release(); back(); }}>Save</button></DetailTopAction>
  </>;
}

function Detail() {
  const [editing, setEditing] = useDetailEditor();
  return <>
    <PageBackButton to="/scheduled-tasks/10" label="Duplicate back" />
    {editing ? <input /> : <DetailDock><button onClick={() => setEditing(true)}>Edit</button></DetailDock>}
  </>;
}

function setup(initial: string) {
  const router = createMemoryRouter([{ element: <Layout />, children: [
    { path: '/agents/1/edit', element: <Editor /> },
    { path: '/scheduled-task-runs/1', element: <Detail /> },
    { path: '*', element: <p>Page</p> },
  ] }], { initialEntries: [initial] });
  render(<RouterProvider router={router} />);
  return router;
}

describe('mobile detail navigation', () => {
  it('leaves create pages, lists and the design workbench outside the detail shell', () => {
    for (const path of ['/workitems/new', '/agents', '/workitems/1/design', '/sdlcs/generate']) {
      expect(detailScreen(path)).toBeUndefined();
    }
  });

  it('uses the dynamic parent when a run is opened directly, without a duplicate back button', async () => {
    const router = setup('/scheduled-task-runs/1');
    expect(screen.queryByLabelText('Duplicate back')).toBeNull();
    expect(within(screen.getByRole('group')).getByText('Edit')).toBeVisible();
    fireEvent.click(screen.getByRole('button', { name: '定时任务详情' }));
    await waitFor(() => expect(router.state.location.pathname).toBe('/scheduled-tasks/10'));
  });

  it('restores the source query and scroll offset after leaving an inline editor and detail', async () => {
    const router = setup('/workitems?page=3');
    const main = screen.getByRole('main');
    main.scrollTop = 220;
    fireEvent.scroll(main);
    await act(() => router.navigate('/scheduled-task-runs/1'));
    expect(main.scrollTop).toBe(0);
    fireEvent.click(screen.getByText('Edit'));
    expect(await screen.findByRole('textbox')).toBeVisible();
    await act(() => router.navigate(-1));
    expect(screen.queryByRole('textbox')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: '返回' }));
    await waitFor(() => expect(router.state.location.search).toBe('?page=3'));
    expect(main.scrollTop).toBe(220);
  });

  it('does not reopen a discarded editor when moving forward through its history entry', async () => {
    const router = setup('/scheduled-task-runs/1');
    fireEvent.click(screen.getByText('Edit'));
    expect(await screen.findByRole('textbox')).toBeVisible();
    const editorKey = router.state.location.key;
    await act(() => router.navigate(-1));
    expect(screen.queryByRole('textbox')).toBeNull();
    await act(() => router.navigate(1));
    expect(router.state.location.key).toBe(editorKey);
    expect(screen.queryByRole('textbox')).toBeNull();
    expect(screen.getByText('Edit')).toBeVisible();
  });

  it('guards system back and cancel, keeps edits on request and releases on discard', async () => {
    const router = setup('/agents/1');
    await act(() => router.navigate('/agents/1/edit'));
    fireEvent.change(screen.getByRole('textbox'), { target: { value: 'pending' } });
    await act(() => router.navigate(-1));
    fireEvent.click(await screen.findByText('继续编辑'));
    expect(screen.getByRole('textbox')).toHaveValue('pending');
    fireEvent.click(screen.getByRole('button', { name: '取消' }));
    fireEvent.click(await screen.findByText('放弃修改'));
    await waitFor(() => expect(router.state.location.pathname).toBe('/agents/1'));
  });

  it('returns directly to the parent after a successful save on a deep link', async () => {
    const router = setup('/agents/1/edit');
    fireEvent.change(screen.getByRole('textbox'), { target: { value: 'saved' } });
    fireEvent.click(within(screen.getByRole('banner')).getByText('Save'));
    await waitFor(() => expect(router.state.location.pathname).toBe('/agents/1'));
    expect(screen.queryByRole('dialog')).toBeNull();
  });
});
