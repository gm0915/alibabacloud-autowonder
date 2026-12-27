import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { MobileWorkitemScopes } from './MobileWorkitemControls';

const OPTIONS = [
  { value: 'ALL' as const, label: '全部' },
  { value: 'PENDING' as const, label: '待我决策' },
  { value: 'CREATED' as const, label: '我创建的' },
  { value: 'ASSIGNED' as const, label: '指派给我' },
  { value: 'WATCHED' as const, label: '我关注的' },
];

describe('MobileWorkitemScopes', () => {
  it('closes the scope drawer from its close control without changing the scope', async () => {
    const onChange = vi.fn();
    render(<MobileWorkitemScopes scope="ALL" options={OPTIONS} onChange={onChange} />);

    fireEvent.click(screen.getByRole('button', { name: /更多/ }));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByRole('button', { name: '我关注的' })).toBeVisible();

    fireEvent.click(within(dialog).getByRole('button', { name: /close|关闭/i }));

    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(onChange).not.toHaveBeenCalled();
  });
});
