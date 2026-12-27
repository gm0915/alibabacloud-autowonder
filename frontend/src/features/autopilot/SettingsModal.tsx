import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Form, InputNumber, Modal, Switch } from 'antd';
import type { AutopilotConfig, UpdateAutopilotConfigRequest } from './types';

interface SettingsModalProps {
  open: boolean;
  config: AutopilotConfig;
  saving: boolean;
  onCancel: () => void;
  onSave: (patch: UpdateAutopilotConfigRequest) => void;
}

export function SettingsModal({ open, config, saving, onCancel, onSave }: SettingsModalProps) {
  const { t } = useTranslation('autopilot');
  const [pollIntervalSeconds, setPollIntervalSeconds] = useState(config.pollIntervalSeconds);
  const [maxDispatchesPerTick, setMaxDispatchesPerTick] = useState(config.maxDispatchesPerTick);
  const [cooldownSeconds, setCooldownSeconds] = useState(config.cooldownSeconds);
  const [circuitBreakerLimit, setCircuitBreakerLimit] = useState(config.circuitBreakerLimit);
  const [autoPrepareIdleCards, setAutoPrepareIdleCards] = useState(config.autoPrepareIdleCards);
  const [maxPreparesPerTick, setMaxPreparesPerTick] = useState(config.maxPreparesPerTick);

  useEffect(() => {
    if (!open) return;
    setPollIntervalSeconds(config.pollIntervalSeconds);
    setMaxDispatchesPerTick(config.maxDispatchesPerTick);
    setCooldownSeconds(config.cooldownSeconds);
    setCircuitBreakerLimit(config.circuitBreakerLimit);
    setAutoPrepareIdleCards(config.autoPrepareIdleCards);
    setMaxPreparesPerTick(config.maxPreparesPerTick);
  }, [open, config]);

  return (
    <Modal
      open={open}
      title={t('settingsModal.title')}
      onCancel={onCancel}
      onOk={() =>
        onSave({
          pollIntervalSeconds,
          maxDispatchesPerTick,
          cooldownSeconds,
          circuitBreakerLimit,
          autoPrepareIdleCards,
          maxPreparesPerTick,
        })
      }
      okText={t('settingsModal.save')}
      confirmLoading={saving}
      destroyOnClose
    >
      <Form layout="vertical">
        <Form.Item label={t('settingsModal.pollInterval')}>
          <InputNumber
            min={10}
            max={300}
            value={pollIntervalSeconds}
            onChange={(v) => setPollIntervalSeconds(typeof v === 'number' ? v : 20)}
            style={{ width: '100%' }}
          />
        </Form.Item>
        <Form.Item label={t('settingsModal.maxDispatches')}>
          <InputNumber
            min={1}
            max={20}
            value={maxDispatchesPerTick}
            onChange={(v) => setMaxDispatchesPerTick(typeof v === 'number' ? v : 3)}
            style={{ width: '100%' }}
          />
        </Form.Item>
        <Form.Item label={t('settingsModal.cooldown')}>
          <InputNumber
            min={30}
            max={3600}
            value={cooldownSeconds}
            onChange={(v) => setCooldownSeconds(typeof v === 'number' ? v : 180)}
            style={{ width: '100%' }}
          />
        </Form.Item>
        <Form.Item label={t('settingsModal.circuitBreaker')}>
          <InputNumber
            min={1}
            max={20}
            value={circuitBreakerLimit}
            onChange={(v) => setCircuitBreakerLimit(typeof v === 'number' ? v : 3)}
            style={{ width: '100%' }}
          />
        </Form.Item>
        <Form.Item label={t('settingsModal.autoPrepare')}>
          <Switch checked={autoPrepareIdleCards} onChange={setAutoPrepareIdleCards} />
        </Form.Item>
        {autoPrepareIdleCards && (
          <Form.Item label={t('settingsModal.maxPrepares')}>
            <InputNumber
              min={0}
              max={10}
              value={maxPreparesPerTick}
              onChange={(v) => setMaxPreparesPerTick(typeof v === 'number' ? v : 3)}
              style={{ width: '100%' }}
            />
          </Form.Item>
        )}
      </Form>
    </Modal>
  );
}
