import { describe, it, expect } from 'vitest';
import { appendContextBlock, buildQuestionContext, CONTINUE_CONTEXT_LIMIT } from './continueQuestion';
import type { QuestionHistoryEntry } from './answerHistory';
const entry: QuestionHistoryEntry = { turnId: 1, requestId: 'expired', resolved: true, status: 'EXPIRED', message: 'Question subject', requestedSchema: { type: 'object', properties: { answer: { type: 'string', title: 'Readable field', description: 'Actual question', enum: ['A', 'B'] } }, sourceContext: 'PRIVATE-SOURCE-CONTEXT', attachmentUrl: 'PRIVATE-ATTACHMENT' } };
describe('explicit expired-question draft continuation', () => {
  it('bounds only inserted context, reserving space for the original IN and question; preserves long draft exactly and repeated click', () => {
    const draft = 'My authored draft\n' + 'd'.repeat(20000);
    const originalInput = 'Original request ' + 'x'.repeat(20000);
    const historicalEntry = { ...entry, message: 'Question subject ' + 'y'.repeat(20000) };
    const restored = appendContextBlock(draft, buildQuestionContext(originalInput, historicalEntry).block);
    expect(restored.startsWith(draft + '\n\n')).toBe(true);
    expect(restored.length - draft.length - 2).toBeLessThanOrEqual(CONTINUE_CONTEXT_LIMIT);
    expect(restored).toContain('Original request'); expect(restored).toContain('Question subject');
    expect(restored).toContain('上下文过长，已节选');
    expect(appendContextBlock(restored, buildQuestionContext(originalInput, historicalEntry).block)).toBe(restored);
  });
  it('copies readable schema fields but excludes source context, credential values and generated attachment links', () => {
    const restored = appendContextBlock('', buildQuestionContext('Original request {"apiKey":"PRIVATE-KEY"}\nBearer PRIVATE-TOKEN\nhttps://site/api/attachments/secret-file', entry).block);
    expect(restored).toContain('Readable field'); expect(restored).toContain('Actual question');
    for (const secret of ['PRIVATE-KEY', 'PRIVATE-TOKEN', 'PRIVATE-SOURCE-CONTEXT', 'PRIVATE-ATTACHMENT', 'secret-file']) expect(restored).not.toContain(secret);
  });
  it('restores unsubmitted answers completely and keeps continuation idempotent', () => {
    const answer = 'My complete answer\n' + 'a'.repeat(20000);
    const { block } = buildQuestionContext('Original request', entry, { answer });
    const restored = appendContextBlock('Keep my draft', block);
    expect(restored.startsWith('Keep my draft\n\n')).toBe(true);
    expect(restored).toContain('此前填写但未提交的回答：\n- Readable field: ' + answer);
    expect(appendContextBlock(restored, block)).toBe(restored);
  });
  it('preserves explicit JSON null, empty, false and zero answers', () => {
    const restored = appendContextBlock('', buildQuestionContext('Original request', entry, {
      answer: null, note: '', enabled: false, count: 0,
    }).block);
    expect(restored).toContain('- Readable field: null');
    expect(restored).toContain('- note: ');
    expect(restored).toContain('- enabled: false');
    expect(restored).toContain('- count: 0');
  });
});
