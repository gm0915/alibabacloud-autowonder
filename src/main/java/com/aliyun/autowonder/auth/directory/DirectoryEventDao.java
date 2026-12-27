package com.aliyun.autowonder.auth.directory;

import org.apache.ibatis.annotations.*;

import java.util.List;

@Mapper
public interface DirectoryEventDao {
    @Update(
            "UPDATE directory_event SET"
                + " status='RETRY',attempts=GREATEST(0,attempts-1),next_attempt_at=#{next} WHERE"
                + " id=#{id}")
    int deferUntil(@Param("id") Long id, @Param("next") java.util.Date next);

    @Select(
            "SELECT"
                + " id,source_id,credential_version,event_id,event_type,external_id,status,attempts,next_attempt_at,created_at"
                + " FROM directory_event WHERE source_id=#{id} ORDER BY id DESC LIMIT 100")
    java.util.List<java.util.Map<String, Object>> list(@Param("id") Long source);

    @Select("SELECT * FROM directory_event WHERE source_id=#{source} AND id=#{id}")
    DirectoryEventDO find(@Param("source") Long source, @Param("id") Long id);

    @Update(
            "UPDATE directory_event SET"
                    + " status='PENDING',attempts=0,next_attempt_at=CURRENT_TIMESTAMP(3) WHERE"
                    + " source_id=#{source} AND id=#{id} AND status IN ('DLQ','RETRY')")
    int retry(@Param("source") Long source, @Param("id") Long id);

    @Update(
            "UPDATE directory_event SET"
                + " status='RETRY',attempts=GREATEST(0,attempts-1),next_attempt_at=DATE_ADD(CURRENT_TIMESTAMP(3),INTERVAL"
                + " 30 SECOND) WHERE id=#{id}")
    int defer(@Param("id") Long id);

    @Select("SELECT * FROM directory_event_credential WHERE source_id=#{id}")
    DirectoryEventCredentialDO credential(@Param("id") Long source);

    @Insert(
            "INSERT INTO directory_event_credential(source_id,version,token_ref,encrypt_key_ref)"
                + " VALUES(#{sourceId},1,#{tokenRef},#{encryptKeyRef}) ON DUPLICATE KEY UPDATE"
                + " version=version+1,token_ref=VALUES(token_ref),encrypt_key_ref=VALUES(encrypt_key_ref)")
    int credentialSave(DirectoryEventCredentialDO row);

    @Update(
            "UPDATE directory_event_credential SET"
                    + " version=version+1,token_ref='',encrypt_key_ref='' WHERE source_id=#{id}")
    int revoke(@Param("id") Long source);

    @Insert(
            "INSERT IGNORE INTO"
                + " directory_event(source_id,credential_version,event_id,event_type,external_id,status)"
                + " VALUES(#{sourceId},#{credentialVersion},#{eventId},#{eventType},#{externalId},#{status})")
    int receive(DirectoryEventDO event);

    @Select(
            "SELECT * FROM directory_event WHERE status IN ('PENDING','RETRY') AND attempts<5 AND"
                    + " next_attempt_at<=CURRENT_TIMESTAMP(3) ORDER BY id LIMIT 100")
    List<DirectoryEventDO> pending();

    @Update(
            "UPDATE directory_event SET"
                + " status='PROCESSING',attempts=attempts+1,next_attempt_at=DATE_ADD(CURRENT_TIMESTAMP(3),INTERVAL"
                + " 5 MINUTE) WHERE id=#{id} AND status IN ('PENDING','RETRY')")
    int claim(@Param("id") Long id);

    @Update(
            "UPDATE directory_event SET"
                    + " status=#{status},next_attempt_at=DATE_ADD(CURRENT_TIMESTAMP(3),INTERVAL 1"
                    + " MINUTE) WHERE id=#{id}")
    int finish(@Param("id") Long id, @Param("status") String status);

    @Update(
            "UPDATE directory_event SET status='RETRY' WHERE status='PROCESSING' AND"
                    + " next_attempt_at<CURRENT_TIMESTAMP(3)")
    int recover();
}
