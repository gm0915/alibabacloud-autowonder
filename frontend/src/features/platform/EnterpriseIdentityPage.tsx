import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { Link, useSearchParams } from 'react-router-dom';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Alert, Button, Spin } from 'antd';
import { ArrowLeftOutlined } from '@ant-design/icons';
import { WorkspacePageHeader } from '@/app/WorkspacePageHeader';
import { PlatformShell } from '@/shared/ui/PlatformShell';
import { PageError } from '@/shared/ui/PageError';
import { BRANDING_ADMIN_QUERY_KEY, getAdminBranding } from './brandingApi';
import {
  DIRECTORY_SOURCES_QUERY_KEY,
  FEDERATION_CONNECTIONS_QUERY_KEY,
  FEDERATION_IDPS_QUERY_KEY,
  fetchDirectorySources,
  fetchFederationConnections,
  fetchFederationIdps,
} from './ssoApi';
import { EnterpriseIdentityWizard, type IdentityWizardRequest } from './EnterpriseIdentityWizard';
import './brandingConfig.css';

export function EnterpriseIdentityPage() {
  const { t } = useTranslation('platform');
  const [params] = useSearchParams();
  const queryClient = useQueryClient();
  const brandingQuery = useQuery({ queryKey: BRANDING_ADMIN_QUERY_KEY, queryFn: getAdminBranding, retry: false });
  const canManage = brandingQuery.data?.canManage === true;
  const idpsQuery = useQuery({ queryKey: FEDERATION_IDPS_QUERY_KEY, queryFn: fetchFederationIdps, enabled: canManage, retry: false });
  const connectionsQuery = useQuery({ queryKey: FEDERATION_CONNECTIONS_QUERY_KEY, queryFn: fetchFederationConnections, enabled: canManage, retry: false });
  const directoriesQuery = useQuery({ queryKey: DIRECTORY_SOURCES_QUERY_KEY, queryFn: fetchDirectorySources, enabled: canManage, retry: false });
  const kind = params.get('kind');
  const id = Number(params.get('id'));
  const verified = Number(params.get('verified'));
  const idpParam = params.get('idpId');
  const initialIdpId = idpParam === null ? undefined : Number(idpParam);
  const editing = kind != null || params.has('id');
  const request = useMemo<IdentityWizardRequest | undefined>(() => (
    kind === 'login' || kind === 'directory'
      ? { sequence: 1, action: kind, id }
      : undefined
  ), [kind, id]);
  const valid = (!editing || ((kind === 'login' || kind === 'directory') && Number.isSafeInteger(id) && id > 0))
    && (!params.has('verified') || (Number.isSafeInteger(verified) && verified > 0))
    && (idpParam === null || (
      !editing && !params.has('verified') && params.getAll('idpId').length === 1
      && /^\d+$/.test(idpParam) && initialIdpId != null
      && Number.isSafeInteger(initialIdpId) && initialIdpId > 0
    ));
  const back = (
    <Link className="aw-platform-back" to="/workspaces/branding?tab=enterprise-sso">
      <ArrowLeftOutlined aria-hidden="true" />{t('ssoBackToEnterprise')}
    </Link>
  );
  const markManagementListsStale = () => {
    for (const queryKey of [FEDERATION_IDPS_QUERY_KEY, FEDERATION_CONNECTIONS_QUERY_KEY, DIRECTORY_SOURCES_QUERY_KEY]) {
      void queryClient.invalidateQueries({ queryKey, refetchType: 'none' });
    }
  };
  const readback = async () => {
    markManagementListsStale();
    const [idps, connections, directories] = await Promise.all([
      fetchFederationIdps(), fetchFederationConnections(), fetchDirectorySources(),
    ]);
    queryClient.setQueryData(FEDERATION_IDPS_QUERY_KEY, idps);
    queryClient.setQueryData(FEDERATION_CONNECTIONS_QUERY_KEY, connections);
    queryClient.setQueryData(DIRECTORY_SOURCES_QUERY_KEY, directories);
  };
  const failed = brandingQuery.isError || (canManage && (idpsQuery.isError || connectionsQuery.isError || directoriesQuery.isError));
  const loading = brandingQuery.isLoading || (canManage && (idpsQuery.isLoading || connectionsQuery.isLoading || directoriesQuery.isLoading));
  const exists = !editing || (kind === 'login'
    ? connectionsQuery.data?.some((item) => item.id === id)
    : directoriesQuery.data?.some((item) => item.id === id));
  const verifiedExists = !verified || connectionsQuery.data?.some((item) => item.id === verified);
  const idpExists = initialIdpId == null || idpsQuery.data?.some((item) => item.id === initialIdpId);

  return (
    <PlatformShell topbar={<WorkspacePageHeader />}>
      {failed ? <Alert type="error" showIcon message={t('ssoLoadFailed')} action={(
        <Button onClick={() => {
          if (brandingQuery.isError) void brandingQuery.refetch();
          else if (canManage) void Promise.all([idpsQuery.refetch(), connectionsQuery.refetch(), directoriesQuery.refetch()]);
        }}>{t('ssoRetry')}</Button>
      )} /> : loading ? <Spin /> : !canManage ? <><PageError status="403" />{back}</>
        : !valid || !exists || !verifiedExists || !idpExists ? <><PageError status="404" />{back}</>
          : <EnterpriseIdentityWizard
            key={params.toString()}
            standalone
            request={request}
            initialIdpId={initialIdpId}
            headerExtra={back}
            verificationReturnId={verified}
            idps={idpsQuery.data ?? []}
            connections={connectionsQuery.data ?? []}
            directories={directoriesQuery.data ?? []}
            branding={brandingQuery.data}
            onIdpWriteAttempt={markManagementListsStale}
            onSaved={readback}
          />}
    </PlatformShell>
  );
}
