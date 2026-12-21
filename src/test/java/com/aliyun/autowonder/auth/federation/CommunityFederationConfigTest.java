package com.aliyun.autowonder.auth.federation;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.FileSystemResource;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CommunityFederationConfigTest {
    @Test
    void privateHostsAreOptInAndBoundSeparately() throws Exception {
        var env = new StandardEnvironment();
        var sources = env.getPropertySources();
        sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        new YamlPropertySourceLoader().load("defaults", new FileSystemResource("src/main/resources/application.yml"))
                .forEach(sources::addLast);
        var defaults = Binder.get(env).bind("autowonder.federation", FederationProperties.class).get();
        assertEquals(List.of(), defaults.getAllowedEndpointHosts());
        assertEquals(List.of(), defaults.getDirectoryAllowedHosts());
        sources.addFirst(new MapPropertySource("deployment", Map.of(
                "AUTOWONDER_FEDERATION_ALLOWED_ENDPOINT_HOSTS", "sso.example.org,id.example.org",
                "AUTOWONDER_FEDERATION_DIRECTORY_ALLOWED_HOSTS", "directory.example.org")));
        var configured = Binder.get(env).bind("autowonder.federation", FederationProperties.class).get();
        assertEquals(List.of("sso.example.org", "id.example.org"), configured.getAllowedEndpointHosts());
        assertEquals(List.of("directory.example.org"), configured.getDirectoryAllowedHosts());
    }
}
