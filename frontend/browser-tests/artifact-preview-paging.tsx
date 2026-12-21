import { createRoot } from 'react-dom/client';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import { LocaleProvider } from '../src/shared/i18n/LocaleProvider';
import { AppearanceProvider } from '../src/shared/theme/AppearanceProvider';
import { DeliveryProgress } from '../src/features/workitem/components/DeliveryProgress';
import type { AgentDeliveryProgress, Artifact, DeliveryProgress as DeliveryProgressModel, DispatchAttempt } from '../src/shared/types/workitem';

// 产物预览图集翻页浏览器 fixture：挂载真实 DeliveryProgress/ArtifactPreviewModal，验证
// 当前验证证据分组内图片上一张/下一张、第 x / 共 y 张、键盘 ←/→、首末张禁用、文件名数字
// 自然序、PDF/JSON 等非图片保持单张，以及中英文案。无后端/DB：产物预览与下载由
// e2e-tests/workitem-artifact-preview-paging-frontend-panel/network-fixture.cjs 桩替换。
// Run: node e2e-tests/workitem-artifact-preview-paging-frontend-panel/run.cjs

const DISPATCH_ID = 101;
const EVIDENCE_DIR = 'artifacts/output/evidence/screenshots';

const ATTEMPT: DispatchAttempt = {
  dispatchId: DISPATCH_ID,
  agentId: 20000,
  agentName: '数字员工甲',
  executorId: null,
  executorName: null,
  status: 'RUNNING',
  startedAt: null,
  endedAt: null,
  durationMs: 60000,
  waitingReason: null,
  error: null,
  resumeMode: null,
};

// 故意让数组顺序与 id 都不等于文件名自然序：翻页必须得到 cw1-start → cw2-before → cw7-middle → cw10-after。
// 同组内 PDF/JSON 不参与翻页；另一 Dispatch 的同组图片不进入本 Dispatch 的翻页序列。
const ARTIFACTS: Artifact[] = [
  { id: 613, workitemId: 100, dispatchId: DISPATCH_ID, name: `${EVIDENCE_DIR}/cw10-after.png`, type: 'EVIDENCE', size: 2048, gmtCreate: '2026-12-07T10:00:04Z' },
  { id: 611, workitemId: 100, dispatchId: DISPATCH_ID, name: `${EVIDENCE_DIR}/cw2-before.png`, type: 'EVIDENCE', size: 2048, gmtCreate: '2026-12-07T10:00:02Z' },
  { id: 610, workitemId: 100, dispatchId: DISPATCH_ID, name: `${EVIDENCE_DIR}/cw1-start.jpg`, type: 'EVIDENCE', size: 2048, gmtCreate: '2026-12-07T10:00:01Z' },
  { id: 612, workitemId: 100, dispatchId: DISPATCH_ID, name: `${EVIDENCE_DIR}/cw7-middle.webp`, type: 'EVIDENCE', size: 2048, gmtCreate: '2026-12-07T10:00:03Z' },
  { id: 614, workitemId: 100, dispatchId: DISPATCH_ID, name: `${EVIDENCE_DIR}/acceptance-report.pdf`, type: 'EVIDENCE', size: 1024, gmtCreate: '2026-12-07T10:00:05Z' },
  { id: 615, workitemId: 100, dispatchId: DISPATCH_ID, name: `${EVIDENCE_DIR}/summary.json`, type: 'EVIDENCE', size: 64, gmtCreate: '2026-12-07T10:00:06Z' },
  { id: 616, workitemId: 100, dispatchId: DISPATCH_ID, name: 'artifacts/output/handoff/summary.md', type: 'HANDOFF', size: 128, gmtCreate: '2026-12-07T10:00:07Z' },
  { id: 620, workitemId: 100, dispatchId: 100, name: `${EVIDENCE_DIR}/cw0-other-dispatch.png`, type: 'EVIDENCE', size: 2048, gmtCreate: '2026-12-07T09:00:00Z' },
];

const AGENT: AgentDeliveryProgress = {
  agentId: 20000,
  agentName: '数字员工甲',
  status: 'active',
  durationMs: 60000,
  executionStatus: 'RUNNING',
  steps: [
    {
      stepId: 1,
      name: 'SDLC 步骤',
      status: 'done',
      planStatus: null,
      sourceAttempt: null,
      agentName: '数字员工甲',
      executorId: null,
      executorName: null,
      error: null,
      subSteps: null,
      durationMs: 60000,
      attempts: [ATTEMPT],
    },
  ],
};

const PROGRESS: DeliveryProgressModel = {
  executions: [ATTEMPT],
  steps: [],
  agents: [AGENT],
  totalDurationMs: null,
  closed: false,
};

const client = new QueryClient({ defaultOptions: { queries: { retry: false, refetchOnWindowFocus: false }, mutations: { retry: false } } });

createRoot(document.getElementById('root')!).render(
  <LocaleProvider>
    <AppearanceProvider accent="#2563eb">
      <QueryClientProvider client={client}>
        <MemoryRouter initialEntries={['/']}>
          <div data-testid="artifact-preview-paging-fixture" style={{ maxWidth: 960, padding: 24 }}>
            <DeliveryProgress showWorkflowPlan={false} progress={PROGRESS} artifacts={ARTIFACTS} />
          </div>
        </MemoryRouter>
      </QueryClientProvider>
    </AppearanceProvider>
  </LocaleProvider>,
);