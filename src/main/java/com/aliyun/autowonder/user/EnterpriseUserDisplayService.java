package com.aliyun.autowonder.user;

import com.aliyun.autowonder.auth.federation.FederatedIdentityDO;
import com.aliyun.autowonder.auth.federation.FederatedIdentityDao;
import com.aliyun.autowonder.json.JSON;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** 管理界面的企业资料投影；原始账号及其本地恢复邮箱保持不变。 */
@Service
public class EnterpriseUserDisplayService {
    private final EnterpriseUserDisplayDao profiles;
    private final FederatedIdentityDao identities;
    private final UserDao users;

    public EnterpriseUserDisplayService(EnterpriseUserDisplayDao profiles,
                                        FederatedIdentityDao identities, UserDao users) {
        this.profiles = profiles;
        this.identities = identities;
        this.users = users;
    }

    public record Display(String username, String email, boolean enterpriseIdentity) {}

    public static Display local(UserDO user) {
        boolean deleted = UserAccountStates.isDeleted(user);
        return new Display(deleted ? user.getDeletedUsername() : user.getUsername(),
                deleted ? user.getDeletedEmail() : user.getEmail(), false);
    }

    public Map<Long, Display> resolve(Collection<UserDO> accounts) {
        Map<Long, Display> result = new HashMap<>();
        List<Long> ids = accounts.stream().filter(u -> !UserAccountStates.isDeleted(u))
                .map(UserDO::getId).distinct().toList();
        if (ids.isEmpty()) {
            accounts.forEach(user -> result.put(user.getId(), local(user)));
            return result;
        }
        Map<Long, List<EnterpriseUserDisplayDao.DirectoryProfile>> directories = new HashMap<>();
        for (var row : profiles.directoryProfiles(ids))
            directories.computeIfAbsent(row.getUserId(), ignored -> new ArrayList<>()).add(row);
        Map<Long, List<FederatedIdentityDO>> bindings = new HashMap<>();
        for (var row : identities.listByUsers(ids))
            bindings.computeIfAbsent(row.getUserId(), ignored -> new ArrayList<>()).add(row);
        for (UserDO user : accounts) {
            var directory = directories.getOrDefault(user.getId(), List.of());
            var sso = bindings.getOrDefault(user.getId(), List.of());
            if (UserAccountStates.isDeleted(user) || directory.isEmpty() && sso.isEmpty()) {
                result.put(user.getId(), local(user));
                continue;
            }
            String username = directory.isEmpty()
                    ? unique(sso.stream().map(FederatedIdentityDO::getExternalUsername).toList())
                    : directoryUsername(directory);
            String email = text(user.getEnterpriseEmail());
            if (email == null && directory.isEmpty())
                email = unique(sso.stream().map(FederatedIdentityDO::getEmail).toList());
            result.put(user.getId(), new Display(username == null ? user.getUsername() : username, email, true));
        }
        return result;
    }

    public List<Long> searchUserIds(String keyword) {
        String value = text(keyword);
        if (value == null) return List.of();
        List<Long> ids = profiles.candidateUserIds(value);
        if (ids.isEmpty()) return List.of();
        List<UserDO> candidates = users.listByIdsIncludingDeleted(ids);
        Map<Long, Display> displays = resolve(candidates);
        String normalized = value.toLowerCase(Locale.ROOT);
        return candidates.stream().filter(user -> {
            Display display = displays.get(user.getId());
            return display.enterpriseIdentity()
                    && (contains(display.username(), normalized) || contains(display.email(), normalized));
        }).map(UserDO::getId).toList();
    }

    private static String directoryUsername(List<EnterpriseUserDisplayDao.DirectoryProfile> rows) {
        // 先遵循已有资料投影的归属；没有归属时才按来源优先级决议，同级异值保持冲突。
        Long owner = rows.getFirst().getNicknameSourceId();
        if (owner == null) owner = rows.getFirst().getEmailSourceId();
        for (var row : rows) {
            if (Objects.equals(owner, row.getSourceId())) {
                return externalUsername(row);
            }
        }
        int highest = Integer.MIN_VALUE;
        List<String> values = new ArrayList<>();
        for (var row : rows) {
            String value = externalUsername(row);
            if (value == null) continue;
            Object configured = object(row.getConfigJson()).get("attributePriority");
            int priority = configured instanceof Number number ? number.intValue() : 0;
            if (priority > highest) {
                highest = priority;
                values.clear();
            }
            if (priority == highest) values.add(value);
        }
        return unique(values);
    }

    private static String externalUsername(EnterpriseUserDisplayDao.DirectoryProfile row) {
        Map<String, Object> raw = object(row.getAttributesJson());
        List<String> paths = switch (row.getSourceType()) {
            case "LDAP" -> List.of("uid");
            case "AD" -> List.of("sAMAccountName", "userPrincipalName");
            case "SCIM" -> List.of("userName");
            case "DINGTALK", "WECOM", "FEISHU" -> List.of("userName", "username", "loginName");
            default -> List.of();
        };
        for (String path : paths) {
            Object value = raw.entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase(path))
                    .map(Map.Entry::getValue).filter(Objects::nonNull).findFirst().orElse(null);
            if (value instanceof Collection<?> collection)
                value = collection.size() == 1 ? collection.iterator().next() : null;
            String username = value instanceof String string ? text(string) : null;
            if (username != null && username.length() <= 256
                    && username.chars().noneMatch(Character::isISOControl)) return username;
        }
        return null;
    }

    private static Map<String, Object> object(String json) {
        if (json == null) return Map.of();
        try {
            var value = JSON.parseObject(json);
            return value == null ? Map.of() : value;
        } catch (RuntimeException ignored) {
            return Map.of();
        }
    }

    private static String unique(List<String> values) {
        List<String> distinct = values.stream().map(EnterpriseUserDisplayService::text)
                .filter(Objects::nonNull).distinct().toList();
        return distinct.size() == 1 ? distinct.getFirst() : null;
    }

    private static String text(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static boolean contains(String value, String keyword) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(keyword);
    }
}
