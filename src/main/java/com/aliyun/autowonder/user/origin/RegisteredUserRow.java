package com.aliyun.autowonder.user.origin;

import lombok.Getter;
import lombok.Setter;

/**
 * 自助注册用户列表行：只投影列表页需要的三列，明细由别的查询补齐。
 */
@Getter
@Setter
public class RegisteredUserRow extends com.aliyun.autowonder.user.UserDO {
}
