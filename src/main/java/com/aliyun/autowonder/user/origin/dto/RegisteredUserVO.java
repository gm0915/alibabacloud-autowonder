package com.aliyun.autowonder.user.origin.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.List;

/**
 * 自助注册用户列表行（按创建来源筛选的视图）。{@code creationOrigin} 恒为
 * {@code SELF_REGISTRATION}，{@code managedSources} 是该账号当前绑定的有效目录来源名称。
 */
@Getter
@Setter
public class RegisteredUserVO {
    private String email;
    private String status;
    private Boolean isAdmin;
    private Boolean canCreateWorkspace;
    private Long id;
    private String username;
    private String nickname;
    private String creationOrigin;
    private List<String> managedSources;
}