package com.aliyun.autowonder.user.origin.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * 自助注册用户分页结果：{@code total} 是当前筛选条件下的总数（分页器口径）。
 */
@Getter
@Setter
public class RegisteredUserPageVO {
    private int pageNum;
    private int pageSize;
    private long total;
    private List<RegisteredUserVO> list = new ArrayList<>();
}