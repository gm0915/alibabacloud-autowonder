import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Select, Typography } from 'antd';
const products = [
  {
    id: 'entra',
    protocols: ['OIDC', 'SAML2'],
    url: 'https://learn.microsoft.com/en-us/entra/identity/enterprise-apps/add-application-portal-setup-sso',
  },
  {
    id: 'adfs',
    protocols: ['SAML2'],
    url: 'https://learn.microsoft.com/en-us/windows-server/identity/ad-fs/troubleshooting/ad-fs-tshoot-endpoints',
  },
  {
    id: 'keycloak',
    protocols: ['OIDC', 'SAML2'],
    url: 'https://www.keycloak.org/docs/latest/server_admin/',
  },
  {
    id: 'okta',
    protocols: ['OIDC', 'SAML2'],
    url: 'https://help.okta.com/oie/en-us/Content/Topics/Apps/Apps_Overview_of_Managing_Apps_and_SSO.htm',
  },
  {
    id: 'google',
    protocols: ['SAML2'],
    url: 'https://knowledge.workspace.google.com/admin/apps/set-up-your-own-custom-saml-app',
  },
  {
    id: 'auth0',
    protocols: ['OIDC'],
    url: 'https://auth0.com/docs/get-started/applications',
  },
  {
    id: 'onelogin',
    protocols: ['SAML2'],
    url: 'https://developers.onelogin.com/saml',
  },
  {
    id: 'ping',
    protocols: ['SAML2'],
    url: 'https://docs.pingidentity.com/pingfederate/',
  },
  {
    id: 'authing',
    protocols: ['OIDC'],
    url: 'https://docs.authing.cn/v2/guides/federation/oidc.html',
  },
  {
    id: 'idaas',
    protocols: ['SAML2'],
    url: 'https://help.aliyun.com/zh/idaas/',
  },
] as const;
export function NamedIdentityGuide({ protocol }: { protocol: string }) {
  const { t } = useTranslation('identity');
  const [selected, setSelected] = useState<string | undefined>();
  const available = products.filter((product) =>
    (product.protocols as readonly string[]).includes(protocol),
  );
  const product = available.find((item) => item.id === selected);
  return (
    <div style={{ marginTop: 20 }}>
      <Select
        aria-label={t('named.product')}
        placeholder={t('named.product')}
        allowClear
        style={{ width: 280, maxWidth: '100%' }}
        value={product?.id}
        onChange={setSelected}
        options={available.map((item) => ({
          value: item.id,
          label: t(`named.names.${item.id}`),
        }))}
      />
      {product && (
        <>
          <Typography.Paragraph style={{ marginTop: 12 }}>
            {t(`named.guides.${product.id}`)}
          </Typography.Paragraph>
          <a href={product.url} target="_blank" rel="noreferrer">
            {t('guide.official')}
          </a>
        </>
      )}
    </div>
  );
}
