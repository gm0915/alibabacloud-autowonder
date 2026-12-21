import { describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import { I18nextProvider } from 'react-i18next';
import { i18n } from '@/shared/i18n';
import { SettingsModal } from './SettingsModal';
import type { AutopilotConfig } from './types';

const baseConfig: AutopilotConfig = {
  tenantId: 10015,
  enabled: true,
  mode: 'LIVE',
  pollIntervalSeconds: 20,
  maxDispatchesPerTick: 3,
  cooldownSeconds: 180,
  circuitBreakerLimit: 3,
  autoPrepareIdleCards: true,
  maxPreparesPerTick: 3,
  monitoredExecutorIds: [10032],
  autoStartNewExecutorIds: [10032],
  scope: { mode: 'ALL', workitemIds: [], tags: [], workTypes: [], maxPriority: null, titleKeywords: [] },
  operatorUserId: 9001,
  updatedBy: 9001,
  lastTickAt: null,
  lastTickSummary: null,
};

function renderSettings(config = baseConfig, onSave = vi.fn(), onCancel = vi.fn(), saving = false) {
  render(
    <I18nextProvider i18n={i18n}>
      <SettingsModal open config={config} saving={saving} onCancel={onCancel} onSave={onSave} />
    </I18nextProvider>,
  );
  return { onSave, onCancel };
}

describe('SettingsModal', () => {
  it('edits every threshold and saves the patch', () => {
    const { onSave } = renderSettings();
    const inputs = screen.getAllByRole('spinbutton');
    expect(inputs).toHaveLength(5);
    fireEvent.change(inputs[0], { target: { value: '45' } });
    fireEvent.change(inputs[1], { target: { value: '8' } });
    fireEvent.change(inputs[2], { target: { value: '300' } });
    fireEvent.change(inputs[3], { target: { value: '5' } });
    fireEvent.change(inputs[4], { target: { value: '6' } });

    fireEvent.click(screen.getByRole('button', { name: '保存参数' }));

    expect(onSave).toHaveBeenCalledWith({
      pollIntervalSeconds: 45,
      maxDispatchesPerTick: 8,
      cooldownSeconds: 300,
      circuitBreakerLimit: 5,
      autoPrepareIdleCards: true,
      maxPreparesPerTick: 6,
    });
  });

  it('falls back to defaults on cleared inputs and hides max prepares when auto prepare is off', () => {
    const { onSave } = renderSettings();
    const inputs = screen.getAllByRole('spinbutton');
    fireEvent.change(inputs[0], { target: { value: '' } });
    fireEvent.change(inputs[1], { target: { value: '' } });
    fireEvent.change(inputs[2], { target: { value: '' } });
    fireEvent.change(inputs[3], { target: { value: '' } });
    fireEvent.change(inputs[4], { target: { value: '' } });

    const toggle = screen.getByRole('switch');
    fireEvent.click(toggle);
    expect(screen.getAllByRole('spinbutton')).toHaveLength(4);
    fireEvent.click(toggle);
    expect(screen.getAllByRole('spinbutton')).toHaveLength(5);

    fireEvent.click(screen.getByRole('button', { name: '保存参数' }));
    expect(onSave).toHaveBeenCalledWith({
      pollIntervalSeconds: 20,
      maxDispatchesPerTick: 3,
      cooldownSeconds: 180,
      circuitBreakerLimit: 3,
      autoPrepareIdleCards: true,
      maxPreparesPerTick: 3,
    });
  });

  it('closes through the modal cancel affordance', () => {
    const { onCancel } = renderSettings();
    const close = screen.queryByRole('button', { name: 'Close' });
    expect(close).not.toBeNull();
    fireEvent.click(close!);
    expect(onCancel).toHaveBeenCalled();
  });
});
