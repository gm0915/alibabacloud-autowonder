package com.aliyun.autowonder.storage;

import com.aliyun.autowonder.branding.PlatformBrandingService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.FileSystemResource;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class OssPresignConfigTest {
    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties({OssProperties.class, S3Properties.class})
    static class PropertiesConfig { }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfig.class, ObjectStorageConfig.class, LocalHttpObjectStorageController.class)
            .withBean(PlatformBrandingService.class, () -> mock(PlatformBrandingService.class))
            .withPropertyValues("oss.enabled=true", "oss.bucket=test-bucket", "s3.enabled=false", "local-object-storage.enabled=false", "oss.endpoint=oss-cn-beijing.aliyuncs.com",
                    "oss.access-key-id=test-source-id", "oss.access-key-secret=test-source-secret");

    @Test void enabledStsRequiresRoleArnAtStartup() {
        runner.withPropertyValues("oss.presign.sts.enabled=true").run(context -> {
            assertNotNull(context.getStartupFailure(), "enabled STS without role ARN must fail startup");
        });
    }

    @Test void missingAndDisabledStsPreserveOriginalSigning() {
        for (String enabled : new String[]{"", "oss.presign.sts.enabled=false"}) {
            var configured = enabled.isEmpty() ? runner : runner.withPropertyValues(enabled,
                    "oss.presign.sts.duration-seconds=1", "oss.presign.sts.endpoint=invalid");
            configured.run(context -> {
                assertNull(context.getStartupFailure());
                String url = context.getBean(ObjectStorage.class).presignGet("bucket/key", 600);
                assertTrue(url.contains("OSSAccessKeyId=test-source-id"));
                assertFalse(url.contains("security-token"));
            });
        }
    }

    @Test void enabledSelectsSeparatePresignerWithoutCallingStsAtStartup() {
        runner.withPropertyValues("oss.presign.sts.enabled=true", "oss.presign.sts.role-arn=acs:ram::123456789:role/test-presign")
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    var storage = context.getBean(ObjectStorage.class);
                    assertNotNull(org.springframework.test.util.ReflectionTestUtils.getField(storage, "stsPresigner"));
                    assertNull(org.springframework.test.util.ReflectionTestUtils.getField(storage, "publicClient"));
                    var settings = context.getBean(OssProperties.class).getPresign().getSts();
                    assertEquals("sts.aliyuncs.com", settings.getEndpoint());
                    assertEquals(7200, settings.getDurationSeconds());
                    assertEquals("autowonder-presign", settings.getRoleSessionName());
                });
    }

    @Test void enabledRejectsInvalidCredentialAndLifetimeSettings() {
        for (String invalid : new String[]{"oss.access-key-id=", "oss.access-key-secret=", "oss.presign.sts.duration-seconds=3600",
                "oss.presign.sts.duration-seconds=43201", "oss.presign.sts.role-session-name=", "oss.presign.sts.endpoint=https://sts.aliyuncs.com"}) {
            runner.withPropertyValues("oss.presign.sts.enabled=true", "oss.presign.sts.role-arn=acs:ram::123456789:role/test-presign", invalid)
                    .run(context -> assertNotNull(context.getStartupFailure(), invalid));
        }
    }

    @Test void communityPresigningRequiresExplicitOptInAndSupportsRollback() throws IOException {
        var environment = new MockEnvironment();
        var loader = new YamlPropertySourceLoader();
        for (String file : new String[]{"application-local.yml", "application.yml"}) {
            loader.load(file, new FileSystemResource("src/main/resources/" + file))
                    .forEach(environment.getPropertySources()::addLast);
        }
        var defaults = Binder.get(environment).bind("oss", OssProperties.class).get();
        assertTrue(defaults.isEnabled());
        assertFalse(defaults.getPresign().getSts().isEnabled());
        environment.setProperty("OSS_ACCESS_KEY_ID", "test-source-id");
        environment.setProperty("OSS_ACCESS_KEY_SECRET", "test-source-secret");
        environment.setProperty("OSS_PRESIGN_STS_ENABLED", "true");
        environment.setProperty("OSS_PRESIGN_STS_ROLE_ARN", "acs:ram::123456789:role/test-presign");
        var oss = Binder.get(environment).bind("oss", OssProperties.class).get();
        var sts = oss.getPresign().getSts();
        assertTrue(sts.isEnabled());
        assertEquals("acs:ram::123456789:role/test-presign", sts.getRoleArn());
        assertEquals(7200, sts.getDurationSeconds());
        assertEquals("sts.aliyuncs.com", sts.getEndpoint());
        sts.validate(oss.getAccessKeyId(), oss.getAccessKeySecret());
        environment.setProperty("OSS_PRESIGN_STS_ENABLED", "false");
        assertFalse(Binder.get(environment).bind("oss", OssProperties.class).get().getPresign().getSts().isEnabled());
    }

    @Test void localStorageRequiresDevelopmentProfileAndOptIn() {
        var local = runner.withPropertyValues("oss.enabled=false", "local-object-storage.enabled=true");
        local.run(context -> assertNotNull(context.getStartupFailure()));
        runner.withPropertyValues("spring.profiles.active=local-storage-dev", "oss.enabled=false")
                .run(context -> assertNotNull(context.getStartupFailure()));
        local.withPropertyValues("spring.profiles.active=local-storage-dev").run(context -> {
            assertNull(context.getStartupFailure());
            assertInstanceOf(LocalHttpObjectStorage.class, context.getBean(ObjectStorage.class));
            assertNotNull(context.getBean(LocalHttpObjectStorageController.class));
        });
        runner.withPropertyValues("local-object-storage.enabled=true").run(context -> {
            assertNull(context.getStartupFailure());
            assertInstanceOf(AliyunOssObjectStorage.class, context.getBean(ObjectStorage.class));
            assertTrue(context.getBeansOfType(LocalHttpObjectStorageController.class).isEmpty());
        });
    }

    @Test void developmentStorageRejectsBothRemoteBackends() {
        var enabled = runner.withPropertyValues("spring.profiles.active=local-storage-dev",
                "local-object-storage.enabled=true");
        enabled.run(context -> assertNotNull(context.getStartupFailure()));
        enabled.withPropertyValues("oss.enabled=false", "s3.enabled=true", "s3.endpoint=http://localhost:9000",
                        "s3.access-key-id=test-id", "s3.access-key-secret=test-secret")
                .run(context -> assertNotNull(context.getStartupFailure()));
    }

    @Test void documentedEnvironmentNamesResolveThroughApplicationYaml() {
        runner.withInitializer(context -> {
            try {
                var sources = new org.springframework.boot.env.YamlPropertySourceLoader().load("application",
                        new FileSystemResource("src/main/resources/application.yml"));
                sources.forEach(source -> context.getEnvironment().getPropertySources().addLast(source));
                context.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource("sts-env", java.util.Map.of(
                        "OSS_PRESIGN_STS_ENABLED", "true",
                        "OSS_PRESIGN_STS_ROLE_ARN", "acs:ram::123456789:role/test-presign",
                        "OSS_PRESIGN_STS_ROLE_SESSION_NAME", "test-session",
                        "OSS_PRESIGN_STS_DURATION_SECONDS", "10800",
                        "OSS_PRESIGN_STS_ENDPOINT", "sts.aliyuncs.com")));
            } catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
        }).run(context -> {
            assertNull(context.getStartupFailure());
            var settings = context.getBean(OssProperties.class).getPresign().getSts();
            assertTrue(settings.isEnabled()); assertEquals("acs:ram::123456789:role/test-presign", settings.getRoleArn());
            assertEquals("test-session", settings.getRoleSessionName()); assertEquals(10800, settings.getDurationSeconds());
            assertEquals("sts.aliyuncs.com", settings.getEndpoint());
        });
    }
}
