package com.aliyun.autowonder.insights;

import com.aliyun.autowonder.access.RequireWorkspaceAccess;
import com.aliyun.autowonder.access.WorkspaceAccessLevel;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.context.AutoWonderContext;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/insights/squad-delivery")
@RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_ONLY, action = "查看项目小队交付统计", actionKey = "access.action.view_project_squad_delivery_statistics")
public class SquadDeliveryController {
    private final SquadDeliveryService service;
    public SquadDeliveryController(SquadDeliveryService service) { this.service = service; }
    /** 小队表无统计区，不接受 work_type 参数。 */
    @GetMapping
    public Result<SquadDeliveryService.Report> get(@RequestParam(value="start_date", required=false) String start,
                                                    @RequestParam(value="end_date", required=false) String end) {
        Long workspace = AutoWonderContext.get().getCurrentWorkspaceId();
        if (workspace == null) throw new BizException(ErrorCode.WORKSPACE_NOT_MEMBER);
        return Result.ok(service.get(workspace, start, end));
    }
}
