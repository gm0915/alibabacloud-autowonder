package com.aliyun.autowonder.user.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.List;

/** 邮箱验证码关闭时下发的平台管理员联系人；仅含名称与邮箱。 */
@Getter
@Setter
public class PasswordResetAdministratorContactsVO {
    private List<AdministratorContactVO> administratorContacts;
}