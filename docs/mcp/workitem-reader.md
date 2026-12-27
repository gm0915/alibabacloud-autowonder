# 工单 MCP 入口

只跟进工单的用户可以把 HTTP MCP 客户端连接到 `/api/mcp/views/workitems`。请求携带用户自己的 AutoWonder MCP token。可以在工单页面取得工作空间 ID 和工单 ID。

```json
{
  "mcpServers": {
    "autowonder-workitems": {
      "type": "http",
      "url": "https://autowonder.example.com/api/mcp/views/workitems",
      "headers": { "Authorization": "Bearer <你的 AutoWonder MCP token>" }
    }
  }
}
```

| 工具 | 参数 | 返回 |
| --- | --- | --- |
| `autowonder.list_squads` | `workspaceId`，可选 `page`、`size` | 当前工作空间的小队列表，用于选择启动交付的小队。 |
| `autowonder.list_agents` | `workspaceId`，可选 `squadId`、`status`、`page`、`size` | 数字员工及角色、发布状态和所属小队。按选定小队分页读取，核实 PD 身份后可供自动盯单启动使用。 |
| `autowonder.start_workitem_delivery` | `workspaceId`、`workitemId`、`squadId`、`agentId` | 仅首次启动，返回 `started`、`reason`、`workitem`。`START_REQUESTED` 表示请求已提交，须回读执行；已有交付/执行/计划/数字员工指派时不改派、不重启。关闭交付、终态或权限不足会拒绝。 |
| `autowonder.list_projects` | 无 | 当前用户可访问的工作空间 `items[].id/name/accessLevel`，用于自动确定查询范围。 |
| `autowonder.list_workitems` | `workspaceId`，可选 `keyword`、`page`、`size`、`statusCategory` | 工单列表 `items[]`。page 从 1 开始，size 最大 200；逐页读到少于 size 条。已取消工单需另传 `statusCategory=CANCELED` 查询。 |
| `autowonder.get_workitem_tracking` | `workspaceId`、`id` | 实际执行轮次、步骤计时、等待或失败原因、评论的人工提及，以及最近 100 条人工输入或审批请求。 |
| `autowonder.get_workitem` | `workspaceId`、`id` | `statusName` 和 `statusCategory` 是工单业务状态，例如 `IN_PROGRESS` 或 `DONE`。`executionStatus` 表示最近一次执行的状态。 |
| `autowonder.list_workitem_comments` | `workspaceId`、`id`，可选 `limit`、`beforeId`、`snapshotMaxId` | 工单评论原文和交互信息。指定 `limit`（1–10）时，后续页沿用首页的 `snapshotMaxId`，将上一页的 `nextBeforeId` 作为 `beforeId`。 |
| `autowonder.add_workitem_comment` | `workspaceId`、`id`、`contentMd`，可选 `targetAgentIds`、`targetHumanIds` | 以当前凭据身份发表 Markdown 评论。指定数字员工可发起交互，指定用户可发送提及通知。 |
| `autowonder.retry_workitem_execution` | `workspaceId`、`workitemId`、`dispatchId` | 按页面相同规则重试指定执行，返回 `sourceDispatchId`、重试执行的 `dispatchId`、`status` 和 `attempt`。相同来源的重复请求复用已有重试执行。 |
| `autowonder.get_workitem_quick_decision` | `workspaceId`、`workitemId`，可选 `mode`（`AUTO`/`DECISION`/`PROGRESS`）、`peek` | 获取或准备快速决策/快速推进建议卡片，返回 `available`、`decisionId`、`revision`、`state`、`kind`、`canAct`、`question`、`receiver`、带 `index`/`actor` 的 `options[]`，以及无人值守自动放行判定 `nextOwner`（`AUTO_AGENT`/`HUMAN_DECISION`/`HUMAN_ACTION`）、`autoExecutable`、`recommendedOptionIndex`、`autoBlockReason`。`peek=true` 只读探测状态，不触发生成。 |
| `autowonder.apply_workitem_quick_decision` | `workspaceId`、`workitemId`、`decisionId`、`revision`、`action`（`option`/`standard`/`custom`/`clarify`/`approve`/`reject`），可选 `option`、`text`、`answer`、`agentId` | 以乐观并发版本执行快速决策或快速推进，沿用页面同源权限检查与 `AGENT`/`HUMAN` 分流（`HUMAN` 选项只记录评论不唤醒数字员工），返回 `status`（`APPLIED` 或 `CLARIFICATION_REQUESTED`）。 |

个人 token 使用上述工具。发表评论及首次启动需要目标工作空间的工单写权限，作者和启动人由 AutoWonder 根据当前 token 确定。首次启动沿用页面的小队成员、员工发布版本、执行器和 SDLC 绑定检查；并通过工单行锁防止并发扫描重复启动。重试需要目标工作空间的执行功能域写权限，并遵守交付是否开启、执行归属和是否允许重试等现有检查。快速决策/快速推进的查询沿用工单读权限，执行需要目标工作空间的执行与工单写权限及对应决策人/审批人校验。成功返回后，可通过 `get_workitem_tracking` 继续查看进展。

按产品查找 Terraform 治理工单时，先列出可访问空间，再按标题关键字 `【Terraform Provider支持度治理】` 分页查询。客户端同时核对标题关键字和产品 Code，避免把其他产品纳入跟踪范围。列表查询沿用既有工作空间和工单读取权限，完整版 MCP 目录保持不变。
