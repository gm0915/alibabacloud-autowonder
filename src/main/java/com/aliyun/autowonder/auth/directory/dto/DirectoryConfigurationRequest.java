package com.aliyun.autowonder.auth.directory.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.*;

@Getter
@Setter
public class DirectoryConfigurationRequest {
    private Long expectedVersion;
    private Map<String, Object> config;
    private List<Map<String, Object>> mappings;
    private String credential;
    private Boolean clearCredential;
}
