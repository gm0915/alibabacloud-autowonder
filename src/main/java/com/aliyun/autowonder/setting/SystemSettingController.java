package com.aliyun.autowonder.setting;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.context.AutoWonderContext;
import com.aliyun.autowonder.access.WorkspaceAccessLevel;
import com.aliyun.autowonder.access.RequireWorkspaceAccess;
import com.aliyun.autowonder.setting.dto.SettingVO;
import com.aliyun.autowonder.insights.workhours.InsightsWorkHoursService;
import com.aliyun.autowonder.setting.dto.UpdateSettingsRequest;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/settings")
@RequireWorkspaceAccess(value = WorkspaceAccessLevel.ADMIN, action = "管理系统设置", actionKey = "access.action.manage_system_settings")
public class SystemSettingController {

    private final SystemSettingService settingService;
    private final InsightsWorkHoursService workHoursService;

    public SystemSettingController(SystemSettingService settingService,
                                   InsightsWorkHoursService workHoursService) {
        this.settingService = settingService;
        this.workHoursService = workHoursService;
    }

    @GetMapping("/{group}")
    public Result<List<SettingVO>> listByGroup(@PathVariable("group") String group) {
        return Result.ok(settingService.listByGroup(group, currentWorkspaceId()));
    }

    @PutMapping("/{group}")
    public Result<Void> updateGroup(@PathVariable("group") String group,
                                     @RequestBody UpdateSettingsRequest req) {
        if (InsightsWorkHoursService.GROUP.equals(group)) {
            updateWorkHours(req);
            return Result.ok(null);
        }
        settingService.updateGroup(group, req, currentWorkspaceId(), currentUserId());
        return Result.ok(null);
    }

    private void updateWorkHours(UpdateSettingsRequest req) {
        String start = null;
        String end = null;
        String timezone = null;
        if (req.getItems() != null) {
            for (UpdateSettingsRequest.SettingItem item : req.getItems()) {
                if (item == null) {
                    throw BizException.keyed(ErrorCode.PARAM_INVALID, "insights.work_hours_invalid",
                            new Object[]{"item"}, "Work hours setting item must not be null");
                }
                if (InsightsWorkHoursService.KEY_START.equals(item.getKey())) {
                    start = item.getValueJson();
                } else if (InsightsWorkHoursService.KEY_END.equals(item.getKey())) {
                    end = item.getValueJson();
                } else if (InsightsWorkHoursService.KEY_TIMEZONE.equals(item.getKey())) {
                    timezone = item.getValueJson();
                } else {
                    throw BizException.keyed(ErrorCode.PARAM_INVALID, "insights.work_hours_invalid",
                            new Object[]{item.getKey()}, "Unsupported work hours setting key: " + item.getKey());
                }
            }
        }
        workHoursService.updateWorkHours(currentWorkspaceId(), start, end, currentUserId(), "REST", timezone);
    }

    private long currentUserId() {
        Long uid = AutoWonderContext.get().getUserId();
        if (uid == null) { throw new BizException(ErrorCode.UNAUTHORIZED); }
        return uid;
    }

    private long currentWorkspaceId() {
        Long workspaceId = AutoWonderContext.get().getCurrentWorkspaceId();
        if (workspaceId == null) { throw new BizException(ErrorCode.WORKSPACE_NOT_MEMBER); }
        return workspaceId;
    }
}
