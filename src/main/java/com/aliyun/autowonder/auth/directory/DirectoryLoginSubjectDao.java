package com.aliyun.autowonder.auth.directory;

import org.apache.ibatis.annotations.*;

@Mapper
public interface DirectoryLoginSubjectDao {
    @Select(
            "SELECT * FROM directory_login_subject WHERE connection_id=#{connection} AND"
                    + " issuer_hash=#{issuer} AND subject_hash=#{subject}")
    DirectoryLoginSubjectDO identity(
            @Param("connection") Long connection,
            @Param("issuer") String issuer,
            @Param("subject") String subject);

    @Select(
            "SELECT * FROM directory_login_subject WHERE source_id=#{source} AND"
                    + " user_external_id=#{external}")
    DirectoryLoginSubjectDO object(
            @Param("source") Long source, @Param("external") String external);

    @Insert(
            "INSERT INTO"
                + " directory_login_subject(source_id,connection_id,issuer,issuer_hash,subject,subject_hash,user_external_id,config_version)"
                + " VALUES(#{sourceId},#{connectionId},#{issuer},#{issuerHash},#{subject},#{subjectHash},#{userExternalId},#{configVersion})")
    int insert(DirectoryLoginSubjectDO row);

    @Select("SELECT COUNT(*) FROM directory_login_subject WHERE source_id=#{source}")
    long count(@Param("source") Long source);

    @Select(
            "SELECT COUNT(*) FROM directory_object WHERE source_id=#{source} AND"
                    + " object_type='USER'")
    long managed(@Param("source") Long source);

    @Update(
            "UPDATE directory_login_subject SET config_version=#{version} WHERE"
                    + " source_id=#{source}")
    int version(@Param("source") Long source, @Param("version") Long version);
}
