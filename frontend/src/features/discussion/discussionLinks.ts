/** A shared discussion link always identifies the workspace as well as the discussion. */
export function discussionPath(key: string, workspaceId: number, messageId?: number): string {
  const params = new URLSearchParams({ workspaceId: String(workspaceId) });
  if (messageId) params.set('message', String(messageId));
  return `/discussions/${encodeURIComponent(key)}?${params.toString()}`;
}
