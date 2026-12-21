import { describe, expect, it } from 'vitest';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import {
  applyAutopilotOption,
  getAutopilotSnapshot,
  markAutopilotHumanResolved,
  pinAutopilotWorkitem,
  prepareAutopilotCard,
  recheckAutopilotDecisions,
  resetAutopilotGuard,
  sendAutopilotCustomInstruct,
  setAutopilotMute,
  startAutopilotWorkitem,
  updateAutopilotConfig,
} from './api';
import type { AutopilotSnapshotVO } from './types';

const snapshot = { workspaceId: 10015, syncedAt: '2026-12-08T03:00:00.000Z' } as unknown as AutopilotSnapshotVO;

describe('autopilot api client', () => {
  it('reads snapshot with background activity flag', async () => {
    const urls: string[] = [];
    server.use(
      http.get('/api/autopilot/snapshot', ({ request }) => {
        urls.push(request.url);
        return HttpResponse.json({ success: true, code: '0', data: snapshot });
      }),
    );

    const foreground = await getAutopilotSnapshot();
    const background = await getAutopilotSnapshot(true);

    expect(foreground.workspaceId).toBe(10015);
    expect(background.workspaceId).toBe(10015);
    expect(urls).toHaveLength(2);
  });

  it('sends config, decision, instruction, start, card and guard mutations', async () => {
    const calls: Array<{ method: string; url: string; body: unknown }> = [];
    const record = async (request: Request) => {
      const text = await request.text();
      calls.push({ method: request.method, url: request.url, body: text ? JSON.parse(text) : null });
      return HttpResponse.json({ success: true, code: '0', data: snapshot });
    };
    server.use(
      http.put('/api/autopilot/config', ({ request }) => record(request)),
      http.post('/api/autopilot/workitems/:id/apply', ({ request }) => record(request)),
      http.post('/api/autopilot/workitems/:id/human-resolved', ({ request }) => record(request)),
      http.post('/api/autopilot/workitems/:id/custom-instruct', ({ request }) => record(request)),
      http.post('/api/autopilot/workitems/:id/start', ({ request }) => record(request)),
      http.post('/api/autopilot/workitems/:id/prepare', ({ request }) => record(request)),
      http.post('/api/autopilot/recheck-decisions', ({ request }) => record(request)),
      http.put('/api/autopilot/workitems/:id/mute', ({ request }) => record(request)),
      http.post('/api/autopilot/workitems/:id/reset-guard', ({ request }) => record(request)),
      http.post('/api/autopilot/workitems/:id/pin', ({ request }) => record(request)),
    );

    await updateAutopilotConfig({ enabled: true, mode: 'LIVE' });
    await applyAutopilotOption(40520, { decisionId: 9, revision: 2, action: 'option', optionIndex: 1, agentId: 10064 });
    await markAutopilotHumanResolved(40520, { decisionId: 9, revision: 2, optionIndex: 0 });
    await sendAutopilotCustomInstruct(40520, { agentId: 10064, text: 'do it', viaCommentOnly: true });
    await startAutopilotWorkitem(40520);
    await startAutopilotWorkitem(40520, { agentId: 10064, squadId: 2001 });
    await prepareAutopilotCard(40520);
    await prepareAutopilotCard(40520, true);
    await recheckAutopilotDecisions();
    await recheckAutopilotDecisions(12);
    await setAutopilotMute(40520, true);
    await setAutopilotMute(40520, false, 'done');
    await resetAutopilotGuard(40520);
    await pinAutopilotWorkitem(40520, true);

    expect(calls).toHaveLength(14);
    expect(calls[0].method).toBe('PUT');
    expect(calls[0].body).toEqual({ enabled: true, mode: 'LIVE' });
    expect(calls[1].url).toContain('/api/autopilot/workitems/40520/apply');
    expect(calls[1].body).toMatchObject({ decisionId: 9, revision: 2, action: 'option', optionIndex: 1, agentId: 10064 });
    expect(calls[2].url).toContain('/api/autopilot/workitems/40520/human-resolved');
    expect(calls[2].body).toEqual({ decisionId: 9, revision: 2, optionIndex: 0 });
    expect(calls[3].body).toMatchObject({ agentId: 10064, text: 'do it', viaCommentOnly: true });
    expect(calls[4].body).toEqual({});
    expect(calls[5].body).toEqual({ agentId: 10064, squadId: 2001 });
    expect(calls[6].url).toContain('refresh=false');
    expect(calls[7].url).toContain('refresh=true');
    expect(calls[8].url).toContain('limit=30');
    expect(calls[9].url).toContain('limit=12');
    expect(calls[10].body).toEqual({ muted: true, reason: null });
    expect(calls[11].body).toEqual({ muted: false, reason: 'done' });
    expect(calls[12].url).toContain('/reset-guard');
    expect(calls[13].url).toContain('/pin');
    expect(calls[13].body).toEqual({ pinned: true });
  });
});
