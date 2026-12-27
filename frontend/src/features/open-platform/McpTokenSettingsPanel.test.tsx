import { afterEach, describe, expect, it, vi } from 'vitest';
import { act, render, screen, waitFor } from '@testing-library/react';
import { message } from 'antd';
import { i18n } from '@/shared/i18n';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { MCP_VIEW_GUIDE, McpTokenSettingsPanel } from './McpTokenSettingsPanel';

const originalClipboard = Object.getOwnPropertyDescriptor(navigator, 'clipboard');
const originalExecCommand = Object.getOwnPropertyDescriptor(document, 'execCommand');

function restoreProperty(target: object, property: string, descriptor?: PropertyDescriptor) {
  if (descriptor) {
    Object.defineProperty(target, property, descriptor);
  } else {
    Reflect.deleteProperty(target, property);
  }
}

describe('McpTokenSettingsPanel', () => {
  function renderGuidePanel() {
    server.use(
      http.get('/api/mcp/tokens', () => new HttpResponse(null, { status: 503 })),
      http.get('/api/mcp/tokens/tools', () => new HttpResponse(null, { status: 503 })),
    );
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    return render(<QueryClientProvider client={queryClient}><McpTokenSettingsPanel /></QueryClientProvider>);
  }

  it('offers the guide archive without depending on MCP API availability and links to client installation', async () => {
    renderGuidePanel();
    await userEvent.click(screen.getByText('平台使用指南SKILL'));
    expect(screen.getByRole('link', { name: '下载 SKILL' })).toHaveAttribute('href', '/downloads/autowonder-configuration-guide.zip');
    expect(screen.getByRole('link', { name: '下载 SKILL' })).toHaveAttribute('download', 'autowonder-configuration-guide.zip');
    expect(screen.getByText('如您有配置空间工作流SDLC的需求，平台使用指南SKILL结合MCP能够帮你更快速准确可靠的配置平台的工作流。')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: '查看客户端安装指引' }));
    expect(await screen.findByText(/先创建 MCP 令牌，再复制含 token 的 MCP URL/)).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: '下载 SKILL' })).not.toBeInTheDocument();
  });

  it('copies the entire collapsed four-role prompt and switches to the existing-workflow example', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText } });
    renderGuidePanel();
    await userEvent.click(screen.getByText('平台使用指南SKILL'));
    expect(screen.getByRole('button', { name: '展开完整示例' })).toHaveAttribute('aria-expanded', 'false');
    await userEvent.click(screen.getByRole('button', { name: '复制完整示例' }));
    const fullPrompt = writeText.mock.calls[0][0];
    expect(fullPrompt).toContain('企业内部设备借用系统');
    for (const role of ['- PD：', '- 开发：', '- CR：', '- QA：']) expect(fullPrompt).toContain(role);
    expect(fullPrompt).toContain('正常情况下按 PD → 开发 → CR → QA 推进');
    expect(fullPrompt).toContain('仓库、执行环境、成员等信息请先检查当前空间，缺少的再问我。');
    await userEvent.click(screen.getByRole('button', { name: '展开完整示例' }));
    expect(screen.getByRole('button', { name: '收起示例' })).toHaveAttribute('aria-expanded', 'true');
    await userEvent.click(screen.getByRole('button', { name: '梳理现有工作流' }));
    await userEvent.click(screen.getByRole('button', { name: '复制完整示例' }));
    expect(writeText.mock.calls[1][0]).toContain('帮我梳理当前空间的数字人小队和 SDLC 工作流');
    expect(writeText.mock.calls[1][0]).not.toContain('设备借用系统');
    expect(screen.queryByRole('button', { name: '收起示例' })).not.toBeInTheDocument();
  });

  it('expands the full guide prompt for manual copying when both clipboard paths fail', async () => {
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: undefined });
    Object.defineProperty(document, 'execCommand', { configurable: true, value: vi.fn(() => false) });
    vi.spyOn(window, 'prompt').mockReturnValue(null);
    renderGuidePanel();
    await userEvent.click(screen.getByText('平台使用指南SKILL'));
    await userEvent.click(screen.getByRole('button', { name: '复制完整示例' }));
    expect(await screen.findByText('自动复制失败，请手动复制')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '收起示例' })).toHaveAttribute('aria-expanded', 'true');
    expect(screen.queryByText('完整示例已复制，可粘贴到本地 AI 客户端')).not.toBeInTheDocument();
  });

  it('updates the guide and copied prompt when the interface language changes', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText } });
    renderGuidePanel();
    await userEvent.click(screen.getByText('平台使用指南SKILL'));
    await act(async () => { await i18n.changeLanguage('en-US'); });
    expect(screen.getByRole('link', { name: 'Download SKILL' })).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Copy full example' }));
    expect(writeText.mock.calls[0][0]).toContain('PD → Development → CR → QA');
    expect(writeText.mock.calls[0][0]).toContain('ask me only for what is missing');
  });

  afterEach(async () => {
    await act(async () => { message.destroy(); await i18n.changeLanguage('zh-CN'); });
    vi.restoreAllMocks();
    restoreProperty(navigator, 'clipboard', originalClipboard);
    restoreProperty(document, 'execCommand', originalExecCommand);
  });

  it('reports a failed fallback instead of claiming the MCP URL was copied', async () => {
    Object.defineProperty(navigator, 'clipboard', {
      configurable: true,
      value: undefined,
    });
    Object.defineProperty(document, 'execCommand', {
      configurable: true,
      value: vi.fn(() => false),
    });
    vi.spyOn(window, 'prompt').mockReturnValue(null);
    server.use(
      http.get('/api/mcp/tokens', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null, data: [],
      })),
      http.get('/api/mcp/tokens/tools', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null, data: [],
      })),
    );
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(
      <QueryClientProvider client={queryClient}>
        <McpTokenSettingsPanel />
      </QueryClientProvider>,
    );

    await userEvent.click(await screen.findByRole('button', { name: '复制 MCP 服务地址' }));

    expect(await screen.findByText('自动复制失败，请手动复制')).toBeInTheDocument();
    expect(screen.queryByText('已复制')).not.toBeInTheDocument();
  });

  it('prioritizes Qoder config and collapses other clients under 更多客户端接入', async () => {
    server.use(
      http.get('/api/mcp/tokens', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null, data: [],
      })),
      http.get('/api/mcp/tokens/tools', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null, data: [],
      })),
      http.post('/api/mcp/tokens', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: { id: 1, name: 'MCP Token', tokenPrefix: 'awmcp_test', token: 'awmcp_test_token' },
      })),
    );
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(
      <QueryClientProvider client={queryClient}>
        <McpTokenSettingsPanel />
      </QueryClientProvider>,
    );

    await userEvent.click(await screen.findByRole('button', { name: /新建令牌/ }));
    await userEvent.click(await screen.findByRole('button', { name: /创\s*建/ }));

    const qoderHeader = await screen.findByText('Qoder 接入配置');
    expect(await screen.findByText(/"mcpServers"/)).toBeInTheDocument();
    const moreHeader = screen.getByText('更多客户端接入');
    expect(qoderHeader.compareDocumentPosition(moreHeader) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(screen.queryByText('Codex 接入配置')).not.toBeInTheDocument();

    await userEvent.click(moreHeader);
    expect(await screen.findByText('Codex 接入配置')).toBeInTheDocument();
    expect(await screen.findByText('Claude 接入配置')).toBeInTheDocument();
    expect(await screen.findByText('Cursor 接入配置')).toBeInTheDocument();
  });

  it('hides 更多客户端接入 when the deployment is a community edition', async () => {
    server.use(
      http.get('/api/mcp/tokens', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null, data: [],
      })),
      http.get('/api/mcp/tokens/tools', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null, data: [],
      })),
      http.post('/api/mcp/tokens', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: { id: 1, name: 'MCP Token', tokenPrefix: 'awmcp_test', token: 'awmcp_test_token' },
      })),
      http.get('/api/platform/branding/public', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: 'trace-branding-community',
        data: {
          platformName: 'AutoWonder',
          logoUrl: '/logo.png',
          themeKey: 'aliyun-orange',
          primaryColor: '#f97316',
          domain: 'https://community.example',
          mcpBaseUrl: 'https://community.example/api/mcp',
          recommendedRuntimeVersion: '0.2.125',
          deploymentVersion: 'x.x.x',
          communityEdition: true,
          canManage: false,
        },
      })),
    );
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(
      <QueryClientProvider client={queryClient}>
        <McpTokenSettingsPanel />
      </QueryClientProvider>,
    );

    await userEvent.click(await screen.findByRole('button', { name: /新建令牌/ }));
    await userEvent.click(await screen.findByRole('button', { name: /创\s*建/ }));

    expect(await screen.findByText('Qoder 接入配置')).toBeInTheDocument();
    expect(screen.queryByText('更多客户端接入')).not.toBeInTheDocument();
  });

  it('shows the placeholder MCP service address in path-token format', async () => {
    server.use(
      http.get('/api/mcp/tokens', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null, data: [],
      })),
      http.get('/api/mcp/tokens/tools', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null, data: [],
      })),
    );
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(
      <QueryClientProvider client={queryClient}>
        <McpTokenSettingsPanel />
      </QueryClientProvider>,
    );

    expect(await screen.findByDisplayValue('https://community.example/api/mcp/<MCP_TOKEN>/')).toBeInTheDocument();
    expect(screen.queryByDisplayValue(/\?token=/)).not.toBeInTheDocument();
  });

  it('renders token names and tool descriptions through the shared ellipsis cell', async () => {
    server.use(
      http.get('/api/mcp/tokens', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: [{ id: 1, name: '超长令牌名称-用于验证省略显示', tokenPrefix: 'awmcp_test', gmtCreate: '2026-07-01T10:00:00Z', lastUsedAt: null, revokedAt: null }],
      })),
      http.get('/api/mcp/tokens/tools', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: [
          { name: 'autowonder_list_workitems', description: '列出工作项，支持按状态与小队过滤', inputSchema: { type: 'object', properties: {} } },
          { name: 'autowonder_get_workitem', inputSchema: { type: 'object', properties: {} } },
        ],
      })),
    );
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(
      <QueryClientProvider client={queryClient}>
        <McpTokenSettingsPanel />
      </QueryClientProvider>,
    );

    expect(await screen.findByText('超长令牌名称-用于验证省略显示')).toBeInTheDocument();

    await userEvent.click(await screen.findByText('工具', { selector: '.ant-segmented-item-label' }));
    const groupToggle = await waitFor(() => {
      const toggle = document.querySelector<HTMLElement>('.mcp-group-toggle');
      expect(toggle).not.toBeNull();
      return toggle as HTMLElement;
    });
    await userEvent.click(groupToggle);

    expect(await screen.findByText('列出工作项，支持按状态与小队过滤')).toBeInTheDocument();
  });

  it('exposes the issued token as a path-token URL instead of a query token', async () => {
    server.use(
      http.get('/api/mcp/tokens', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null, data: [],
      })),
      http.get('/api/mcp/tokens/tools', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null, data: [],
      })),
      http.post('/api/mcp/tokens', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: { id: 1, name: 'MCP Token', tokenPrefix: 'awmcp_test', token: 'awmcp_test_token' },
      })),
    );
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(
      <QueryClientProvider client={queryClient}>
        <McpTokenSettingsPanel />
      </QueryClientProvider>,
    );

    await userEvent.click(await screen.findByRole('button', { name: /新建令牌/ }));
    await userEvent.click(await screen.findByRole('button', { name: /创\s*建/ }));

    expect((await screen.findAllByDisplayValue('https://community.example/api/mcp/awmcp_test_token/')).length).toBeGreaterThan(0);
    expect(screen.queryByDisplayValue(/token=awmcp_test_token/)).not.toBeInTheDocument();
  });

  it('opens directly on the guide view when initialView requests it', () => {
    server.use(
      http.get('/api/mcp/tokens', () => new HttpResponse(null, { status: 503 })),
      http.get('/api/mcp/tokens/tools', () => new HttpResponse(null, { status: 503 })),
    );
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(
      <QueryClientProvider client={queryClient}>
        <McpTokenSettingsPanel initialView={MCP_VIEW_GUIDE} />
      </QueryClientProvider>,
    );

    expect(screen.getByRole('link', { name: '下载 SKILL' })).toHaveAttribute('href', '/downloads/autowonder-configuration-guide.zip');
  });

  it('shows the guide view when guideRequested is true and switches to it when requested later', () => {
    server.use(
      http.get('/api/mcp/tokens', () => new HttpResponse(null, { status: 503 })),
      http.get('/api/mcp/tokens/tools', () => new HttpResponse(null, { status: 503 })),
    );
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const view = render(
      <QueryClientProvider client={queryClient}>
        <McpTokenSettingsPanel />
      </QueryClientProvider>,
    );
    expect(screen.queryByRole('link', { name: '下载 SKILL' })).not.toBeInTheDocument();

    view.rerender(
      <QueryClientProvider client={queryClient}>
        <McpTokenSettingsPanel guideRequested />
      </QueryClientProvider>,
    );
    expect(screen.getByRole('link', { name: '下载 SKILL' })).toBeInTheDocument();

    view.rerender(
      <QueryClientProvider client={queryClient}>
        <McpTokenSettingsPanel guideRequested={false} />
      </QueryClientProvider>,
    );
    expect(screen.getByRole('link', { name: '下载 SKILL' })).toBeInTheDocument();

    const direct = render(
      <QueryClientProvider client={queryClient}>
        <McpTokenSettingsPanel guideRequested />
      </QueryClientProvider>,
    );
    expect(screen.getAllByRole('link', { name: '下载 SKILL' }).length).toBeGreaterThan(0);
    direct.unmount();
  });

  it('reports manual view changes and the guide install shortcut', async () => {
    server.use(
      http.get('/api/mcp/tokens', () => new HttpResponse(null, { status: 503 })),
      http.get('/api/mcp/tokens/tools', () => new HttpResponse(null, { status: 503 })),
    );
    const onViewChange = vi.fn();
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(
      <QueryClientProvider client={queryClient}>
        <McpTokenSettingsPanel onViewChange={onViewChange} />
      </QueryClientProvider>,
    );

    await userEvent.click(screen.getByText('工具', { selector: '.ant-segmented-item-label' }));
    expect(onViewChange).toHaveBeenLastCalledWith(1);
    await userEvent.click(screen.getByText('客户端安装', { selector: '.ant-segmented-item-label' }));
    expect(onViewChange).toHaveBeenLastCalledWith(2);
    await userEvent.click(screen.getByText('平台使用指南SKILL', { selector: '.ant-segmented-item-label' }));
    expect(onViewChange).toHaveBeenLastCalledWith(MCP_VIEW_GUIDE);
    await userEvent.click(screen.getByRole('button', { name: '查看客户端安装指引' }));
    expect(onViewChange).toHaveBeenLastCalledWith(2);
    await userEvent.click(screen.getByText('概览', { selector: '.ant-segmented-item-label' }));
    expect(onViewChange).toHaveBeenLastCalledWith(0);
  });
});
