import { useEffect } from 'react';
import { Alert, Button, Card, Form, Input, Modal, Select, Space, message } from 'antd';
import { useTranslation } from 'react-i18next';
import { i18n } from '@/shared/i18n';
import { useDisplayMode } from '@/shared/layout/DisplayModeProvider';
import { useAuthStore } from '@/shared/auth/store';
import { useAccessCommand } from '@/shared/auth/useAccessCommand';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import { useInsightsWorkHours, useUpdateWorkHours } from '../hooks';

const WORK_HOURS_TIME = /^([01]\d|2[0-3]):[0-5]\d$/;
const WORK_TIMEZONES = [
  'Asia/Shanghai',
  'Asia/Tokyo',
  'Asia/Singapore',
  'UTC',
  'Europe/London',
  'America/New_York',
  'America/Los_Angeles',
] as const;
const WORK_TIMEZONE_OPTIONS = WORK_TIMEZONES.map(value => ({ value, label: value }));
const DEFAULT_START = '09:00';
const DEFAULT_END = '18:00';
const DEFAULT_TIMEZONE = 'Asia/Shanghai';

interface WorkHoursFormValues {
  workStart: string;
  workEnd: string;
  timezone: string;
}

export function WorkHoursSettingsModal({ open, onClose }: { open: boolean; onClose: () => void }) {
  const { isMobile } = useDisplayMode();
  const { t } = useTranslation('settings');
  const [form] = Form.useForm<WorkHoursFormValues>();
  const isAdmin = useAuthStore((state) => state.accessLevel === 'ADMIN');
  const runAccessCommand = useAccessCommand();
  const summaryQuery = useInsightsWorkHours();
  const summary = summaryQuery.data;
  const workStart = summary?.workStart ?? DEFAULT_START;
  const workEnd = summary?.workEnd ?? DEFAULT_END;
  const timezone = summary?.timezone ?? DEFAULT_TIMEZONE;
  const timezoneOptions = WORK_TIMEZONE_OPTIONS.some(option => option.value === timezone)
    ? WORK_TIMEZONE_OPTIONS
    : [...WORK_TIMEZONE_OPTIONS, { value: timezone, label: timezone }];
  const saveMut = useUpdateWorkHours();

  useEffect(() => {
    if (open) {
      form.setFieldsValue({ workStart, workEnd, timezone });
    }
  }, [form, open, workStart, workEnd, timezone]);

  const handleSave = async () => {
    let values: WorkHoursFormValues;
    try {
      values = await form.validateFields();
    } catch {
      return;
    }
    if (values.workStart === workStart && values.workEnd === workEnd && values.timezone === timezone) {
      message.info(i18n.t('settings:workHoursUnchanged'));
      return;
    }
    runAccessCommand('ADMIN', t('saveWorkHours'), () => {
      Modal.confirm({
        title: i18n.t('settings:workHoursConfirmTitle'),
        content: (
          <div>
            <p>{i18n.t('settings:workHoursConfirmContent')}</p>
            <p>
              {i18n.t('settings:workHoursConfirmDiff', {
                oldStart: workStart,
                oldEnd: workEnd,
                oldTimezone: timezone,
                newStart: values.workStart,
                newEnd: values.workEnd,
                newTimezone: values.timezone,
              })}
            </p>
          </div>
        ),
        okText: i18n.t('settings:saveWorkHours'),
        cancelText: i18n.t('settings:cancel'),
        onOk: async () => {
          try {
            await saveMut.mutateAsync({
              workStart: values.workStart,
              workEnd: values.workEnd,
              timezone: values.timezone === timezone ? undefined : values.timezone,
            });
            message.success(i18n.t('settings:workHoursSaved'));
            onClose();
          } catch {
            message.error(i18n.t('settings:workHoursSaveFailed'));
          }
        },
      });
    });
  };

  return (
    <Modal
      open={open}
      onCancel={onClose}
      title={t('workHoursModalTitle')}
      width={isMobile ? '100%' : 560}
      centered={!isMobile}
      className={`work-hours-modal${isMobile ? ' is-mobile' : ''}`}
      footer={(
        <div className="work-hours-modal-footer">
          <Button
            type="link"
            className="work-hours-modal-reset"
            disabled={!isAdmin || saveMut.isPending}
            onClick={() => form.setFieldsValue({ workStart: DEFAULT_START, workEnd: DEFAULT_END, timezone: DEFAULT_TIMEZONE })}
          >
            {t('resetWorkHours')}
          </Button>
          <Space>
            <Button disabled={saveMut.isPending} onClick={onClose}>{t('cancel')}</Button>
            <Button
              type="primary"
              icon={<AwStrokeIcon name="check" />}
              disabled={!isAdmin}
              loading={saveMut.isPending}
              onClick={() => { void handleSave(); }}
            >
              {t('saveWorkHours')}
            </Button>
          </Space>
        </div>
      )}
    >
      <div className="work-hours-modal-body">
        <div className="work-hours-modal-effective">
          <span>{t('workHoursEffective')}</span>
          <strong>{t('workHoursRange', { start: workStart, end: workEnd })}</strong>
          <span>{t('workHoursTimezone', { timezone })}</span>
          {!isAdmin && <span className="work-hours-modal-readonly">{t('workHoursReadOnly')}</span>}
        </div>
        <p className="work-hours-modal-note">{t('workHoursCalendarNote')}</p>
        <Form form={form} layout="vertical">
          <div className="work-hours-modal-grid">
            <Form.Item
              label={t('workHoursStart')}
              name="workStart"
              extra={t('workHoursFormatHint')}
              rules={[
                { required: true, message: t('workHoursRequired') },
                { pattern: WORK_HOURS_TIME, message: t('workHoursFormatInvalid') },
              ]}
            >
              <Input
                aria-label={t('workHoursStart')}
                placeholder={t('workHoursStartPlaceholder')}
                disabled={!isAdmin || saveMut.isPending}
              />
            </Form.Item>
            <Form.Item
              label={t('workHoursEnd')}
              name="workEnd"
              rules={[
                { required: true, message: t('workHoursRequired') },
                { pattern: WORK_HOURS_TIME, message: t('workHoursFormatInvalid') },
                {
                  validator: (_, value) => {
                    const start = form.getFieldValue('workStart');
                    if (!value || !start || !WORK_HOURS_TIME.test(value) || !WORK_HOURS_TIME.test(start)) {
                      return Promise.resolve();
                    }
                    return value <= start
                      ? Promise.reject(new Error(t('workHoursRangeInvalid')))
                      : Promise.resolve();
                  },
                },
              ]}
            >
              <Input
                aria-label={t('workHoursEnd')}
                placeholder={t('workHoursEndPlaceholder')}
                disabled={!isAdmin || saveMut.isPending}
              />
            </Form.Item>
          </div>
          <Form.Item
            label={t('workHoursTimezoneLabel')}
            name="timezone"
            extra={t('workHoursTimezoneHint')}
            rules={[{ required: true, message: t('workHoursRequired') }]}
          >
            <Select
              aria-label={t('workHoursTimezoneLabel')}
              options={timezoneOptions}
              disabled={!isAdmin || saveMut.isPending}
            />
          </Form.Item>
        </Form>
        <Alert type="warning" showIcon message={t('workHoursRecalcWarning')} />
        <Card type="inner" size="small" title={t('workHoursCaliberTitle')}>
          <Space direction="vertical" size="small">
            <span>{t('workHoursCaliberNote', { timezone })}</span>
            <span>{t('workHoursOffHours', { start: workEnd, end: workStart })}</span>
          </Space>
        </Card>
        <Card type="inner" size="small" title={t('workHoursPermissionTitle')}>
          <span>{t('workHoursPermissionNote')}</span>
        </Card>
      </div>
    </Modal>
  );
}
