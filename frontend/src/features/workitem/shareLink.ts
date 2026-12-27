/** 工单分享文案：`<平台地址>/workitems/<id>?workspaceId=<空间> 《<标题>》`，粘到 IM 里链接和标题都还在；
 *  带上空间后，收件人打开会先切到工单所属空间。 */
export function buildWorkitemShareText(
  baseUrl: string,
  workitemId: number | string,
  title: string,
  workspaceId?: number | null,
): string {
  const query = workspaceId == null ? '' : `?workspaceId=${workspaceId}`;
  return `${baseUrl}/workitems/${workitemId}${query} 《${title}》`;
}
