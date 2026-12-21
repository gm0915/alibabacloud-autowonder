import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { describe, expect, it } from 'vitest';
import { MobileSettingsSections } from './MobileSettingsSections';

function Location() {
  return <output>{useLocation().search}</output>;
}

describe('mobile settings navigation', () => {
  it('opens a single section and returns to its directory without losing its parent query', async () => {
    const user = userEvent.setup();
    render(<MemoryRouter initialEntries={['/settings?section=system']}>
      <MobileSettingsSections title="System" items={[
        { key: 'AI', label: 'AI', icon: 'spark', description: 'Models', children: <input aria-label="model" /> },
        { key: 'SYSTEM', label: 'Defaults', icon: 'gear', description: 'Configuration', children: <input aria-label="bucket" /> },
      ]} />
      <Location />
    </MemoryRouter>);
    expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
    await user.click(screen.getByText('Models'));
    expect(screen.getByRole('textbox', { name: 'model' })).toBeVisible();
    expect(screen.queryByRole('textbox', { name: 'bucket' })).not.toBeInTheDocument();
    expect(screen.getByRole('status')).toHaveTextContent('?section=system&tab=AI');
    await user.click(screen.getByRole('button'));
    expect(screen.getByRole('status')).toHaveTextContent('?section=system');
    expect(screen.getByText('Defaults')).toBeVisible();
  });
});
