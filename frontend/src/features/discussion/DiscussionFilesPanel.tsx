import { useEffect, useState } from 'react';
import { Alert, Button, Input, Modal, Popconfirm, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { MarkdownView } from '@/shared/ui/MarkdownView';
import { ApiError } from '@/shared/types/common';
import { discussionApi, type DiscussionFile } from './api';
import { OpenDiscussionAttachment } from './OpenDiscussionAttachment';

interface Props {
  discussionKey: string;
  version: string;
  writable: boolean;
  canAskChief: boolean;
  onReference: (file: DiscussionFile, sync: boolean) => void;
  onSaved: () => Promise<void>;
}

export function DiscussionFilesPanel({ discussionKey, version, writable, canAskChief, onReference, onSaved }: Props) {
  const { t } = useTranslation('discussion', { keyPrefix: 'files' });
  const [files, setFiles] = useState<DiscussionFile[]>();
  const [revision, setRevision] = useState(0);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string>();
  const [notice, setNotice] = useState<'published' | 'saved'>();
  const [draft, setDraft] = useState<{ file: DiscussionFile; content: string; editing: boolean }>();

  useEffect(() => {
    let current = true;
    void discussionApi.files(discussionKey).then(rows => {
      if (current) setFiles(rows);
    }).catch(() => {
      if (current) setError(t('failed'));
    });
    return () => { current = false; };
  }, [discussionKey, version, revision, t]);

  const refresh = () => {
    setError(undefined);
    setRevision(previous => previous + 1);
  };

  const perform = async (operation: () => Promise<void>) => {
    setBusy(true);
    setError(undefined);
    setNotice(undefined);
    try {
      await operation();
    } catch (failure) {
      setError(failure instanceof ApiError ? failure.message : t('failed'));
    } finally {
      setBusy(false);
    }
  };

  const preview = (file: DiscussionFile) => perform(async () => {
    const content = await discussionApi.previewFile(discussionKey, file.id);
    setDraft({ file, content, editing: false });
  });

  const publish = (file: DiscussionFile) => perform(async () => {
    await discussionApi.syncFile(discussionKey, file);
    setNotice('published');
    refresh();
  });

  const save = () => perform(async () => {
    if (!draft) return;
    await discussionApi.editFile(discussionKey, draft.file.id, draft.content);
    setDraft(undefined);
    setNotice('saved');
    refresh();
    await onSaved();
  });

  return (
    <section className="discussion-files" aria-label={t('title')}>
      <div className="discussion-files-head">
        <h2>{t('title')}</h2>
        <Button type="link" size="small" onClick={refresh} disabled={busy}>{t('refresh')}</Button>
      </div>
      {error && !draft && <Alert type="error" showIcon message={error} />}
      {notice && <Alert type="success" showIcon closable onClose={() => setNotice(undefined)} message={t(notice)} />}
      {!files && !error && <Typography.Text type="secondary">{t('loading')}</Typography.Text>}
      {files?.length === 0 && <Typography.Text type="secondary">{t('empty')}</Typography.Text>}
      {files && files.length > 0 && (
        <ul className="discussion-files-list">
          {files.map(file => (
            <li key={file.id}>
              <div className="discussion-file-name">{file.name}</div>
              <div className="discussion-file-actions">
                {file.markdown
                  ? <Button type="link" size="small" disabled={busy} onClick={() => void preview(file)}>{t('preview')}</Button>
                  : <OpenDiscussionAttachment discussionKey={discussionKey} artifactId={file.id} />}
                {writable && file.markdown && (
                  <Button size="small" disabled={busy} onClick={() => onReference(file, false)}>{t('reference')}</Button>
                )}
                {file.synced ? <Tag color="success">{t('synced')}</Tag> : writable && <>
                  <Popconfirm title={t('replace')} okText={t('confirm')} cancelText={t('cancel')}
                    disabled={!file.documentId || busy} onConfirm={() => publish(file)}>
                    <Button size="small" disabled={busy} onClick={() => { if (!file.documentId) void publish(file); }}>
                      {t('sync')}
                    </Button>
                  </Popconfirm>
                  {canAskChief && <Button type="link" size="small" disabled={busy}
                    onClick={() => onReference(file, true)}>{t('chief')}</Button>}
                </>}
              </div>
            </li>
          ))}
        </ul>
      )}
      {draft && <Modal open title={draft.file.name} width={800} onCancel={() => setDraft(undefined)}
        closable={!busy} maskClosable={!busy} keyboard={!busy}
        footer={writable ? <>
          <Button disabled={busy} onClick={() => setDraft({ ...draft, editing: !draft.editing })}>
            {draft.editing ? t('preview') : t('edit')}
          </Button>
          {draft.editing && <Button type="primary" loading={busy} disabled={!draft.content.trim()} onClick={() => void save()}>
            {t('save')}
          </Button>}
        </> : null}>
        {error && <Alert type="error" showIcon message={error} />}
        {draft.editing
          ? <Input.TextArea className="discussion-file-editor" aria-label={draft.file.name} rows={18} disabled={busy}
              value={draft.content} onChange={event => setDraft({ ...draft, content: event.target.value })} />
          : <div className="discussion-file-preview"><MarkdownView content={draft.content} copyCodeBlocks /></div>}
      </Modal>}
    </section>
  );
}
