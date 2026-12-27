import { i18n } from '@/shared/i18n';
import { useLocalizedValidation } from '@/shared/i18n/useLocalizedValidation';
import { useTranslation } from 'react-i18next';
import { useEffect, useRef, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Alert, Button, Modal, Form, DatePicker, message } from 'antd';
import type { Dayjs } from 'dayjs';
import { ApiError } from '@/shared/types/common';
import { useAssignWorkitem } from '../hooks';
import { useAccessCommand } from '@/shared/auth/useAccessCommand';
import { MobileDeliverySheet } from './MobileDeliverySheet';
import { DeliveryTargetFields } from './DeliveryTargetFields';
import { configureWorkitemDelivery } from '../api';
import { ExecutionApprovalUnavailable, executeWithApproval, executionApprovalPath, executionApprovalReason, readExecutionApproval, showExecutionApprovalRequired } from '../executionApproval';
import type { Workitem } from '@/shared/types/workitem';
import {
  readClarificationPrefill,
  clearClarificationPrefill,
} from '../clarification/prefill';
import './StartDeliveryModal.css';

interface StartDeliveryModalProps {
  open: boolean;
  workitemId: number | string;
  mobile?: boolean;
  /** True only after an actual delivery has started, rather than configuration alone. */
  hasSdlc?: boolean;
  onClose: () => void;
  onReviewApproval?: (path: string) => void;
  currentWorkitem?: Pick<Workitem, 'assigneeType' | 'assigneeRef' | 'assigneeDisplayName' | 'assigneeName' | 'sdlcId' | 'sdlcName'>;
}

interface DeliveryTargetValues {
  agentId: number;
  sdlcId?: number;
  squadId?: number;
}

function createRestartToken(): string {
  const webCrypto = globalThis.crypto;
  if (typeof webCrypto?.randomUUID === 'function') {
    return webCrypto.randomUUID();
  }
  return `restart-${Date.now().toString(36)}-${Math.random().toString(36).slice(2)}`;
}

export function StartDeliveryModal({ open, workitemId, hasSdlc, mobile, onClose, onReviewApproval, currentWorkitem }: StartDeliveryModalProps) {
  const { t } = useTranslation('workitem');
  const [form] = Form.useForm();
  useLocalizedValidation(form, open && !mobile);
  const assignMut = useAssignWorkitem();
  const accessCommand = useAccessCommand();
  const queryClient = useQueryClient();
  const [checking, setChecking] = useState(false);
  const [prepared, setPrepared] = useState<Workitem | null>(null);
  const [editingTarget, setEditingTarget] = useState(false);
  const submitting = useRef(false);
  const approval = useQuery({
    queryKey: ['execution-approval', String(workitemId)],
    queryFn: () => readExecutionApproval(workitemId),
    enabled: open,
    refetchInterval: open ? 5000 : false,
    refetchOnWindowFocus: 'always',
    retry: false,
  });
  const approvalEnabled = approval.data?.executionPreflight?.enabled === true;
  const savedTarget = prepared ?? currentWorkitem;
  const useSavedTarget = approvalEnabled && !editingTarget && savedTarget?.assigneeType === 'AGENT'
    && savedTarget.assigneeRef != null && savedTarget.sdlcId != null;
  const readyToStart = useSavedTarget && approval.data?.executionPreflight?.allowed === true;
  // One token per modal session: duplicate submits and network retries of this
  // reassignment converge onto one restart round server-side; reopening the modal
  // and reassigning again is an explicit new round.
  const restartTokenRef = useRef(createRestartToken());
  useEffect(() => {
    if (open) {
      restartTokenRef.current = createRestartToken();
      setPrepared(null);
      setEditingTarget(false);
    }
  }, [open]);

  // Prefill from the most recent AI clarification selection when opening the
  // modal for a fresh (non-reassign) delivery.
  useEffect(() => {
    if (!open || mobile || hasSdlc) return;
    const prefill = readClarificationPrefill(workitemId);
    if (!prefill) return;
    form.setFieldsValue({ squadId: prefill.squadId, agentId: prefill.agentId });
  }, [open, mobile, hasSdlc, workitemId, form]);

  const submitDelivery = async (
    values: DeliveryTargetValues,
    scheduledStartAt: string | undefined,
    mobileSubmit: boolean,
  ): Promise<string | undefined> => {
    if (submitting.current || assignMut.isPending) return;
    submitting.current = true;
    try {
      return await accessCommand('READ_WRITE', hasSdlc ? t('start.reassignCommand') : t('start.deliveryCommand'), async () => {
        // Preserve the action the user chose even when the policy changes while the
        // request is in flight. Saving or reviewing must never start a delivery.
        const targetMatchesSaved = useSavedTarget
          && (!mobileSubmit || savedTarget?.assigneeRef === values.agentId);
        const requestedExecution = !approvalEnabled || (targetMatchesSaved && readyToStart);
        setChecking(true);
        try {
          const freshApproval = async () => {
            const overview = await readExecutionApproval(workitemId);
            queryClient.setQueryData(['execution-approval', String(workitemId)], overview);
            return overview;
          };
          const saveConfiguration = async () => {
            const configured = await configureWorkitemDelivery(workitemId, {
              agentId: values.agentId, ...(values.sdlcId != null ? { sdlcId: values.sdlcId } : {}),
              ...(values.squadId != null ? { squadId: values.squadId } : {}),
            });
            setPrepared(configured);
            setEditingTarget(false);
            queryClient.setQueryData(['workitem', workitemId], configured);
            queryClient.invalidateQueries({ queryKey: ['workitems'] });
          };
          const preparing = approvalEnabled && !targetMatchesSaved;
          if (preparing) await saveConfiguration();
          let overview = await freshApproval();
          if (!requestedExecution || preparing || (overview.executionPreflight!.enabled && (!readyToStart || !overview.executionPreflight!.allowed))) {
            if (!preparing && !targetMatchesSaved) {
              await saveConfiguration();
              overview = await freshApproval();
            }
            if (overview.executionPreflight!.allowed) {
              message.info(t('executionApproval.savedReady'));
              return;
            }
            message.info(t('executionApproval.savedForReview', { reason: executionApprovalReason(overview.executionPreflight!.reason) }));
            const path = await executionApprovalPath(workitemId, overview.executionPreflight!.discussionKey);
            if (onReviewApproval) onReviewApproval(path);
            else window.location.assign(path);
            form.resetFields();
            onClose();
            return;
          }
          await executeWithApproval(workitemId, overview, () => assignMut.mutateAsync({
            id: workitemId,
            assigneeRef: values.agentId,
            squadId: values.squadId,
            ...(values.sdlcId != null ? { sdlcId: values.sdlcId } : {}),
            scheduledStartAt,
            restartToken: restartTokenRef.current,
          }));
          // The restart itself is asynchronous (stop old executions, then start the
          // new round); its live progress shows in the delivery recovery panel.
          if (overview.executionPreflight!.enabled) {
            message.success(t(scheduledStartAt ? 'executionApproval.scheduled' : 'executionApproval.started'));
          } else if (hasSdlc) {
            message.success(i18n.t(scheduledStartAt ? 'workitem:start.reassignedScheduled' : 'workitem:start.reassigned'));
          } else {
            message.success(i18n.t('workitem:start.started'));
          }
          queryClient.invalidateQueries({ queryKey: ['workitem-recovery', String(workitemId)] });
          if (!hasSdlc) {
            clearClarificationPrefill(workitemId);
          }
          if (!mobileSubmit) form.resetFields();
          onClose();
        } catch (err) {
          const failure = err instanceof ApiError || err instanceof ExecutionApprovalUnavailable
            ? err.message
            : i18n.t('workitem:start.failed');
          const approvalRequired = showExecutionApprovalRequired(err);
          if (!approvalRequired && !mobileSubmit) message.error(failure);
          queryClient.invalidateQueries({ queryKey: ['execution-approval', String(workitemId)] });
          return mobileSubmit && !approvalRequired ? failure : undefined;
        } finally {
          setChecking(false);
        }
      }, 'WORKITEM');
    } finally {
      submitting.current = false;
    }
  };

  if (mobile) {
    return open ? (
      <MobileDeliverySheet key={workitemId} workitemId={workitemId} reassign={!!hasSdlc}
        busy={assignMut.isPending || checking}
        onSubmit={(squadId, agentId, scheduledStartAt) => submitDelivery({ squadId, agentId }, scheduledStartAt, true)}
        onClose={onClose} />
    ) : null;
  }

  const handleOk = async () => {
    const values: DeliveryTargetValues & { scheduledStartAt?: Dayjs } | null = useSavedTarget ? {
      agentId: savedTarget!.assigneeRef!, sdlcId: savedTarget!.sdlcId!, squadId: undefined,
      scheduledStartAt: form.getFieldValue('scheduledStartAt') as Dayjs | undefined,
    } : await form.validateFields().catch(() => null);
    if (!values) return;
    const scheduledStartAt = values.scheduledStartAt
      ? (values.scheduledStartAt as Dayjs).toISOString()
      : undefined;
    await submitDelivery(values, scheduledStartAt, false);
  };

  return (
    <Modal
      className="aw-start-delivery-modal"
      width={640}
      title={hasSdlc ? t('start.reassign') : t('start.title')}
      open={open}
      onOk={handleOk}
      onCancel={() => {
        form.resetFields();
        onClose();
      }}
      confirmLoading={assignMut.isPending || checking}
      okText={approvalEnabled ? readyToStart ? t('executionApproval.approvedStart') : useSavedTarget ? t('executionApproval.review') : t('executionApproval.saveAndReview') : hasSdlc ? t('start.reassign') : t('start.title')}
      cancelText={t('schedule.cancelEdit')}
      destroyOnHidden
    >
      <div className="aw-start-delivery-content">
        {approval.isPending ? <Alert type="info" showIcon message={t('executionApproval.loading')} /> : null}
        {approval.isError ? <Alert type="error" showIcon message={t('executionApproval.unavailable')} /> : null}
        {approvalEnabled ? <Alert type="info" showIcon message={t('executionApproval.prepareHint')}
          description={!approval.data?.executionPreflight?.allowed ? executionApprovalReason(approval.data?.executionPreflight?.reason) : undefined} /> : null}
        {useSavedTarget ? <Alert className="aw-start-delivery-saved-target" type={readyToStart ? 'success' : 'info'} showIcon message={t('executionApproval.savedTarget', {
          agent: savedTarget!.assigneeDisplayName || savedTarget!.assigneeName || '—',
          sdlc: savedTarget!.sdlcName || '—',
        })} description={<Button onClick={() => setEditingTarget(true)}>{t('executionApproval.editTarget')}</Button>} /> : null}
        <Form form={form} layout="vertical" disabled={checking} onValuesChange={(changed) => {
          if ('agentId' in changed || 'squadId' in changed) setPrepared(null);
        }}>
          {!useSavedTarget ? <DeliveryTargetFields form={form} required /> : null}
          {!approvalEnabled || readyToStart ? <Form.Item name="scheduledStartAt" label={t('start.scheduledTime')}>
            <DatePicker
              showTime
              style={{ width: '100%' }}
              placeholder={t('start.timePlaceholder')}
              disabledDate={(current) => !!current && current.isBefore(new Date(), 'minute')}
            />
          </Form.Item> : null}
        </Form>
      </div>
    </Modal>
  );
}
