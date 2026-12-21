import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { describe, expect, it } from 'vitest';
import { MobileSettingsSections, SettingsRootBack } from './MobileSettingsSections';

function Path() {
  return <output data-testid="path">{useLocation().pathname}</output>;
}

describe('mobile settings back navigation', () => {
  it('renders SettingsRootBack and navigates to settings from its back button', async () => {
    const user = userEvent.setup();
    render(
      <MemoryRouter initialEntries={['/settings/backups']}>
        <SettingsRootBack title="Backups" />
        <Path />
      </MemoryRouter>,
    );

    expect(screen.getByRole('heading', { name: 'Backups' })).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: '返回' }));
    expect(screen.getByTestId('path').textContent).toBe('/settings');
  });

  it('returns to settings from the MobileSettingsMenu back button', async () => {
    const user = userEvent.setup();
    render(
      <MemoryRouter initialEntries={['/settings/members']}>
        <MobileSettingsSections
          title="Members"
          items={[
            { key: 'members', label: 'Members', icon: 'team', description: 'People', children: <div>members</div> },
          ]}
        />
        <Path />
      </MemoryRouter>,
    );

    expect(screen.getByRole('heading', { name: 'Members' })).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: '返回' }));
    expect(screen.getByTestId('path').textContent).toBe('/settings');
  });
});
