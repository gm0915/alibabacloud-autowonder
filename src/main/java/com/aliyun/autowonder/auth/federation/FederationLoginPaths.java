package com.aliyun.autowonder.auth.federation;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 「可用企业登录路径」的唯一判定口径：连接启用且所属 IdP 也启用，登录页才会展示并自动发起。
 * 登录策略防锁校验与连接/IdP 停用校验共用，避免两处口径漂移。
 */
final class FederationLoginPaths {
    static final int ENABLED = 1;

    private FederationLoginPaths() {
    }

    /**
     * 除指定连接或 IdP 之外，是否仍存在至少一条可用登录路径。
     * 两个排除参数都为 null 时即「当前是否存在可用登录路径」。
     */
    static boolean hasUsable(FederationConnectionDao connectionDao, FederationIdpDao idpDao,
                             Long excludingConnectionId, Long excludingIdpId) {
        Map<Long, FederationIdpDO> idps = new HashMap<>();
        for (FederationIdpDO idp : nullToEmpty(idpDao.listAll())) {
            idps.put(idp.getId(), idp);
        }
        for (FederationConnectionDO connection : nullToEmpty(connectionDao.listByEnabled(ENABLED))) {
            if (excludingConnectionId != null && excludingConnectionId.equals(connection.getId())) {
                continue;
            }
            if (excludingIdpId != null && excludingIdpId.equals(connection.getIdpId())) {
                continue;
            }
            FederationIdpDO idp = idps.get(connection.getIdpId());
            if (idp != null && Integer.valueOf(ENABLED).equals(idp.getEnabled())) {
                return true;
            }
        }
        return false;
    }

    private static <T> List<T> nullToEmpty(List<T> values) {
        return values == null ? List.of() : values;
    }
}