package com.aliyun.autowonder.user.origin;

import com.aliyun.autowonder.access.SystemAdminService;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.context.AutoWonderContext;
import com.aliyun.autowonder.user.origin.dto.RegisteredUserPageVO;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台管理「按创建来源查看用户」。全局平台能力，与 {@code UserAdminController} 一致：
 * 不走工作空间权限，每个接口先执行 {@link SystemAdminService} 校验。
 */
@RestController
@RequestMapping("/api/platform/users/by-origin")
public class UserOriginAdminController {

    private static final String ADMIN_ACTION = "查看用户创建来源";

    private final RegisteredUserAdminService registeredUserAdminService;
    private final SystemAdminService systemAdminService;

    public UserOriginAdminController(RegisteredUserAdminService registeredUserAdminService,
                                     SystemAdminService systemAdminService) {
        this.registeredUserAdminService = registeredUserAdminService;
        this.systemAdminService = systemAdminService;
    }

    /** 自助注册账号分页，筛选口径与平台用户管理一致。 */
    @GetMapping("/registered")
    public Result<RegisteredUserPageVO> registered(
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "type", required = false) String type,
            @RequestParam(value = "canCreateWorkspace", required = false) Boolean canCreateWorkspace,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "20") int size) {
        requireAdmin();
        return Result.ok(canCreateWorkspace == null
                ? registeredUserAdminService.page(keyword, status, type, page, size)
                : registeredUserAdminService.page(keyword, status, type, canCreateWorkspace, page, size));
    }

    private void requireAdmin() {
        systemAdminService.requireSystemAdmin(AutoWonderContext.get().getUserId(), ADMIN_ACTION);
    }
}