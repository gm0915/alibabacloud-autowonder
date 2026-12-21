import { useDisplayMode } from '@/shared/layout/DisplayModeProvider';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Button, Drawer, Form, Input, Modal, Popconfirm, Segmented, Spin, Tooltip } from 'antd';
import { Table } from '@/shared/theme/ThemedTable';
import { formatNumber } from '@/shared/i18n/format';
import { useLocalizedValidation } from '@/shared/i18n/useLocalizedValidation';
import { useAccessCommand } from '@/shared/auth/useAccessCommand';
import { workspaceDomainLabel } from '@/shared/auth/access';
import type { WorkspaceDomain } from '@/shared/types/common';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import { EllipsisText } from '@/shared/ui/EllipsisText';
import { NoticeTip } from '@/shared/ui/NoticeTip';
import { StatusTag } from '@/shared/ui/StatusTag';
import { Toolbar } from '@/shared/ui/Toolbar';
import type { WorkspaceRoleRequest, WorkspaceRoleVO } from './api';
import { useDeleteWorkspaceRole, useSaveWorkspaceRole, useWorkspaceRoles } from './hooks';
import { CONFIGURABLE_DOMAINS, ReadOnlyFeatures, type ConfigurableDomain } from './ReadOnlyFeatures';
import { workspaceRoleLabel } from './roles';
import { MobileRoleList } from './MobileRoleList';
import { MobileSettingsBack } from '@/shared/ui/MobileSettingsMenu';
import './WorkspaceRolesPanel.css';
import './MobileRoleList.css';

type RoleMode = 'ALL_WRITE' | 'ALL_READ' | 'CUSTOM';

const CHIP_LIMIT = 3;

function configurableDomains(domains: WorkspaceDomain[]): WorkspaceDomain[] {
  return domains.filter((domain) => CONFIGURABLE_DOMAINS.includes(domain as ConfigurableDomain));
}

function roleModeOf(domains: WorkspaceDomain[]): RoleMode {
  if (domains.length === 0) return 'ALL_WRITE';
  if (domains.length === CONFIGURABLE_DOMAINS.length) return 'ALL_READ';
  return 'CUSTOM';
}

export function WorkspaceRolesPanel({ isAdmin, onBack }: { isAdmin: boolean; onBack?: () => void }) {
  const { isMobile } = useDisplayMode();
  const { t } = useTranslation(['settings','mobile']);
  const [sheet, setSheet] = useState<'info' | 'save' | 'discard' | 'delete'>();
  const { data: roles = [], isLoading, isError, refetch } = useWorkspaceRoles();
  const save = useSaveWorkspaceRole();
  const remove = useDeleteWorkspaceRole();
  const accessCommand = useAccessCommand();
  const [editing, setEditing] = useState<WorkspaceRoleVO | null | undefined>(undefined);
  const [readOnlyDomains, setReadOnlyDomains] = useState<WorkspaceDomain[]>([]);
  const [mode, setMode] = useState<RoleMode>('ALL_WRITE');
  const [form] = Form.useForm<WorkspaceRoleRequest>();
  const open = editing !== undefined;
  const canEdit = (role: WorkspaceRoleVO | null | undefined) => isAdmin && (!role?.builtIn || role.code === 'READ_WRITE');
  const viewOnly = !canEdit(editing);
  const builtInViewOnly = Boolean(editing?.builtIn) && !editing?.administrator && viewOnly;
  useLocalizedValidation(form, open);

  const openEditor = (role: WorkspaceRoleVO | null) => {
    const domains = configurableDomains(role?.readOnlyDomains ?? []);
    setReadOnlyDomains(domains);
    setMode(roleModeOf(domains));
    // The modal reuses this form across editors. Prefill without marking the name as edited.
    const name = role && !role.builtIn ? workspaceRoleLabel(role) : '';
    form.setFields([{ name: 'name', value: name, touched: false, errors: [] }]);
    setEditing(role);
  };
  const handleModeChange = (next: RoleMode) => {
    setMode(next);
    if (next === 'ALL_WRITE') setReadOnlyDomains([]);
    if (next === 'ALL_READ') setReadOnlyDomains([...CONFIGURABLE_DOMAINS]);
  };
  const handleDomainsChange = (next: WorkspaceDomain[]) => {
    setReadOnlyDomains(next);
    setMode(roleModeOf(next));
  };
  const handleSave = async () => {
    if (viewOnly || save.isPending || remove.isPending) return;
    let request: WorkspaceRoleRequest;
    try { request = await form.validateFields(); } catch { return; }
    if (isMobile && editing?.memberCount && sheet !== 'save') {
      setSheet('save');
      return;
    }
    setSheet(undefined);
    await accessCommand('ADMIN', t('saveRole'), async () => {
      try {
        await save.mutateAsync({
          id: editing?.id,
          request: {
            ...request,
            name: editing?.builtIn ? undefined : request.name?.trim(),
            readOnlyDomains,
            version: editing?.version,
          },
        });
        setEditing(undefined);
      } catch { /* The mutation displays the error and preserves the draft. */ }
    });
  };

  const modeLabel = (role: WorkspaceRoleVO) => {
    if (role.administrator) return isMobile ? t('mobileRole.admin') : t('allPermissions');
    const readOnly = configurableDomains(role.readOnlyDomains);
    if (readOnly.length === 0) return t('roleModeAllWrite');
    if (readOnly.length === CONFIGURABLE_DOMAINS.length) return t('roleModeAllRead');
    return isMobile ? t('mobileRole.write', { count: CONFIGURABLE_DOMAINS.length - readOnly.length }) : t('roleModeCustom');
  };
  const totalMembers = roles.reduce((sum, role) => sum + role.memberCount, 0);
  const modeOptions = [
    { label: t('roleModeAllWrite'), value: 'ALL_WRITE' as const },
    { label: t('roleModeAllRead'), value: 'ALL_READ' as const },
    { label: t('roleModeCustom'), value: 'CUSTOM' as const },
  ];
  const footerSummary = `${t('roleCount', { count: roles.length })} · ${t('roleFooterMembers', { count: totalMembers, formatted: formatNumber(totalMembers) })}；${t('rolesFooterHint')}`;
  const roleModalTitle = editing ? `${viewOnly ? t('viewRole') : t('editRole')} · ${workspaceRoleLabel(editing)}` : t('createRole');

  const busy = save.isPending || remove.isPending;
  const selectRole = (role: WorkspaceRoleVO | null) => {
    if (canEdit(role)) void accessCommand('ADMIN', role ? t('editRole') : t('createRole'), () => openEditor(role));
    else if (role) openEditor(role);
  };
  const closeEditor = () => {
    if (busy || sheet) return;
    const initial = configurableDomains(editing?.readOnlyDomains ?? []);
    const changed = initial.length !== readOnlyDomains.length || initial.some(domain => !readOnlyDomains.includes(domain));
    if (isMobile && !viewOnly && (changed || form.isFieldsTouched())) setSheet('discard');
    else setEditing(undefined);
  };
  const confirm = () => {
    if (busy) return;
    if (sheet === 'save') return void handleSave();
    if (sheet === 'discard') setEditing(undefined);
    if (sheet === 'delete' && editing && !editing.builtIn && !editing.memberCount && isAdmin) {
      void accessCommand('ADMIN', t('deleteRole'), async () => {
        try {
          await remove.mutateAsync({ id: editing.id, version: editing.version });
          setEditing(undefined);
        } catch { /* The mutation displays the error. */ }
      });
    }
    setSheet(undefined);
  };
  const isInfo = sheet === 'info';
  const isSave = sheet === 'save';
  const isDelete = sheet === 'delete';
  const mobileTitle = editing ? (viewOnly ? t('viewPermissions') : t('editPermissions')) : t('createRole');
  const summary = !editing?.administrator && <div className="aw-role-summary">
    {t('roleSummary', { readOnly: readOnlyDomains.length, readWrite: CONFIGURABLE_DOMAINS.length - readOnlyDomains.length })}
  </div>;

  return <>
    {isMobile ? <>
      <MobileRoleList roles={roles} isAdmin={isAdmin && !isLoading && !isError} onBack={onBack}
        onInfo={() => setSheet('info')} onOpen={selectRole} summary={modeLabel} />
      {isLoading && <Spin />}
      {isError && <div role="alert">{t('mobileRole.fail')} <Button onClick={() => void refetch()}>{t('retry')}</Button></div>}
    </> : <>
    <Toolbar
      left={<span className="aw-roles-hint">{t('rolesHint')}</span>}
      right={<Button type="primary" icon={<AwStrokeIcon name="plus" />} disabled={!isAdmin}
        onClick={() => accessCommand('ADMIN', t('createRole'), () => openEditor(null))}>{t('createRole')}</Button>}
    />
    <Table<WorkspaceRoleVO>
      rowKey="id" dataSource={roles} loading={isLoading} pagination={false} scroll={{ x: 880 }} tableLayout="fixed"
      columns={[
        {
          title: t('role'),
          align: 'left',
          key: 'name',
          width: '29%',
          render: (_, role) => <div className="aw-role-cell">
            <span className={role.administrator ? 'aw-role-mark is-admin' : role.builtIn ? 'aw-role-mark' : 'aw-role-mark is-custom'}>
              <AwStrokeIcon name={role.administrator ? 'crown' : role.builtIn ? 'shield' : 'team'} size={14} />
            </span>
            <span className="aw-role-text">
              <span className="aw-role-name"><EllipsisText tooltip={workspaceRoleLabel(role)}>{workspaceRoleLabel(role)}</EllipsisText></span>
              <span className="aw-role-source">{role.builtIn ? t('roleSourceBuiltIn') : t('roleSourceCustom')}</span>
            </span>
          </div>,
        },
        {
          title: t('readOnlyDomains'),
          width: '43%',
          key: 'permissions',
          render: (_, role) => {
            const readOnly = configurableDomains(role.readOnlyDomains);
            const custom = readOnly.length > 0 && readOnly.length < CONFIGURABLE_DOMAINS.length;
            const shown = custom ? readOnly.slice(0, CHIP_LIMIT) : [];
            const rest = custom ? readOnly.slice(CHIP_LIMIT) : [];
            return <div className="aw-role-perm-line">
              <StatusTag
                size="sm"
                dot={role.administrator}
                colorKey={role.administrator ? 'green' : readOnly.length === CONFIGURABLE_DOMAINS.length ? 'gray' : 'plain'}
                label={modeLabel(role)}
              />
              {shown.map((domain) => <StatusTag key={domain} size="sm" colorKey="gray" label={workspaceDomainLabel(domain)} />)}
              {rest.length > 0 && <Tooltip title={rest.map(workspaceDomainLabel).join(t('listSeparator'))}>
                <span className="aw-role-chip-more">{t('roleChipMore', { count: rest.length })}</span>
              </Tooltip>}
            </div>;
          },
        },
        {
          title: t('assignedMembers'),
          align: 'center',
          dataIndex: 'memberCount', className: 'aw-mobile-meta',
          width: '12%',
          render: (count: number) => <span className="aw-role-members">{t('roleMemberCount', { count, formatted: formatNumber(count) })}</span>,
        },
        {
          title: t('actions'),
          align: 'center',
          key: 'actions',
          width: '16%',
          render: (_, role) => <div className="aw-role-ops">
            <Button type="link" size="small"
              onClick={() => canEdit(role)
                ? accessCommand('ADMIN', t('editRole'), () => openEditor(role))
                : openEditor(role)}>
              {canEdit(role) ? t('editPermissions') : t('viewPermissions')}
            </Button>
            {!role.builtIn && (role.memberCount > 0
              ? <Tooltip title={t('deleteRoleBlocked', { count: role.memberCount })}>
                <span><Button type="link" size="small" danger disabled>{t('deleteRole')}</Button></span>
              </Tooltip>
              : <Popconfirm title={t('deleteRoleConfirm', { name: workspaceRoleLabel(role) })}
                onConfirm={() => accessCommand('ADMIN', t('deleteRole'), () => remove.mutateAsync({ id: role.id, version: role.version }))}>
                <Button type="link" size="small" danger disabled={!isAdmin} loading={remove.isPending}>{t('deleteRole')}</Button>
              </Popconfirm>)}
          </div>,
        },
      ]}
    />
    <div className="aw-roles-footer">{footerSummary}</div>
    </>}
    <Modal open={open} title={isMobile ? <div className="aw-mobile-role-head">
      <MobileSettingsBack title={mobileTitle} onBack={closeEditor}/>
      {!viewOnly && <button type="button" className="aw-mobile-role-primary" disabled={busy} onClick={handleSave}>{t('save')}</button>}
    </div> : roleModalTitle}
      className="aw-role-modal" rootClassName={isMobile ? 'aw-mobile-role-editor' : undefined} width={720} destroyOnHidden
      closable={isMobile ? false : { 'aria-label': t('close') }} onCancel={closeEditor}
      onOk={handleSave} okText={t('saveRole')} cancelText={t('cancel')} confirmLoading={save.isPending}
      footer={isMobile ? null : viewOnly ? [<Button key="close" onClick={() => setEditing(undefined)}>{t('close')}</Button>] : undefined}>
      <Form form={form} layout="vertical" disabled={viewOnly}>
        <div className="aw-role-form-row">
          {isMobile && editing && (editing.builtIn || viewOnly) ? <strong>{workspaceRoleLabel(editing)}</strong> :
          <Form.Item label={t('roleName')} extra={isMobile ? undefined : t('roleNameHelp')}
            rules={editing?.builtIn ? undefined : [
              { required: true, whitespace: true, message: t('roleNameRequired') },
              { max: 80, message: t('roleNameLength') },
              { validator: async (_, name?: string) => {
                if (isMobile && name && roles.some(role => role.id !== editing?.id && workspaceRoleLabel(role) === name.trim())) {
                  throw new Error(t('mobileRole.duplicate'));
                }
              } },
            ]}
            name={editing?.builtIn ? undefined : 'name'}>
            {editing?.builtIn
              ? <Input value={workspaceRoleLabel(editing)} disabled aria-label={t('roleName')} />
              : <Input maxLength={80} aria-label={t('roleName')} />}
          </Form.Item>}
          {isMobile && <small>{editing ? t('roleFooterMembers', { count: editing.memberCount, formatted: formatNumber(editing.memberCount) }) : t('mobileRole.initial')}</small>}
          {!editing?.administrator && !(isMobile && viewOnly) && <Form.Item className="aw-role-mode-item" label={isMobile ? undefined : t('roleMode')} extra={isMobile ? undefined : t('roleModeHelp')}>
            <Segmented aria-label={t('roleMode')} block={isMobile} options={isMobile ? [modeOptions[1], modeOptions[0], modeOptions[2]] : modeOptions} value={mode} disabled={viewOnly}
              onChange={(value) => handleModeChange(value as RoleMode)} />
          </Form.Item>}
          {isMobile && summary}
        </div>
        {!isMobile && builtInViewOnly && <NoticeTip kind="info" className="aw-role-notice" title={t('readOnlyRoleNotice')} />}
        {editing?.administrator
          ? <NoticeTip kind="info" title={t('allPermissions')} detail={t('adminPermissionHint')} />
          : <ReadOnlyFeatures value={readOnlyDomains} onChange={handleDomainsChange} disabled={viewOnly} />}
      </Form>
      {!isMobile && summary}
      {isMobile && editing && !editing.builtIn && !viewOnly && <div className="aw-mobile-role-delete">
        <Button danger type="text" block disabled={busy || editing.memberCount > 0} onClick={() => setSheet('delete')}>{t('deleteRole')}</Button>
        {editing.memberCount > 0 && <small>{t('deleteRoleBlocked', { count: editing.memberCount })}</small>}
      </div>}
    </Modal>
    {sheet && <Drawer placement="bottom" rootClassName="aw-mobile-role-sheet" height="auto" open
      title={isInfo ? t('mobileRole.info') : isSave ? t('saveRole') : isDelete ? t('deleteRole') : t('mobile:details.discardTitle')}
      closable={{ 'aria-label': t('close') }} onClose={() => setSheet(undefined)}>
      {isInfo ? <><p>{t('rolesHint')}</p><p>{t('rolePermissionHint')}</p></> : <>
        <p>{isSave ? t('mobileRole.confirm', { count: editing?.memberCount ?? 0 }) :
          isDelete && editing ? t('deleteRoleConfirm', { name: workspaceRoleLabel(editing) }) : t('mobile:details.discardHint')}</p>
        <div className="aw-mobile-role-confirm">
          <Button onClick={() => setSheet(undefined)}>{t('cancel')}</Button>
          <Button type="primary" danger={!isSave} disabled={busy} onClick={confirm}>
            {isSave ? t('save') : isDelete ? t('deleteRole') : t('mobile:details.discard')}
          </Button>
        </div>
      </>}
    </Drawer>}
  </>;
}
