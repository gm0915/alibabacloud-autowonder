import { useState } from 'react';
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import type { WorkspaceDomain } from '@/shared/types/common';
import { ReadOnlyFeatures } from './ReadOnlyFeatures';

vi.mock('@/shared/layout/DisplayModeProvider', () => ({ useDisplayMode: () => ({ isMobile: true }) }));

function Editor({ initial = [] as WorkspaceDomain[] }: { initial?: WorkspaceDomain[] }) {
  const [value, setValue] = useState(initial);
  return (
    <>
      <ReadOnlyFeatures value={value} onChange={setValue} id="permissions" />
      <output data-testid="value">{JSON.stringify(value)}</output>
    </>
  );
}

describe('ReadOnlyFeatures mobile', () => {
  it('applies bulk read-only and bulk read-write to the active mobile group', async () => {
    const user = userEvent.setup();
    render(<Editor />);

    await user.click(screen.getByRole('button', { name: '全组只读' }));
    expect(screen.getByTestId('value')).toHaveTextContent(
      '["WORKITEM","PRD","SCHEDULEDTASK","DISPATCH","ARTIFACT","CLARIFICATION","CONVERSATION","DEBUGLOG"]',
    );

    await user.click(screen.getByRole('button', { name: '全组读写' }));
    expect(screen.getByTestId('value')).toHaveTextContent('[]');
  });

  it('updates one domain permission from the mobile segmented control', async () => {
    const user = userEvent.setup();
    render(<Editor />);
    const permission = screen.getByRole('radiogroup', { name: '工单权限' });

    await user.click(within(permission).getByText('只读', { selector: '.ant-segmented-item-label' }));
    expect(screen.getByTestId('value')).toHaveTextContent('["WORKITEM"]');

    await user.click(within(permission).getByText('读写', { selector: '.ant-segmented-item-label' }));
    expect(screen.getByTestId('value')).toHaveTextContent('[]');
  });
});
