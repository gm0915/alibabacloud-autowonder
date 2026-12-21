import { describe, it, expect, vi } from 'vitest';
import { apiClient } from '@/shared/api/client';
import { createRuntimeBinding, fetchQcaModels, isValidQcaEndpoint, qcaProviderLabel, listRuntimes, requestRuntimeOperation } from './api';
import { i18n } from '@/shared/i18n';
describe('runtime API', () => {
  it.each(['international', 'china', 'custom'] as const)('fetches the independent environment catalog with body-only credentials for %s', async providerRegion => {
    const environments = [{ id: 'env-live', name: 'Live environment' }];
    const post = vi.spyOn(apiClient, 'post').mockResolvedValue({ data: { environments } });
    const controller = new AbortController();
    try {
      const api = await import('./api');
      expect(api).toHaveProperty('fetchQcaEnvironments');
      await expect(api.fetchQcaEnvironments('9', 'synthetic-env-pat', { providerRegion, providerEndpoint: 'https://qca.example.com' }, controller.signal)).resolves.toEqual({ environments });
      expect(post).toHaveBeenCalledWith('/api/runtime-instances/9/qca-environments', {
        providerPat: 'synthetic-env-pat', providerRegion, ...(providerRegion === 'custom' ? { providerEndpoint: 'https://qca.example.com' } : {}),
      }, { signal: controller.signal });
    } finally { vi.restoreAllMocks(); }
  });
  it('sends an optional selected environment only at the binding root and omits empty choices', async () => {
    const post = vi.spyOn(apiClient, 'post').mockResolvedValue({ data: { executorId: '50' } });
    const executor = { name: 'Cloud', clientKind: 'QODER_CLOUD_AGENT', model: 'auto' };
    try {
      const options = { providerRegion: 'china' as const, providerEnvironmentId: 'env-live', providerTunnelId: 'tnl-intranet', providerVaultIds: ['vault-bootstrap'] };
      await createRuntimeBinding('9', 'selected', 2, executor, 'synthetic-env-pat', options);
      expect(post).toHaveBeenLastCalledWith('/api/runtime-instances/9/bindings', { requestId: 'selected', agentId: 2, executor, providerPat: 'synthetic-env-pat', providerRegion: 'china', providerEnvironmentId: 'env-live', providerTunnelId: 'tnl-intranet' });
      await createRuntimeBinding('9', 'default', 2, executor, 'synthetic-env-pat', { providerRegion: 'china', providerEnvironmentId: '', providerTunnelId: '' });
      expect(post.mock.calls.at(-1)?.[1]).not.toHaveProperty('providerEnvironmentId');
      expect(post.mock.calls.at(-1)?.[1]).not.toHaveProperty('providerTunnelId');
      expect(post.mock.calls.at(-1)?.[1]).not.toHaveProperty('providerVaultIds');
    } finally { vi.restoreAllMocks(); }
  });
  it.each(['zh-CN', 'en-US'])('sanitizes environment catalog failures in %s', async locale => {
    const raw = Object.assign(new Error('echo synthetic-env-pat'), { config: { data: 'synthetic-env-pat' } });
    vi.spyOn(apiClient, 'post').mockRejectedValue(raw);
    try {
      await i18n.changeLanguage(locale);
      const api = await import('./api');
      expect(api).toHaveProperty('fetchQcaEnvironments');
      const error = await api.fetchQcaEnvironments('9', 'synthetic-env-pat', { providerRegion: 'international' }).catch(e => e);
      expect(error.message).toBe(locale === 'zh-CN' ? 'QCA 环境列表获取失败，可留空使用默认环境，或检查 PAT 和服务配置后重试。' : 'Could not fetch QCA environments. Leave the selection empty to use the default, or check the PAT and service configuration and retry.');
      expect(error).not.toBe(raw);
      expect(error.cause).toBeUndefined();
      expect(error.config).toBeUndefined();
      expect(error.stack).not.toContain('synthetic-env-pat');
    } finally { vi.restoreAllMocks(); await i18n.changeLanguage('zh-CN'); }
  });
  it.each(['international', 'china', 'custom'] as const)('posts the QCA catalog credential only in the body for %s and unwraps models', async providerRegion => {
    const models = [{ id: 'enabled-dynamic-id', name: 'Enabled model' }];
    const post = vi.spyOn(apiClient, 'post').mockResolvedValue({ data: { models } });
    const controller = new AbortController();
    try {
      await expect(fetchQcaModels('9', 'test-catalog-api-pat', { providerRegion, providerEndpoint: 'https://qca.example.com/prefix' }, controller.signal)).resolves.toEqual({ models });
      expect(post).toHaveBeenCalledWith('/api/runtime-instances/9/qca-models', {
        providerPat: 'test-catalog-api-pat', providerRegion, ...(providerRegion === 'custom' ? { providerEndpoint: 'https://qca.example.com/prefix' } : {}),
      }, { signal: controller.signal });
    } finally { vi.restoreAllMocks(); }
  });
  it.each(['zh-CN', 'en-US'])('discards raw catalog errors and exposes only the generic localized %s error', async locale => {
    const raw = Object.assign(new Error('echo test-catalog-error-pat'), { config: { data: 'test-catalog-error-pat' }, data: { providerPat: 'test-catalog-error-pat' } });
    vi.spyOn(apiClient, 'post').mockRejectedValue(raw);
    try {
      await i18n.changeLanguage(locale);
      const error = await fetchQcaModels('9', 'test-catalog-error-pat', { providerRegion: 'international' }).catch(e => e);
      expect(error).toBeInstanceOf(Error);
      expect(error).not.toBe(raw);
      expect(error.message).toBe(locale === 'zh-CN' ? 'QCA 模型列表获取失败，请检查 PAT 和服务配置后重试。' : 'Could not fetch QCA models. Check the PAT and service configuration, then retry.');
      expect(error.cause).toBeUndefined();
      expect(error.config).toBeUndefined();
      expect(error.data).toBeUndefined();
      expect(error.stack).not.toContain('test-catalog-error-pat');
      expect(JSON.stringify(error)).not.toContain('test-catalog-error-pat');
    } finally { vi.restoreAllMocks(); await i18n.changeLanguage('zh-CN'); }
  });
  it.each(['http://qca.example.com', 'https://user@qca.example.com', 'https://qca.example.com?x=1', 'https://qca.example.com#fragment',
    'https://127.0.0.1', 'https://169.254.169.254', 'https://100.100.100.200', 'https://[::1]', 'https://[::]', 'https://[fe80::1]',
    'https://[::ffff:127.0.0.1]', 'https://[fd00:ec2::254]', 'https://qca.example.com:65536', 'https://qca.example.com/a/../b'])('validates unsafe custom host %s client-side', endpoint => {
    expect(isValidQcaEndpoint(endpoint)).toBe(false);
  });
  it.each(['https://qca.example.com', 'https://qca.example.com/prefix', 'https://qca.example.com/prefix/api/v1/cloud', 'https://qca.example.com:8443'])('accepts HTTPS custom endpoint %s', endpoint => {
    expect(isValidQcaEndpoint(endpoint)).toBe(true);
  });
  it('translates actual region labels and preserves a user-defined custom host in both locales', async () => {
    try {
      await i18n.changeLanguage('en-US');
      expect(qcaProviderLabel('international')).toBe('Qoder Cloud Agent (international)');
      expect(qcaProviderLabel('china')).toBe('Qoder Cloud Agent (China)');
      expect(qcaProviderLabel('custom', 'qca.example.com')).toBe('Qoder Cloud Agent (custom: qca.example.com)');
      await i18n.changeLanguage('zh-CN');
      expect(qcaProviderLabel('china')).toBe('Qoder Cloud Agent（国内版）');
      expect(qcaProviderLabel('custom', 'qca.example.com')).toBe('Qoder Cloud Agent（自定义：qca.example.com）');
    } finally { await i18n.changeLanguage('zh-CN'); }
  });
  it('adds only an optional top-level providerPat to the binding API and returns the server detail', async () => {
    const post = vi.spyOn(apiClient, 'post').mockResolvedValue({ data: { executorId: '50' } });
    const executor = { name: 'Cloud worker', clientKind: 'QODER_CLOUD_AGENT', model: 'auto', memoryMode: 'platform', maxConcurrentDispatches: 5 };
    try {
      await expect(createRuntimeBinding('9', 'cloud-request', 2, executor, 'test-api-pat')).resolves.toEqual({ executorId: '50' });
      expect(post).toHaveBeenLastCalledWith('/api/runtime-instances/9/bindings', { requestId: 'cloud-request', agentId: 2, executor, providerPat: 'test-api-pat' });
      await createRuntimeBinding('9', 'local-request', 2, { ...executor, clientKind: 'QODER_CLI' });
      expect(post).toHaveBeenLastCalledWith('/api/runtime-instances/9/bindings', { requestId: 'local-request', agentId: 2, executor: { ...executor, clientKind: 'QODER_CLI' } });
    } finally { vi.restoreAllMocks(); }
  });
  it('sends the region and custom endpoint outside the local executor DTO', async () => {
    const post = vi.spyOn(apiClient, 'post').mockResolvedValue({ data: { executorId: '50' } });
    const executor = { name: 'Cloud worker', clientKind: 'QODER_CLOUD_AGENT', model: 'auto' };
    try {
      await createRuntimeBinding('9', 'custom-request', 2, executor, 'test-api-pat', { providerRegion: 'custom', providerEndpoint: 'https://qca.example.com/prefix' });
      expect(post).toHaveBeenLastCalledWith('/api/runtime-instances/9/bindings', {
        requestId: 'custom-request', agentId: 2, executor, providerPat: 'test-api-pat', providerRegion: 'custom', providerEndpoint: 'https://qca.example.com/prefix',
      });
    } finally { vi.restoreAllMocks(); }
  });
  it('replaces credential-bearing API errors without retaining their message, data or cause', async () => {
    const source = Object.assign(new Error('echo test-error-pat'), { data: { providerPat: 'test-error-pat' } });
    vi.spyOn(apiClient, 'post').mockRejectedValue(source);
    try {
      const error = await createRuntimeBinding('9', 'cloud-request', 2, { name: 'Worker', clientKind: 'QODER_CLOUD_AGENT' }, 'test-error-pat').catch(e => e);
      expect(error.message).toBe(i18n.t('runtime:execution.cloudCreateError'));
      expect(error).not.toBe(source);
      expect(error.cause).toBeUndefined();
      expect(JSON.stringify(error)).not.toContain('test-error-pat');
    } finally { vi.restoreAllMocks(); }
  });
  it('uses a bounded cursor and preserves an operation retry identity', async () => {
    const get = vi.spyOn(apiClient, 'get').mockResolvedValueOnce({ data: [] });
    await listRuntimes('92');
    expect(get).toHaveBeenCalledWith('/api/runtime-instances', { params: { afterId: '92' } });
    const post = vi.spyOn(apiClient, 'post').mockResolvedValue({ data: {} });
    const body = { requestId: 'retry-1', operationType: 'STOP' as const };
    await requestRuntimeOperation('91', body);
    await requestRuntimeOperation('91', body);
    expect(post.mock.calls[0]).toEqual(post.mock.calls[1]);
    vi.restoreAllMocks();
  });
});
