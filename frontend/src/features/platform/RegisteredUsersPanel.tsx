import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Select } from '@/shared/ui/AdaptiveSelect';
import { Button, Descriptions, Drawer, Input, Space, Typography } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { useQuery } from '@tanstack/react-query';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import { EllipsisText } from '@/shared/ui/EllipsisText';
import { NoticeTip } from '@/shared/ui/NoticeTip';
import { Table } from '@/shared/theme/ThemedTable';
import { useLocale } from '@/shared/i18n/LocaleProvider';
import {
  getRegisteredUsers,
  registeredUserListQueryKey,
  type RegisteredUser,
  type RegisteredUserListParams,
  type UserAdminStatusFilter,
  type UserAdminTypeFilter,
  type UserAdminPermissionFilter,
} from './userAdminApi';

const { Text } = Typography;

const PAGE_SIZE = 20;

/**
 * 平台自助注册用户视图：只读列表 + 详情抽屉，不提供编辑、删除或审核操作。
 * 数据来自独立的注册用户端点，与「全部用户」视图互不复用查询键。
 */
export function RegisteredUsersPanel() {
  const { t } = useTranslation('userManagement');
  const { locale } = useLocale();
  const [searchInput, setSearchInput] = useState('');
  const [keyword, setKeyword] = useState('');
  const [statusFilter, setStatusFilter] = useState<UserAdminStatusFilter>('ALL');
  const [page, setPage] = useState(1);
  const [typeFilter,setTypeFilter]=useState<UserAdminTypeFilter>('ALL');
  const [permissionFilter,setPermissionFilter]=useState<UserAdminPermissionFilter>('ALL');
  const [detail, setDetail] = useState<RegisteredUser | null>(null);

  const params: RegisteredUserListParams = {
    keyword,
    status: statusFilter,
    ...(typeFilter!=='ALL'?{type:typeFilter}:{}),
    ...(permissionFilter!=='ALL'?{canCreateWorkspace:permissionFilter==='ALLOWED'}:{}),
    page,
    size: PAGE_SIZE,
  };

  const listQuery = useQuery({
    queryKey: registeredUserListQueryKey(params),
    queryFn: () => getRegisteredUsers(params),
    placeholderData: (prev) => prev,
    retry: false,
  });

  const data = listQuery.data;
  const rows = data?.list ?? [];

  const renderManagedSources = (sources?: string[] | null) => {
    if (sources == null) return <Text type="secondary">{t('valueMissing')}</Text>;
    if (sources.length === 0) return <Text type="secondary">{t('managedSourcesEmpty')}</Text>;
    return (
      <span style={{ whiteSpace: 'normal', wordBreak: 'break-word' }}>
        {sources.join(t('managedSourcesSeparator'))}
      </span>
    );
  };

  const renderNickname = (value: string | null) => (
    <EllipsisText tooltip={value ?? undefined}>
      {value || <Text type="secondary">{t('valueMissing')}</Text>}
    </EllipsisText>
  );

  const columns: ColumnsType<RegisteredUser> = [
    {
      title: t('colUsername'),
      dataIndex: 'username',
      width: 160,
      render: (value: string) => <EllipsisText tooltip={value || undefined}>{value || t('valueEmpty')}</EllipsisText>,
    },
    {
      title: t('colNickname'),
      dataIndex: 'nickname',
      width: 160,
      render: renderNickname,
    },
    {
      title: t('colManagedSources'),
      align: 'center',
      key: 'managedSources',
      render: (_, record) => renderManagedSources(record.managedSources),
    },
    {
      title: t('colActions'),
      align: 'center',
      key: 'actions',
      width: 100,
      render: (_, record) => (
        <Button type="link" size="small" aria-label={t('detail')} onClick={() => setDetail(record)}>
          {t('detail')}
        </Button>
      ),
    },
  ];

  if (listQuery.isError) {
    return (
      <NoticeTip
        kind="error"
        title={t('registeredLoadFailed')}
        detail={listQuery.error instanceof Error ? listQuery.error.message : t('retryLater')}
        action={
          <Button size="small" onClick={() => listQuery.refetch()} loading={listQuery.isFetching}>
            {t('retry')}
          </Button>
        }
      />
    );
  }

  const detailItems = detail
    ? [
        { key: 'username', label: t('colUsername'), children: detail.username || t('valueEmpty') },
        { key: 'nickname', label: t('colNickname'), children: detail.nickname || t('valueMissing') },
        { key:'email',label:t('colEmail'),children:detail.email??t('valueMissing') },
        { key:'status',label:t('colStatus'),children:detail.status == null ? t('valueMissing') : t(({NORMAL:'statusNormal',PENDING_REVIEW:'statusPendingReview',DELETED:'statusDeleted',DEACTIVATED:'statusDeactivated'} as const)[detail.status] ?? 'valueMissing') },
        {
          key: 'creationOrigin',
          label: t('fieldCreationOrigin'),
          children: detail.creationOrigin === 'SELF_REGISTRATION'
            ? t('creationOriginSelfRegistration')
            : detail.creationOrigin,
        },
        { key: 'managedSources', label: t('colManagedSources'), children: renderManagedSources(detail.managedSources) },
      ]
    : [];

  return (
    <div style={{ display: 'grid', gridTemplateColumns: 'minmax(0, 1fr)', gap: 16 }}>
      <Space wrap className="aw-platform-filter-row">
        <Input.Search
          className="aw-list-search"
          enterKeyHint="search"
          aria-label={t('search')}
          placeholder={t('registeredSearchPlaceholder')}
          style={{ width: 320 }}
          allowClear
          value={searchInput}
          onChange={(event) => setSearchInput(event.target.value)}
          onSearch={(value) => {
            setKeyword(value.trim());
            setPage(1);
          }}
        />
        <Select<UserAdminStatusFilter>
          aria-label={t('statusFilter')}
          value={statusFilter}
          style={{ width: locale === 'zh-CN' ? 104 : 146 }}
          onChange={(value) => {
            setStatusFilter(value);
            setPage(1);
          }}
          options={[
            { value: 'ALL', label: t('statusAll') },
            { value: 'NORMAL', label: t('statusNormal') },
            { value: 'PENDING_REVIEW', label: t('statusPendingReview') },
            { value: 'DELETED', label: t('statusDeleted') },
            { value: 'DEACTIVATED', label: t('statusDeactivated') },
          ]}
        />
        <Select<UserAdminTypeFilter> aria-label={t('typeFilter')} value={typeFilter} style={{width:150}} onChange={value=>{setTypeFilter(value);setPage(1);}} options={[{value:'ALL',label:t('typeAll')},{value:'ADMIN',label:t('typeAdmin')},{value:'USER',label:t('typeUser')}]}/>
        <Select<UserAdminPermissionFilter> aria-label={t('permissionFilter')} value={permissionFilter} style={{width:150}} onChange={value=>{setPermissionFilter(value);setPage(1);}} options={[{value:'ALL',label:t('permissionAll')},{value:'ALLOWED',label:t('permissionAllowed')},{value:'BLOCKED',label:t('permissionBlocked')}]}/>
        <Button
          icon={<AwStrokeIcon name="refresh" />}
          onClick={() => {
            setSearchInput('');
            setKeyword('');
            setStatusFilter('ALL');
            setTypeFilter('ALL');setPermissionFilter('ALL');
            setPage(1);
          }}
        >
          {t('resetFilters')}
        </Button>
      </Space>

      <Table<RegisteredUser>
        rowKey="id"
        columns={columns}
        dataSource={rows}
        loading={listQuery.isLoading}
        pagination={{
          current: page,
          pageSize: PAGE_SIZE,
          total: data?.total ?? 0,
          showSizeChanger: false,
          showTotal: (total) => t('filteredTotal', { total }),
          onChange: setPage,
        }}
        locale={{ emptyText: t('registeredEmpty') }}
      />

      <Drawer
        title={t('registeredDetailTitle')}
        closable={{ 'aria-label': t('close') }}
        width="min(520px, 94vw)"
        open={detail !== null}
        onClose={() => setDetail(null)}
      >
        {detail ? <Descriptions column={1} size="small" bordered items={detailItems} /> : null}
      </Drawer>
    </div>
  );
}
