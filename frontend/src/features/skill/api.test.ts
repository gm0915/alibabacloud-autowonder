import { afterEach, describe, expect, it, vi } from 'vitest';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import {
  createSkillFromPackage, downloadSkillPackage, listAllSkills, listSkillReferences, updateSkillDisplay,
  updateSkillPackage, type Skill,
} from './api';
import { apiClient } from '@/shared/api/client';

function pageSkill(id: number): Skill {
  return {
    id,
    name: `能力 ${id}`,
    type: 'SKILL',
    installSpec: 'built-in',
    description: '',
    version: 1,
    gmtCreate: '2026-07-01',
  };
}

describe('listAllSkills', () => {
  it('fetches every page until the backend total is covered', async () => {
    const requestedPages: number[] = [];
    server.use(
      http.get('/api/skills', ({ request }) => {
        const page = Number(new URL(request.url).searchParams.get('page') ?? '1');
        const size = Number(new URL(request.url).searchParams.get('size') ?? '0');
        requestedPages.push(page);
        const count = Math.max(0, Math.min(size, 250 - (page - 1) * size));
        const list = Array.from({ length: count }, (_, i) => pageSkill((page - 1) * size + i + 1));
        return HttpResponse.json({
          success: true, code: '0', message: '', traceId: null,
          data: { list, total: 250, pageNum: page, pageSize: size },
        });
      }),
    );

    const all = await listAllSkills();

    expect(requestedPages).toEqual([1, 2, 3]);
    expect(all).toHaveLength(250);
    expect(all[0].id).toBe(1);
    expect(all[249].id).toBe(250);
  });

  it('includes skills beyond 50 pages without silently truncating groups', async () => {
    const requestedPages: number[] = [];
    server.use(
      http.get('/api/skills', ({ request }) => {
        const page = Number(new URL(request.url).searchParams.get('page') ?? '1');
        requestedPages.push(page);
        const list = Array.from({ length: 100 }, (_, i) => pageSkill((page - 1) * 100 + i + 1));
        return HttpResponse.json({
          success: true, code: '0', message: '', traceId: null,
          data: { list, total: 5100, pageNum: page, pageSize: 100 },
        });
      }),
    );

    const all = await listAllSkills();

    expect(requestedPages).toHaveLength(51);
    expect(all).toHaveLength(5100);
  });

  it('forwards the type filter to the backend', async () => {
    let requestedType: string | null = null;
    server.use(
      http.get('/api/skills', ({ request }) => {
        requestedType = new URL(request.url).searchParams.get('type');
        return HttpResponse.json({
          success: true, code: '0', message: '', traceId: null,
          data: { list: [], total: 0, pageNum: 1, pageSize: 100 },
        });
      }),
    );

    await listAllSkills('MCP');

    expect(requestedType).toBe('MCP');
  });
});


describe('native package download locale', () => {
  afterEach(async () => { vi.unstubAllGlobals(); (await import('@/shared/auth/store')).useAuthStore.getState().clear(); await (await import('@/shared/i18n')).i18n.changeLanguage('zh-CN'); });
  it('sends current language with auth and resolves HTTP fallback at completion', async () => {
    const { i18n } = await import('@/shared/i18n');
    const { useAuthStore } = await import('@/shared/auth/store');
    useAuthStore.getState().setTokens('test-token', 'refresh');
    let release!: (response: Response) => void;
    const gate = new Promise<Response>(resolve => { release = resolve; });
    const fetcher = vi.fn(() => gate);
    vi.stubGlobal('fetch', fetcher);
    await i18n.changeLanguage('en-US');
    const download = downloadSkillPackage(7);
    expect(fetcher.mock.calls[0]).toEqual(['/api/skills/7/package/download', { headers: { Authorization: 'Bearer test-token', 'Accept-Language': 'en-US' } }]);
    await i18n.changeLanguage('zh-CN');
    release(new Response('gateway', { status: 502 }));
    await expect(download).rejects.toThrow('下载失败（HTTP 502）');
  });
});


describe('listSkillReferences', () => {
  it('reads the references endpoint and returns the typed payload', async () => {
    let seenUrl = '';
    let seenMethod = '';
    let seenLanguage: string | null = null;
    server.use(
      http.get('/api/skills/7/references', ({ request }) => {
        seenUrl = request.url;
        seenMethod = request.method;
        seenLanguage = request.headers.get('Accept-Language');
        return HttpResponse.json({
          success: true,
          code: '0',
          message: '',
          traceId: null,
          data: {
            skillId: '7',
            agentCount: 1,
            agents: [{
              agentId: '1024',
              agentName: '需求分析师',
              editingStatus: 'DRAFT',
              references: [{ source: 'ONLINE', versionNo: 3 }, { source: 'DRAFT', versionNo: 4 }],
            }],
          },
        });
      }),
    );

    const controller = new AbortController();
    const result = await listSkillReferences(7, controller.signal);

    expect(seenMethod).toBe('GET');
    expect(seenUrl).toContain('/api/skills/7/references');
    expect(seenLanguage).toBeTruthy();
    expect(result.skillId).toBe('7');
    expect(result.agentCount).toBe(1);
    expect(result.agents[0].references.map((ref) => ref.source)).toEqual(['ONLINE', 'DRAFT']);
  });

  it('propagates server failures so callers can branch on the code', async () => {
    server.use(
      http.get('/api/skills/9/references', () => HttpResponse.json({
        success: false,
        code: '10403',
        message: '无权限',
        traceId: null,
        data: null,
      })),
    );

    await expect(listSkillReferences(9)).rejects.toMatchObject({ code: '10403' });
  });
});

describe('display editing and package form payloads', () => {
  afterEach(() => { vi.restoreAllMocks(); });

  it('sends validated display fields to the dedicated display endpoint', async () => {
    let seenUrl = '';
    let seenMethod = '';
    let seenBody: unknown;
    server.use(
      http.put('/api/skills/5/display', async ({ request }) => {
        seenUrl = request.url;
        seenMethod = request.method;
        seenBody = await request.json();
        return HttpResponse.json({
          success: true, code: '0', message: '', traceId: null,
          data: { ...pageSkill(5), displayName: '中文展示名', displayDescription: '', displayVersion: 3 },
        });
      }),
    );

    const updated = await updateSkillDisplay(5, {
      version: 4, displayVersion: 2, displayName: '中文展示名', displayDescription: '',
    });

    expect(seenMethod).toBe('PUT');
    expect(seenUrl).toContain('/api/skills/5/display');
    expect(seenBody).toEqual({
      version: 4, displayVersion: 2, displayName: '中文展示名', displayDescription: '',
    });
    expect(updated.displayName).toBe('中文展示名');
    expect(updated.displayDescription).toBe('');
    expect(updated.displayVersion).toBe(3);
  });

  it('appends empty display description and numeric zero versions when replacing a package', async () => {
    const put = vi.spyOn(apiClient, 'put').mockResolvedValue({
      data: { ...pageSkill(5), displayName: '展示', displayDescription: '', displayVersion: 1 },
    } as never);
    const file = new File(['zip'], 'pkg.zip', { type: 'application/zip' });

    await updateSkillPackage(5, file, {
      displayName: '展示', displayDescription: '', version: 0, displayVersion: 0,
    });

    const [url, body, config] = put.mock.calls[0];
    expect(url).toBe('/api/skills/5/package');
    expect(body).toBeInstanceOf(FormData);
    const form = body as FormData;
    expect(form.get('file')).toBeTruthy();
    expect(form.get('displayName')).toBe('展示');
    expect(form.get('displayDescription')).toBe('');
    expect(form.get('version')).toBe('0');
    expect(form.get('displayVersion')).toBe('0');
    expect((config?.headers as Record<string, string>)['Content-Type']).toBe('multipart/form-data');
  });

  it('appends empty display description when creating a package and omits absent display fields', async () => {
    const post = vi.spyOn(apiClient, 'post').mockResolvedValue({
      data: { ...pageSkill(6), displayName: '展示', displayDescription: '' },
    } as never);
    const file = new File(['zip'], 'pkg.zip', { type: 'application/zip' });

    await createSkillFromPackage(file, { type: 'SKILL', displayName: '展示', displayDescription: '' });

    const form = post.mock.calls[0][1] as FormData;
    expect(form.get('type')).toBe('SKILL');
    expect(form.get('displayName')).toBe('展示');
    expect(form.get('displayDescription')).toBe('');
    expect(form.has('version')).toBe(false);
    expect(form.has('displayVersion')).toBe(false);
    expect(form.has('name')).toBe(false);
    expect(form.has('description')).toBe(false);
  });
});
