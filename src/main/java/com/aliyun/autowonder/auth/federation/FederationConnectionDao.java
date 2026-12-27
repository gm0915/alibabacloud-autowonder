package com.aliyun.autowonder.auth.federation;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface FederationConnectionDao {
    int insert(FederationConnectionDO connection);

    int update(FederationConnectionDO connection);

    int updateVersioned(FederationConnectionDO connection);

    int markLoginTested(@Param("id") Long id, @Param("authenticationVersion") Long authenticationVersion);

    @org.apache.ibatis.annotations.Insert("INSERT INTO federation_connection_audit(connection_id,actor_id,action,authentication_version) VALUES(#{id},#{actorId},#{action},#{authenticationVersion})")
    int recordAudit(@Param("id") Long id, @Param("actorId") Long actorId,
                    @Param("action") String action, @Param("authenticationVersion") Long authenticationVersion);

    FederationConnectionDO findById(@Param("id") Long id);

    FederationConnectionDO findByName(@Param("name") String name);

    List<FederationConnectionDO> listAll();

    List<FederationConnectionDO> listByEnabled(@Param("enabled") int enabled);

    long countByIdp(@Param("idpId") Long idpId);

    int deleteById(@Param("id") Long id);
}
