# 7. 不同任务类型的完整 SDLC 示例

先读 [7.1 使用说明](#71-如何使用这些配置)，再根据职责选择示例，不必把所有角色都加入同一小队；配置完成后按 [7.5 最小验证](#75-配置后的最小验证)检查。

| 类型 | 交付目标 | 主要门禁设计 | 阅读位置 |
| --- | --- | --- | --- |
| 开发与代码评审 | 代码、验证证据、独立评审与返工 | 开发交付要求必需验证通过；评审允许有依据的 REJECT。 | [开发与评审完整示例](05-worked-example.md) |
| 独立 E2E 验收 | 选集、实测结果、缺陷与验收结论 | 校验评估与证据完整，允许如实交付 FAIL/BLOCKED。 | [7.2 E2E](#72-独立-e2e-验收数字人) |
| 业务数据分析 | 确定口径的数据报告与决策材料 | 数据前置满足后生成报告，关键结论经真人审批再交付。 | [7.3 数据分析](#73-业务数据分析数字人) |
| 只读运维诊断 | 现场证据、判断与可执行处理建议 | 校验证据与诊断报告，不把修复成功作为诊断完成条件。 | [7.4 运维诊断](#74-只读运维诊断数字人) |

## 7.1 如何使用这些配置

每个示例包含准备条件、有序步骤、可下发的指令、具名产物、checklist、门禁与交接契约。所有步骤默认必需，按列出的顺序配置，第一个步骤作为入口。步骤编号用于配置管理，不放入执行者指令。不要依靠 onSuccess/onFail 编排跨数字人交接。

每段 **checklistJson** 是检查项定义，每段 **gatePolicyJson** 是门禁对象；管理工具要求字符串时，分别序列化到对应字段。检查项不预填 checked 或执行状态。指令中的固定评论模板应完整保留，不只复制模板前的一句话。

**重点：产出关键文件的步骤使用 checklistRequired + evidenceRequired + 精确 requiredArtifacts；仅汇总和交接的步骤使用 checklistRequired，复用已有材料，不要求另造文件。** 需要产出文件的指令已明确输出分类位置，执行引用与门禁使用相同的输出根目录相对路径。requiredArtifacts 不自动上传，evidenceRequired 不自动查找文件。禁止把普通文件直接放在输出根目录，或在门禁、完成引用中省略分类前缀。

示例角色码、文件名、脚本入口与业务口径均是可替换的项目约定。配置前核实命令和资源确实存在，解析实际接收者与真人身份，发布角色配置并确认执行器可用。接收数字人的读取要求要一并写入它自己的步骤。不要把示例脚本当作 AutoWonder 内置能力。

对允许交付 FAIL/BLOCKED 的评估型流程，步骤和任务级必需产物都应围绕“如实评估、报告与交接材料”定义，不额外要求只有 PASS 才能生成的文件。否则正文允许报告失败，门禁仍会堵住出口。对必须交付成功结果的流程，未满足前置时暂停求助，不把 BLOCKED 当作完成。

消费者从实际输入或已验收清单定位文件，调用脚本时传入该文件的真实可读路径，不默认文件位于仓库当前目录。交接时明确接收者作出判断所需的事实及已有报告、证据；关键原始文件无法通过引用继续访问时，应补齐可回收的交接材料。不能假定下游拥有所有早期步骤或前序数字人的历史。

本章门禁中的必需文件都是该步骤要交付的报告或材料，不把其他步骤的列表合并到当前步骤。E2E-3、DATA-3、OPS-2 只做汇总和交接，不增加文件门禁，前序材料和任务级交付要求仍须满足。已有且仍适用的同一 dispatch 已验收文件可按清单复用；需要本轮新结论时生成新内容并核对版本。报告中提及的日志、截图等附件不会自动加入上传清单，需分别引用或提供有效的已发布引用。

评论中的“引用”可以是输出相对标识或平台返回的链接，应附实际状态。当前步骤完成前，尚无回收成功依据的新文件报告“已生成、待回收”，待处理链接报告“待可读”；不要为了等待本步文件上传或下游读取而拒绝提交完成请求。产物内容与可用性分阶段核验，不能把未来才发生的回收结果作为本步发表评论的前置条件。

## 7.2 独立 E2E 验收数字人

### 职责与准备

角色示例：`PRODUCT_E2E`。接收开发或评审交付，独立执行选定场景；不修改业务实现、不降低断言、不合并代码或部署应用。

准备条件：测试仓库及测试资产写权限、被测环境访问权限、必要依赖与执行器已就绪；仓库提供 `e2e/scenario-catalog.json` 和 `scripts/run-e2e.sh --plan <文件>`，脚本读取选集并记录逐场景结果、退出码与清理结果。输入包含需求、`code-delivery.md` 和已有 `qa-result.md`（返工时）。实际项目使用不同入口时，替换下述指令。

| 结果 | 唯一去向 | 接收者动作 |
| --- | --- | --- |
| PASS | 本次任务明确指定的真人验收负责人 | 读取 qa-result.md，核对验收范围、结果与剩余风险。 |
| FAIL | PRODUCT_DEV | 读取 qa-result.md，按稳定缺陷编号在原业务分支修复。 |
| BLOCKED | 本次任务明确指定的真人环境负责人 | 读取 qa-result.md，补齐环境或输入，并明确恢复安排。 |

配置两个真人身份；同一人兼任时可以使用相同目标。PRODUCT_DEV 必须是当前任务可路由的真实角色。若希望 PASS 交发布数字人，应同时补齐该接收者配置与输入契约。

### E2E-1：确定验收选集

**指令**

~~~markdown
读取工单验收要求、code-delivery.md、已有 qa-result.md 和 e2e/scenario-catalog.json，记录被测版本与目标环境。
按实际变更和必需验收行为选择场景，已有覆盖优先复用，仅对独立覆盖缺口安排新增或修改。
返工时保留历史缺陷编号，将原失败场景及修复直接影响的回归场景纳入选集。
产出 e2e-plan.json，保存到本次输出目录的 evidence/e2e-plan.json，包含版本、环境、场景标识、需求映射、测试资产维护动作和缺失前置，影响选集的疑问确认后停止扩展范围。
输入不足时明确标记待确认项，不猜测版本、不把计划描述为测试通过。

按以下固定模板发表评论，保留所有字段，未知项写明原因。

### E2E 验收计划
- 轮次：<首次 / 返工>
- 版本与环境：<实际值或缺口>
- 验收范围：<需求与场景对应关系>
- 测试资产：<复用 / 新增 / 修改及理由>
- 历史问题：<编号与复测安排，或无>
- 缺失前置：<具体缺口，或无>
- 产物：<e2e-plan.json 的实际引用>
~~~

**产物：**e2e-plan.json，必须能被约定脚本解析；有缺口时保留明确的缺口记录。

**checklistJson**

~~~json
[
  {"id":"scope-recorded","text":"已记录验收范围、版本与环境，未知项明确列出"},
  {"id":"plan-produced","text":"选集、需求映射和前置缺口已写入 e2e-plan.json"},
  {"id":"plan-comment","text":"已按固定模板发布计划评论"}
]
~~~

**gatePolicyJson**

~~~json
{
  "checklistRequired": true,
  "evidenceRequired": true,
  "requiredArtifacts": [
    "evidence/e2e-plan.json"
  ]
}
~~~

**契约核对：**计划写在本次输出目录的 evidence/e2e-plan.json，完成引用与 requiredArtifacts 同为 evidence/e2e-plan.json。它们不带输出根目录，不缩写成 e2e-plan.json，也不加 ./。只配置 evidenceRequired 仍是合法组合，但不能锁定这份关键计划，因此本例采用精确文件校验；计划内容是否符合测试脚本结构，仍由真实解析与执行验证负责。

### E2E-2：执行并形成验收结论

**指令**

~~~markdown
读取 e2e-plan.json，核对实际版本与环境，必要前置不满足时记录 BLOCKED，不启动不可信的测试。
前置满足时完成计划内测试资产维护，从实际输入或已验收清单定位计划文件，在测试仓库根目录执行 scripts/run-e2e.sh --plan <计划文件实际可读路径>，记录全部必需场景的实际结果。
只修改测试资产且不降低断言；测试资产自身问题最多修复复测两轮，确认业务缺陷或环境阻塞后停止扩大排查并保留证据。
产出 qa-result.md，保存到本次输出目录的 evidence/qa-result.md，包含版本、环境、完整选集、逐场景结果、需求覆盖、日志引用、清理结果和稳定缺陷编号。
全部必需场景通过才给出 PASS，确认业务缺陷给出 FAIL，缺少前置或无法完成必要验证给出 BLOCKED，并分别写明修改要求或恢复条件。
~~~

**产物：**qa-result.md。缺陷项包含编号、复现入口、预期与实际、影响、证据和复测目标；混合存在缺陷和阻塞时均需记录，整体按 BLOCKED 路由并保留缺陷待办。

**checklistJson**

~~~json
[
  {"id":"results-accounted","text":"必需场景已逐项记录实际结果或未执行原因，没有遗漏"},
  {"id":"mobile-accounted","text":"涉及移动端的验收行为已记录结果或明确阻塞原因","allowNotApplicable":true,"notApplicableWhen":"权威需求和变更范围均不涉及移动端行为，且验收选集无需移动端场景"},
  {"id":"conclusion-supported","text":"PASS、FAIL 或 BLOCKED 结论与实际结果一致，问题和清理情况已记录"},
  {"id":"qa-report","text":"qa-result.md 已产出，实际证据及其引用已记录，无法取得的证据已列为缺口"}
]
~~~

**gatePolicyJson**

~~~json
{
  "checklistRequired": true,
  "evidenceRequired": true,
  "requiredArtifacts": [
    "evidence/qa-result.md"
  ]
}
~~~

这里检查的是完整且真实的评估，不是要求测试一定 PASS。浏览器缺失不满足移动端检查项的不适用条件；应记录阻塞证据。两轮是示例业务修复预算，不等于 Runtime retryBudget。

移动端项目不适用不会豁免 evidence/qa-result.md：报告仍需记录其依据以及其余场景的真实结果。FAIL/BLOCKED 也产出同一份报告，不创建虚假成功日志来通过文件门禁。

### E2E-3：汇报并交接

**指令**

~~~markdown
读取 e2e-plan.json 与 qa-result.md，核对选集、版本、结果和证据的一致性。
交接时提供 qa-result.md、e2e-plan.json 和已有代码交付记录，说明结论、分支与提交、稳定问题、恢复条件及接收者待办，不另建重复报告。
仅当版本、环境或验收范围变化，或发现新的证据矛盾时补充验证，不为整理报告重新运行全部测试。
按实际结论向唯一接收者请求交接，并记录请求结果。
发布固定汇总，交接未成功时如实说明，不宣称接收者已经开始执行。

交接规则：PASS 交指定真人验收负责人；FAIL 交 PRODUCT_DEV，要求保留分支和缺陷编号修复；BLOCKED 交指定真人环境负责人，说明需补齐的条件和已发现缺陷。

### E2E 验收汇总
- 结论：<PASS / FAIL / BLOCKED>
- 版本与环境：<实际值>
- 场景结果：<总数、通过、失败、未执行及不适用依据>
- 缺陷：<稳定编号、影响、修复要求与证据，或无>
- 阻塞与未验证范围：<具体内容，或无>
- 清理结果：<已清理内容、遗留资源与处理人，或不适用及原因>
- 交接材料：<qa-result.md、e2e-plan.json、代码交付记录和实际可访问证据>
- 交接：<目标、请求动作、实际请求结果>
~~~

**使用已有材料：**qa-result.md、e2e-plan.json 与代码交付记录，支持接收者验收、修复或解除阻塞；本步不要求新增文件。

**checklistJson**

~~~json
[
  {"id":"handoff-complete","text":"已明确交接结论、版本、问题、已有报告与证据，接收者待办清楚"},
  {"id":"route-matched","text":"已向匹配实际结论的唯一有效目标提交交接且请求已受理"},
  {"id":"summary-posted","text":"已按固定模板发布真实验收与交接汇总"}
]
~~~

**gatePolicyJson**

~~~json
{
  "checklistRequired": true,
  "evidenceRequired": false
}
~~~

## 7.3 业务数据分析数字人

### 职责与准备

角色示例：`SALES_ANALYST`。根据确定口径分析销售数据，交付经审批的报告；不修改业务数据库，不把未知口径当作已确认事实。

准备条件：执行器可用 Python 3 标准库 csv 与 decimal，获准读取本任务的 `orders.csv` 与 `analysis-brief.md`；无需业务系统写权限。配置者核实 CSV 字段 `order_id`、`paid_at`、`status`、`paid_amount`、`refund_amount`、`currency` 存在。

示例口径：按说明文件给出的时区和左闭右开时间区间筛选支付时间；统计 PAID 和 REFUNDED 状态订单；净额为 paid_amount 减 refund_amount；每种货币单独汇总，不换汇。order_id 应唯一，金额用十进制定点计算。实际业务口径不同，应在配置时整体替换。

本流程交付终点是有效且经真人认可的分析，不接受用缺字段或未确认口径的报告替代成功结果。缺少前置时使用 askWhenUnclear 求助，条件满足后恢复。报告审批人使用工单创建人，需确认其是有效且具备所需权限的成员。

### DATA-1：核验数据与口径

**指令**

~~~markdown
读取 analysis-brief.md 与 orders.csv，确认分析问题、时区、时间区间、字段和允许读取的数据范围。
使用 Python 3 的 csv 模块检查字段、记录数、order_id 唯一性、状态取值、支付时间和金额格式，不把缺失金额替换成零。
核对净额按 paid_amount 减 refund_amount 计算，仅统计指定区间内 PAID 与 REFUNDED 订单，各货币分开汇总。
产出 data-profile.md，保存到本次输出目录的 evidence/data-profile.md，记录输入文件指纹、检查结果、口径和数据质量问题。
存在重复订单、无效金额、缺失字段或未确定口径时向工单负责人提问，等待真实答复和有效输入后继续。

### 分析输入核验
- 分析问题：<需要回答的业务问题>
- 数据范围：<文件指纹、记录数、时区与时间区间>
- 统计口径：<状态筛选、金额计算和货币处理>
- 质量检查：<实际检查结果>
- 待确认事项：<问题与所需决定，或无>
- 当前状态：<就绪 / 等待补充>
- 证据：<data-profile.md 的实际引用>

发布以上固定评论；等待期间更新事实，不将“等待补充”报告为核验通过。
~~~

**产物：**data-profile.md。出现阻塞时可以先写入真实问题，只有输入和口径满足要求才能完成该节点。

**checklistJson**

~~~json
[
  {"id":"input-valid","text":"字段、唯一性、时间和金额检查通过，影响结论的数据问题已解决"},
  {"id":"metric-defined","text":"业务问题、筛选范围与计算口径明确且无未决关键项"},
  {"id":"profile-produced","text":"data-profile.md 已记录实际输入指纹、口径和核验结果"},
  {"id":"intake-comment","text":"已按固定模板发布实际核验状态"}
]
~~~

**gatePolicyJson**

~~~json
{
  "checklistRequired": true,
  "evidenceRequired": true,
  "askWhenUnclear": true,
  "requiredArtifacts": [
    "evidence/data-profile.md"
  ]
}
~~~

### DATA-2：计算、解释与人工审批

**指令**

~~~markdown
读取 data-profile.md、analysis-brief.md 与 orders.csv，确认输入指纹与已核验的数据一致。
使用 Python 3 的 csv 与 decimal 按约定筛选订单，逐货币计算订单数、支付额、退款额和净额，将可复现的 analysis.py 与 metrics.csv 分别保存到本次输出目录的 deliverables/analysis.py 与 deliverables/metrics.csv。
将逐货币汇总与筛选后的明细合计核对，发现差异先定位并修正，不跨货币求总金额。
产出 analysis-report.md，保存到本次输出目录的 deliverables/analysis-report.md，逐项回答分析问题，区分数据事实、推断和局限，写明口径、数据范围、计算命令及复核结果。
材料准备完成后提交给工单创建人审批，说明需要其确认的结论与适用范围；未获批准不宣称结论已被接受，收到修改意见时修订并提供对应证据。

### 分析报告待确认
- 数据范围：<输入指纹、时间范围与货币>
- 核心结论：<事实与推断分别说明>
- 复核结果：<明细与汇总核对情况>
- 局限：<数据或方法边界，或无>
- 待确认内容：<需要审批人判断的结论与适用范围>
- 材料：<analysis-report.md、metrics.csv、analysis.py 的输出相对标识、实际链接与发布状态>

按以上固定模板发表评论，并在评论中给出审批所需的核心结论与待确认事项；新文件如实标记已生成待回收，评论不替代正式审批。
~~~

**产物：**analysis.py、metrics.csv、analysis-report.md。analysis.py 是该任务的业务计算产物，不是门禁脚本；门禁不重复执行完整分析。实际运行命令和输入参数写入报告，便于复核。

**checklistJson**

~~~json
[
  {"id":"calculation-verified","text":"按明确口径完成计算，明细与汇总核对一致"},
  {"id":"report-supported","text":"报告回答分析问题，事实、推断和局限有明确区分"},
  {"id":"analysis-artifacts","text":"analysis.py、metrics.csv 和 analysis-report.md 已产出并引用"},
  {"id":"approval-context","text":"已发布固定评论并提供审批所需材料"}
]
~~~

**gatePolicyJson**

~~~json
{
  "checklistRequired": true,
  "evidenceRequired": true,
  "askWhenUnclear": true,
  "humanApprovalRequired": true,
  "humanApprovers": {
    "includeCreator": true
  },
  "requiredArtifacts": [
    "deliverables/analysis.py",
    "deliverables/metrics.csv",
    "deliverables/analysis-report.md"
  ]
}
~~~

审批通过由真实审批机制校验，不在 checklist 中用自报“已审批”替代。拒绝或要求修改时保留意见并修订；因平台暂停而需要重新发起或恢复的，按实际支持的审批流程操作，不默认评论即可恢复。

正式审批由提交完成请求后的 Runtime 流程触发，不能在提交请求之前一直等待尚未发起的审批。本例的 deliverables/ 文件可以作为 evidenceRefs：evidenceRequired 不要求它们改放到 evidence/。审批人使用实际支持的材料入口；待处理链接尚未可读时，不谎报可读或让数字人无限等待。

### DATA-3：交付给真人决策负责人

**指令**

~~~markdown
读取 analysis-report.md、metrics.csv 与实际审批结果，确认报告和数据版本对应获批范围。
交付已有 analysis-report.md、metrics.csv 和 analysis.py，说明问题、口径、数据指纹、结论、适用限制和真实审批结果，不另建重复报告。
向本次任务明确指定的真人决策负责人请求交接，说明需要其作出的业务决定。
仅汇报实际交接状态，不把报告获批描述为业务决策已经执行。
按固定模板发布最终汇总，未知事项如实保留。

### 数据分析交付
- 问题与范围：<业务问题、数据与时间范围>
- 核心结论：<经审批的结论>
- 口径与局限：<适用条件和未覆盖范围>
- 审批：<实际审批人、结果及对应报告版本>
- 产物：<analysis-report.md、metrics.csv、analysis.py 的实际可用引用>
- 待办决策：<需要真人决定的具体事项>
- 交接：<实际成员、请求动作与请求状态>
~~~

**使用已有材料：**analysis-report.md、metrics.csv、analysis.py；接收真人结合真实审批结果与交接说明理解结论、适用范围和业务待办，本步不要求新增文件。

**checklistJson**

~~~json
[
  {"id":"approved-version","text":"交付材料与真实获批版本一致"},
  {"id":"analysis-handoff","text":"决策所需的已有报告、数据、复现材料和真实审批结果已明确，业务待办清楚"},
  {"id":"human-handoff","text":"向指定真人的交接请求已受理"},
  {"id":"analysis-summary","text":"已按固定模板发布交付汇总"}
]
~~~

**gatePolicyJson**

~~~json
{
  "checklistRequired": true,
  "evidenceRequired": false
}
~~~

## 7.4 只读运维诊断数字人

### 职责与准备

角色示例：`SERVICE_DIAGNOSER`。诊断 Kubernetes 服务异常，提供证据和处理建议；不执行修复或发布。

准备条件：执行器安装 kubectl；已绑定只读凭据；`incident-context.json` 包含明确的 context、namespace、deployment、pod、container、异常现象与观察时间窗；缺少目标时记录 BLOCKED，不能自行选择其他环境。

下述 `<context>` 等参数来自该文件，执行前替换为已核实值，不把占位符作为字面参数。命令仅查询已授权的目标，不读取 Secret；日志进入报告前移除不必要的凭据和个人信息。

| 结果 | 唯一去向 | 接收者动作 |
| --- | --- | --- |
| ACTION_NEEDED | 本次任务明确指定的真人运维负责人 | 读取 diagnosis-report.md，决定处理方案与实施授权。 |
| NO_ISSUE_OBSERVED | 本次任务明确指定的真人工单负责人 | 核对观察范围，决定验收或补充异常线索。 |
| BLOCKED | 本次任务明确指定的真人环境负责人 | 补齐目标、访问条件或关键证据。 |

### OPS-1：采集证据并形成诊断

**指令**

~~~markdown
读取 incident-context.json，核实 context、namespace、deployment、pod、container 与异常时间窗，不猜测缺失目标。
按下列只读命令采集目标状态、事件和最近日志，记录执行时间、命令、退出码与证据。
围绕已报告异常比较副本状态、重启情况、事件和日志，同一暂时性查询失败最多重试一次，权限拒绝或目标不明确时停止该查询。
产出 diagnosis-report.md，保存到本次输出目录的 evidence/diagnosis-report.md，区分已确认事实、待验证原因与无法获得的信息，给出处理建议和验证方法。
发现需处理的问题给出 ACTION_NEEDED，观察范围内未发现异常给出 NO_ISSUE_OBSERVED，关键证据不可获得给出 BLOCKED，不执行任何修复操作。

操作入口：
- kubectl --context <context> -n <namespace> get deployment <deployment> -o json
- kubectl --context <context> -n <namespace> get pod <pod> -o json
- kubectl --context <context> -n <namespace> get events --field-selector involvedObject.name=<pod> --sort-by=.metadata.creationTimestamp
- kubectl --context <context> -n <namespace> logs <pod> -c <container> --since=30m --tail=200

### 运维诊断结果
- 目标与时间：<已核实的环境、资源和实际观察时间窗>
- 结论：<ACTION_NEEDED / NO_ISSUE_OBSERVED / BLOCKED>
- 关键证据：<实际状态、事件、日志与可访问引用>
- 原因判断：<已证实原因与待验证假设分别列出>
- 缺口：<缺少证据、访问条件或未覆盖时间，或无>
- 建议动作：<需要负责人决定的操作及其验证方法>
- 实际变更：<未执行变更>

按以上固定模板发表评论，证据只覆盖最近 30 分钟日志时明确这一限制；历史异常不可复核时不宣称系统正常。
~~~

**产物：**diagnosis-report.md 和必要的脱敏证据。该示例的 30 分钟和 200 行是诊断范围约定，用户需要不同时间窗时应替换查询参数及报告口径。

**checklistJson**

~~~json
[
  {"id":"target-accounted","text":"诊断目标与观察范围已核实，不能核实的内容已明确列为缺口"},
  {"id":"queries-accounted","text":"已记录只读查询结果或无法执行的具体原因"},
  {"id":"diagnosis-supported","text":"结论、事实、假设和局限区分清楚，没有把证据缺失当作正常"},
  {"id":"diagnosis-visible","text":"diagnosis-report.md 已产出，固定诊断评论已发布"}
]
~~~

**gatePolicyJson**

~~~json
{
  "checklistRequired": true,
  "evidenceRequired": true,
  "requiredArtifacts": [
    "evidence/diagnosis-report.md"
  ]
}
~~~

诊断交付不要求“故障已恢复”。凭据或目标缺失属于 BLOCKED，不能因为查不到异常就给出 NO_ISSUE_OBSERVED。

### OPS-2：交付处理建议并交接真人

**指令**

~~~markdown
读取 diagnosis-report.md，确认诊断结论、证据和观察边界一致。
交付已有 diagnosis-report.md 与相关证据，说明目标、诊断结论、未决事项、建议动作及其验证和恢复考虑，不另建重复报告。
按结论向唯一指定真人请求交接，写清需要其补充信息、决定方案或安排实施的具体事项。
交接材料保留可访问证据，不把建议描述为已执行操作，也不承诺故障已恢复。
发布固定汇总并记录真实交接结果，请求未成功时保留材料并报告实际错误。

交接规则：ACTION_NEEDED 交指定真人运维负责人；NO_ISSUE_OBSERVED 交指定真人工单负责人；BLOCKED 交指定真人环境负责人。

### 运维诊断交付
- 目标与范围：<资源、异常和观察时间窗>
- 结论：<诊断结论及依据>
- 需处理事项：<建议动作、优先级与待确认假设，或无>
- 验证与恢复考虑：<建议实施后如何判断效果、失败时需考虑什么>
- 未完成事项：<证据缺口或未验证范围，或无>
- 材料：<diagnosis-report.md 与实际可访问证据>
- 交接：<指定成员、请求动作与实际交接状态>
~~~

**使用已有材料：**diagnosis-report.md 与相关证据；接收真人读取后决定是否实施修复，本步不要求新增文件。本示例不包含自动修复路径，因此不需要为每次只读查询增加人工审批。如果要扩展为执行变更，应另行定义变更计划、授权审批、执行与验证节点，不能把交接评论当作实施授权。

**checklistJson**

~~~json
[
  {"id":"diagnosis-handoff","text":"已明确 diagnosis-report.md、实际证据、建议、缺口及接收者待办"},
  {"id":"owner-resolved","text":"结论对应的真人身份明确，交接请求已受理"},
  {"id":"ops-summary","text":"已按固定模板发布真实交付汇总"}
]
~~~

**gatePolicyJson**

~~~json
{
  "checklistRequired": true,
  "evidenceRequired": false
}
~~~

## 7.5 配置后的最小验证

将示例改写为客户配置后，先检查指令、checklist、门禁和任务级产物要求是否一致，再用授权的小任务试跑：

| 类型 | 成功路径 | 还需验证的路径 |
| --- | --- | --- |
| E2E 验收 | 完整选集通过，真人读到版本、报告与证据。 | 有效 FAIL 能打回开发；BLOCKED 能交指定真人；真实不适用不会被当成环境失败的替代。 |
| 数据分析 | 数据检查、计算复核、真实审批与交接完成。 | 缺字段时等待补齐；审批拒绝不能继续交付为已批准；修改后的报告不能沿用不匹配的审批。 |
| 运维诊断 | 指定目标的证据与建议可由真人接收。 | 无权限或目标缺失时如实 BLOCKED；未观察到异常不扩大为“系统正常”；全程没有执行变更。 |

静态配置校验通过不等于这些执行路径已经验证。记录实际试跑结果与未验证范围，不因示例完整就承诺首次任务一定成功。
