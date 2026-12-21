/** 空间级看板响应（后端 /api/space-dashboard/overview）。 */

export interface SpaceDashboardWorkspace {
  id: number;
  name: string;
}

export interface SpaceDashboardWindow {
  start: string;
  end: string;
}

export interface SpaceDashboardDeliveryWindow extends SpaceDashboardWindow {
  /** 生效的工单类型；未筛选时为 REQ / BUG / TASK 全量。 */
  workTypes: string[];
}

export interface SpaceDashboardCompletedRank {
  workspaceId: number;
  workspaceName: string;
  value: number;
}

export interface SpaceDashboardCreditsRank {
  workspaceId: number;
  workspaceName: string;
  value: number;
}

export interface SpaceDashboardAgents {
  workspaceCount: number;
  agentCount: number;
  humanCount: number;
  squadCount: number;
}

export interface SpaceDashboardDelivery {
  window: SpaceDashboardDeliveryWindow;
  /** 窗口内创建（含已取消、已完成）。 */
  workitemCount: number;
  /** 窗口内完成（最近一次进入 DONE 节点）。 */
  completedCount: number;
  /** 窗口内创建且当前未结束。 */
  inProgressCount: number;
  /** 完成数 > 0 的空间按完成数降序、同值按空间 ID 升序，最多 10 条。 */
  topCompleted: SpaceDashboardCompletedRank[];
  /** 窗口内完成数 > 0 的空间总数，可能大于列表长度。 */
  topCompletedTotal: number;
  /** 统计范围内全部空间按完成数升序、同值按空间 ID 升序，最多 10 条（含 0 单）。 */
  bottomCompleted: SpaceDashboardCompletedRank[];
  /** 统计范围内的全部空间总数（含 0 单），可能大于列表长度。 */
  bottomCompletedTotal: number;
}

export interface SpaceDashboardCost {
  window: SpaceDashboardWindow;
  totalCredits: number;
  dailyAverage: number;
  /** 交付窗口内全部类型的已完成数（单任务 Credits 的分母，与类型筛选无关）。 */
  completedWorkitemCount: number;
  /** 交付窗口内全部类型的已完成数为 0 时为 null。 */
  perCompletedWorkitem: number | null;
  /** Credits 消耗 > 0 的空间按消耗降序、同值按空间 ID 升序，最多 10 条。 */
  topCredits: SpaceDashboardCreditsRank[];
  /** 窗口内 Credits 消耗 > 0 的空间总数，可能大于列表长度。 */
  topCreditsTotal: number;
  /** Credits 消耗 > 0 的空间按消耗升序、同值按空间 ID 升序，最多 10 条。 */
  bottomCredits: SpaceDashboardCreditsRank[];
  /** 窗口内 Credits 消耗 > 0 的空间总数，可能大于列表长度。 */
  bottomCreditsTotal: number;
}

export interface SpaceDashboardOverview {
  platformAdmin: boolean;
  workspaceCount: number;
  workspaces: SpaceDashboardWorkspace[];
  agents: SpaceDashboardAgents;
  delivery: SpaceDashboardDelivery;
  cost: SpaceDashboardCost;
}
