function attachmentId(value: unknown): number | null {
  if (typeof value === 'string') {
    if (!/^\d+$/.test(value)) return null;
    value = Number(value);
  }
  return typeof value === 'number' && Number.isSafeInteger(value) && value > 0 ? value : null;
}

/** Read current ID arrays and legacy upload-view arrays without trusting their metadata. */
export function discussionAttachmentIds(value: unknown): number[] | null {
  if (!Array.isArray(value)) return null;
  const ids: number[] = [];
  for (const entry of value) {
    let candidate: unknown = entry;
    if (typeof entry === 'object' && entry !== null) {
      const prototype = Object.getPrototypeOf(entry);
      if (prototype !== Object.prototype && prototype !== null) return null;
      const descriptor = Object.getOwnPropertyDescriptor(entry, 'id');
      if (!descriptor || !('value' in descriptor)) return null;
      candidate = descriptor.value;
    }
    const id = attachmentId(candidate);
    if (id === null) return null;
    ids.push(id);
  }
  return ids;
}
