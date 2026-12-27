import { useEffect, useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Alert, Button, DatePicker, Form, Modal, Radio, Typography, message } from 'antd';
import type { Dayjs } from 'dayjs';
import dayjs from 'dayjs';
import { useCreateWorkitem, useAssignWorkitem } from '@/features/workitem/hooks';
import { configureWorkitemDelivery, uploadRequirementDocuments, type CreateWorkitemParams } from '@/features/workitem/api';
import { PartialDocumentUploadError, documentUploadFailureReason, uploadDocumentsInBatches } from '@/shared/lib/documentUpload';
import { useLocalizedValidation } from '@/shared/i18n/useLocalizedValidation';
import { useAccessCommand } from '@/shared/auth/useAccessCommand';
import { useWorkitemDuplicateCheck } from '@/features/workitem/useWorkitemDuplicateCheck';
import { DuplicateWorkitemsModal } from '@/features/workitem/components/DuplicateWorkitemsModal';
import { DeliveryTargetFields } from '@/features/workitem/components/DeliveryTargetFields';
import {
  WORKITEM_CREATE_INITIAL_VALUES,
  WorkitemCreateFields,
} from '@/features/workitem/components/WorkitemCreateFields';
import { i18n } from '@/shared/i18n';
import { useAuthStore } from '@/shared/auth/store';
import { executionApprovalPath, executionApprovalReason, readExecutionApproval, readWorkspaceApprovalPolicy } from '@/features/workitem/executionApproval';
import './NewWorkitemModal.css';

type StartMode = 'later' | 'now' | 'scheduled';

interface NewWorkitemModalProps {
  open: boolean;
  onClose: () => void;
  onReviewApproval?: (path: string) => void;
}

export function NewWorkitemModal({ open, onClose, onReviewApproval }: NewWorkitemModalProps) {
  const { t } = useTranslation('workbench');
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [form] = Form.useForm();
  useLocalizedValidation(form, open);
  const createMut = useCreateWorkitem();
  const assignMut = useAssignWorkitem();
  const accessCommand = useAccessCommand();
  const titleValue = Form.useWatch<string>('title', form) ?? '';
  const duplicateCheck = useWorkitemDuplicateCheck({ title: titleValue });
  const agentId = Form.useWatch<number | undefined>('agentId', form);
  const workspaceId = useAuthStore((state) => state.currentWorkspace?.id);
  const approvalPolicy = useQuery({
    queryKey: ['execution-approval-policy', workspaceId],
    queryFn: readWorkspaceApprovalPolicy,
    enabled: open && agentId != null,
    retry: false,
    refetchInterval: open && agentId != null ? 5000 : false,
    refetchOnWindowFocus: 'always',
  });
  const approvalEnabled = approvalPolicy.data != null;
  const [startMode, setStartMode] = useState<StartMode>('now');
  const [attachments, setAttachments] = useState<File[]>([]);
  const [submitting, setSubmitting] = useState(false);
  const submitLock = useRef(false);

  // 取消数字员工选择后清除不再有效的启动安排，避免提交残留参数。
  useEffect(() => {
    if (agentId == null) {
      setStartMode('now');
      form.setFieldValue('scheduledStartAt', undefined);
    }
  }, [agentId, form]);

  const submitLabel = !agentId
    ? t('create.submitCreate')
    : approvalEnabled
      ? t('create.submitReview')
      : startMode === 'scheduled'
      ? t('create.submitSchedule')
      : startMode === 'now'
        ? t('create.submitStart')
        : t('create.submitCreate');

  const showScheduledStart = agentId != null && !approvalEnabled && startMode === 'scheduled';

  const handleSubmit = async () => {
    const values = await form.validateFields().catch(() => null);
    if (!values) return;
    // A preparation click cannot become execution if the policy is disabled
    // between rendering this button and the fresh read below.
    const preparationIntent = approvalEnabled;
    duplicateCheck.markSubmitted();
    accessCommand('READ_WRITE', i18n.t('workitem:actions.create'), async () => {
      if (submitLock.current) return;
      submitLock.current = true;
      setSubmitting(true);
      const hasAttachments = attachments.length > 0;
      const scheduledStartAt = startMode === 'scheduled' && values.scheduledStartAt
        ? (values.scheduledStartAt as Dayjs).toISOString()
        : undefined;
      let created: { id: number } | undefined;
      const leaveCreated = (path?: string, review = false) => {
        form.resetFields();
        setStartMode('now');
        setAttachments([]);
        submitLock.current = false;
        setSubmitting(false);
        queryClient.invalidateQueries({ queryKey: ['workbench'] });
        onClose();
        if (path && review && onReviewApproval) onReviewApproval(path);
        else navigate(path ?? `/workitems/${created!.id}`);
      };
      try {
        let prepareOnly = false;
        if (values.agentId != null) {
          const policy = await readWorkspaceApprovalPolicy();
          queryClient.setQueryData(['execution-approval-policy', workspaceId], policy);
          prepareOnly = preparationIntent || policy !== null;
        }
        const params: CreateWorkitemParams = {
          workType: values.workType,
          title: values.title,
          contentMd: values.contentMd,
          priority: values.priority,
        };
        // Controlled creation stays assigned to the creator. Upload every file
        // before saving the configuration that the discussion will approve.
        if (values.agentId != null && !prepareOnly && !hasAttachments) {
          params.assigneeType = 'AGENT';
          params.assigneeRef = values.agentId;
          if (values.squadId != null) params.squadId = values.squadId;
          if (scheduledStartAt) params.scheduledStartAt = scheduledStartAt;
        }
        created = await createMut.mutateAsync(params);
        if (hasAttachments) {
          const workitemId = created.id;
          await uploadDocumentsInBatches(attachments, (batch) => uploadRequirementDocuments(workitemId, batch));
        }
        if (prepareOnly) {
          await configureWorkitemDelivery(created.id, {
            agentId: values.agentId,
            ...(values.squadId != null ? { squadId: values.squadId } : {}),
          });
          const overview = await readExecutionApproval(created.id);
          const needsReview = overview.executionPreflight!.enabled && !overview.executionPreflight!.allowed;
          const reason = needsReview ? executionApprovalReason(overview.executionPreflight!.reason) : '';
          const notice = scheduledStartAt ? t('create.preparedSchedule', { id: created.id, reason })
            : needsReview ? t('create.prepared', { id: created.id, reason }) : t('create.preparedReady', { id: created.id });
          if (needsReview) {
            message.info(notice);
            const path = await executionApprovalPath(created.id, overview.executionPreflight!.discussionKey);
            leaveCreated(path, true);
          } else {
            message.info(notice);
            leaveCreated();
          }
          return;
        }
        if (hasAttachments && values.agentId != null) {
          await assignMut.mutateAsync({
            id: created.id, assigneeType: 'AGENT', assigneeRef: values.agentId,
            squadId: values.squadId ?? undefined, scheduledStartAt,
          });
        }
        message.success(values.agentId ? t(scheduledStartAt ? 'create.successScheduled' : 'create.successStarted') : t('create.success'));
        leaveCreated();
      } catch (error) {
        const reason = error instanceof Error ? error.message : t('create.preparationFailed');
        if (created) {
          message.error(error instanceof PartialDocumentUploadError
            ? t('create.attachmentsPartialUploadFailed', {
                id: created.id,
                uploaded: error.uploaded.length,
                batch: error.failedBatchIndex,
                total: error.totalBatches,
                reason: documentUploadFailureReason(error.cause),
              })
            : t('create.partialFailure', { id: created.id, reason }));
          leaveCreated();
          return;
        }
        message.error(reason);
        submitLock.current = false;
        setSubmitting(false);
        duplicateCheck.resetSubmission();
      }
    });
  };

  const defaultTab = (
    <Form form={form} layout="vertical" initialValues={WORKITEM_CREATE_INITIAL_VALUES}>
      <WorkitemCreateFields
        variant="modal"
        titleHandlers={duplicateCheck.titleHandlers}
        attachments={attachments}
        onAttachmentsChange={setAttachments}
      />
      <div className="aw-create-divider" />
      <DeliveryTargetFields form={form} required={false} />
      {agentId != null && approvalPolicy.isPending ? <Alert type="info" showIcon message={i18n.t('workitem:executionApproval.loading')} /> : null}
      {agentId != null && approvalPolicy.isError ? <Alert type="error" showIcon message={i18n.t('workitem:executionApproval.unavailable')} /> : null}
      {agentId != null && approvalEnabled ? <Alert type="info" showIcon message={t('create.approvalHint')} /> : null}
      {agentId != null && !approvalEnabled ? (
        <Form.Item label={t('create.delivery.mode')}>
          <Radio.Group value={startMode} onChange={(event) => setStartMode(event.target.value as StartMode)}>
            <Radio.Button value="now">{t('create.delivery.now')}</Radio.Button>
            <Radio.Button value="scheduled">{t('create.delivery.scheduled')}</Radio.Button>
          </Radio.Group>
          <Typography.Text type="secondary" className="aw-workbench-timezone">
            {t('create.delivery.timezone')}
          </Typography.Text>
        </Form.Item>
      ) : null}
      {showScheduledStart ? (
        <Form.Item
          name="scheduledStartAt"
          label={i18n.t('workitem:start.scheduledTime')}
          rules={[
            { required: true, message: t('create.delivery.timeRequired') },
            {
              validator: (_rule, value: Dayjs | undefined) => (
                !value || value.isAfter(dayjs())
                  ? Promise.resolve()
                  : Promise.reject(new Error(t('create.delivery.timeRequired')))
              ),
            },
          ]}
        >
          <DatePicker
            showTime
            style={{ width: '100%' }}
            placeholder={i18n.t('workitem:start.timePlaceholder')}
            disabledDate={(current) => !!current && current.isBefore(new Date(), 'minute')}
          />
        </Form.Item>
      ) : null}
      <DuplicateWorkitemsModal
        open={duplicateCheck.modal.open}
        matches={duplicateCheck.modal.matches}
        truncated={duplicateCheck.modal.truncated}
        partial={duplicateCheck.modal.partial}
        onDismiss={duplicateCheck.dismiss}
      />
    </Form>
  );

  return (
    <Modal
      title={t('create.title')}
      open={open}
      onCancel={onClose}
      className="aw-create-modal"
      footer={(
        <div className="aw-create-modal-foot">
          <Button type="primary" loading={createMut.isPending || submitting} onClick={() => { void handleSubmit(); }}>
            {submitLabel}
          </Button>
          <Button onClick={onClose}>{i18n.t('workitem:create.cancel')}</Button>
        </div>
      )}
      width={640}
      destroyOnHidden={false}
    >
      {defaultTab}
    </Modal>
  );
}
