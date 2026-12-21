import { describe, expect, it, vi } from 'vitest';
import { discussionAttachmentIds } from './discussionAttachments';

describe('discussionAttachmentIds', () => {
  it('reads current IDs and legacy upload views while returning only IDs', () => {
    expect(discussionAttachmentIds([1, '002', { id: 3, name: 'Historical filename', size: 40 }, { id: '4' }]))
      .toEqual([1, 2, 3, 4]);
    expect(discussionAttachmentIds([])).toEqual([]);
    expect(discussionAttachmentIds([Number.MAX_SAFE_INTEGER])).toEqual([Number.MAX_SAFE_INTEGER]);
  });

  it('rejects malformed arrays as a whole instead of dropping invalid references', () => {
    for (const value of [null, undefined, '[1]', {}, true, 1]) expect(discussionAttachmentIds(value)).toBeNull();
    for (const id of [true, false, null, undefined, 0, -1, 1.5, Infinity, NaN, Number.MAX_SAFE_INTEGER + 1,
      '', ' ', '0', '-1', '1.5', '1e2', '0x10', ' 1', '1 ', '9007199254740992', {}, [], { id: true }, { id: {} }]) {
      expect(discussionAttachmentIds([1, id])).toBeNull();
    }
  });

  it('does not coerce objects or read inherited or accessor IDs', () => {
    const coerce = vi.fn(() => 7);
    const getter = vi.fn(() => 7);
    const accessor = Object.defineProperty({}, 'id', { get: getter });
    expect(discussionAttachmentIds([{ valueOf: coerce }])).toBeNull();
    expect(discussionAttachmentIds([Object.create({ id: 7 })])).toBeNull();
    expect(discussionAttachmentIds([accessor])).toBeNull();
    expect(discussionAttachmentIds([new Number(7)])).toBeNull();
    expect(coerce).not.toHaveBeenCalled();
    expect(getter).not.toHaveBeenCalled();
  });
});
