package com.aliyun.autowonder.user.origin;

import com.aliyun.autowonder.auth.directory.DirectorySourceDO;
import com.aliyun.autowonder.auth.directory.DirectorySourceDao;
import com.aliyun.autowonder.auth.directory.DirectoryUserLinkDO;
import com.aliyun.autowonder.auth.directory.DirectoryUserLinkDao;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.user.UserAccountStates;
import com.aliyun.autowonder.user.origin.dto.RegisteredUserPageVO;
import com.aliyun.autowonder.user.origin.dto.RegisteredUserVO;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 平台管理「按创建来源查看用户」：目前只暴露自助注册账号，用于回答“这些人是自己注册的
 * 还是目录同步来的”。已删除账号由平台用户管理页承载，这里恒返回空页。
 *
 * <p>筛选值保持与 {@code UserAdminService} 相同的字符串口径（NORMAL/DEACTIVATED/
 * PENDING_REVIEW/DELETED、USER/ADMIN、ALL=不过滤），但落库用 user 表的数值列。
 */
@Service
public class RegisteredUserAdminService {

    private static final int DEFAULT_PAGE = 1;
    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 100;

    private static final String FILTER_ALL = "ALL";
    private static final String TYPE_USER = "USER";
    private static final String TYPE_ADMIN = "ADMIN";
    /** user.status：1 停用/注销（UserAccountStates 只有 0/2 两个常用常量）。 */
    private static final int STATUS_DEACTIVATED = 1;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aliyun.autowonder.user.WorkspaceCreationPermissionService creationPermissionService;

    private final RegisteredUserDao registeredUserDao;
    private final DirectoryUserLinkDao directoryUserLinkDao;
    private final DirectorySourceDao directorySourceDao;

    public RegisteredUserAdminService(RegisteredUserDao registeredUserDao,
                                      DirectoryUserLinkDao directoryUserLinkDao,
                                      DirectorySourceDao directorySourceDao) {
        this.registeredUserDao = registeredUserDao;
        this.directoryUserLinkDao = directoryUserLinkDao;
        this.directorySourceDao = directorySourceDao;
    }

    public RegisteredUserPageVO page(String keyword, String status, String type,
                                     Integer page, Integer size) {
        return page(keyword, status, type, null, page, size);
    }

    public RegisteredUserPageVO page(String keyword, String status, String type,
                                     Boolean canCreateWorkspace, Integer page, Integer size) {
        int pageNum = page == null || page < DEFAULT_PAGE ? DEFAULT_PAGE : page;
        int pageSize = size == null ? DEFAULT_PAGE_SIZE : Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        String kw = trimToNull(keyword);
        String statusFilter = normalizeFilter(status);
        Integer statusValue = toStatusValue(statusFilter);
        Integer adminValue = toAdminValue(normalizeFilter(type));

        RegisteredUserPageVO result = new RegisteredUserPageVO();
        result.setPageNum(pageNum);
        result.setPageSize(pageSize);
        if (UserAccountStates.DELETED.equals(statusFilter)) {
            // 本列表恒带 is_deleted = 0，已删除账号不可能命中；直接返回空页而非改口径去查。
            return result;
        }

        int offset = (int) Math.min((long) (pageNum - 1) * pageSize, Integer.MAX_VALUE);
        boolean defaultAllowed = creationPermissionService != null && creationPermissionService.globalDefaultAllowed();
        result.setTotal(canCreateWorkspace == null
                ? registeredUserDao.count(kw, statusValue, adminValue)
                : registeredUserDao.countFiltered(kw, statusValue, adminValue, canCreateWorkspace, defaultAllowed));
        List<RegisteredUserRow> rows = canCreateWorkspace == null
                ? registeredUserDao.page(kw, statusValue, adminValue, offset, pageSize)
                : registeredUserDao.pageFiltered(kw, statusValue, adminValue, canCreateWorkspace, defaultAllowed, offset, pageSize);
        Map<Long, List<String>> managedSources = resolveManagedSources(rows);
        for (RegisteredUserRow row : rows) {
            RegisteredUserVO vo = new RegisteredUserVO();
            vo.setEmail(row.getEmail());
            vo.setStatus(UserAccountStates.statusOf(row));
            vo.setIsAdmin(Integer.valueOf(1).equals(row.getIsAdmin()));
            vo.setCanCreateWorkspace(creationPermissionService != null
                    && creationPermissionService.canCreate(row));
            vo.setId(row.getId());
            vo.setUsername(row.getUsername());
            vo.setNickname(row.getNickname());
            vo.setCreationOrigin(CreationOrigin.SELF_REGISTRATION.name());
            vo.setManagedSources(new ArrayList<>(
                    managedSources.getOrDefault(row.getId(), List.of())));
            result.getList().add(vo);
        }
        return result;
    }

    /** 一次批量查询有效来源映射 + 一次来源列表查询，按 sourceId 升序输出。 */
    private Map<Long, List<String>> resolveManagedSources(List<RegisteredUserRow> rows) {
        Map<Long, List<String>> result = new HashMap<>();
        Set<Long> userIds = new LinkedHashSet<>();
        for (RegisteredUserRow row : rows) {
            if (row != null && row.getId() != null) {
                userIds.add(row.getId());
            }
        }
        if (userIds.isEmpty()) {
            return result;
        }
        Map<Long, String> sourceNames = new HashMap<>();
        List<DirectorySourceDO> sources = directorySourceDao.listAll();
        if (sources != null) {
            for (DirectorySourceDO source : sources) {
                if (source != null && source.getId() != null) {
                    sourceNames.put(source.getId(), source.getName());
                }
            }
        }
        Map<Long, Map<Long, String>> namesByUser = new HashMap<>();
        List<DirectoryUserLinkDO> links = directoryUserLinkDao.listActiveByUserIds(userIds);
        if (links != null) {
            for (DirectoryUserLinkDO link : links) {
                if (link == null || link.getUserId() == null || link.getSourceId() == null) {
                    continue;
                }
                String sourceName = sourceNames.get(link.getSourceId());
                if (sourceName == null) {
                    continue;
                }
                namesByUser.computeIfAbsent(link.getUserId(), key -> new TreeMap<>())
                        .put(link.getSourceId(), sourceName);
            }
        }
        namesByUser.forEach((userId, names) -> result.put(userId, new ArrayList<>(names.values())));
        return result;
    }

    /** ALL 与空值等价于不过滤；DELETED 单独由调用方处理。 */
    private static String normalizeFilter(String value) {
        String trimmed = trimToNull(value);
        if (trimmed == null || FILTER_ALL.equalsIgnoreCase(trimmed)) {
            return null;
        }
        return trimmed.toUpperCase(Locale.ROOT);
    }

    private static Integer toStatusValue(String statusFilter) {
        if (statusFilter == null || UserAccountStates.DELETED.equals(statusFilter)) {
            return null;
        }
        if (UserAccountStates.NORMAL.equals(statusFilter)) {
            return UserAccountStates.STATUS_NORMAL;
        }
        if (UserAccountStates.DEACTIVATED.equals(statusFilter)) {
            return STATUS_DEACTIVATED;
        }
        if (UserAccountStates.PENDING_REVIEW.equals(statusFilter)) {
            return UserAccountStates.STATUS_PENDING_REVIEW;
        }
        throw new BizException(ErrorCode.PARAM_INVALID);
    }

    private static Integer toAdminValue(String typeFilter) {
        if (typeFilter == null) {
            return null;
        }
        if (TYPE_USER.equals(typeFilter)) {
            return 0;
        }
        if (TYPE_ADMIN.equals(typeFilter)) {
            return 1;
        }
        throw new BizException(ErrorCode.PARAM_INVALID);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}