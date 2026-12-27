package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.im.PlatformImChannelConfigService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.stereotype.Component;

import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * Guards the defect that blocked the E2E application start: a component with more than one
 * unannotated constructor makes Spring 2.7 look for a no-arg constructor and fail the whole
 * context refresh. Unit tests that call {@code new} directly cannot see it, so this test boots a
 * real Spring context for the outbound dispatcher and statically checks every Spring component this
 * delivery adds or changes.
 */
class WecomSpringWiringTest {

    @Test
    void theOutboundDispatcherStartsInARealSpringContext() {
        new ApplicationContextRunner()
                .withBean(PlatformImChannelConfigService.class,
                        () -> mock(PlatformImChannelConfigService.class))
                .withBean(WecomLongConnectionClientManager.class,
                        () -> mock(WecomLongConnectionClientManager.class))
                .withBean(WecomOutboundQueue.class, () -> mock(WecomOutboundQueue.class))
                .withBean(WecomOutboundDispatcher.class)
                .run(context -> {
                    assertNull(context.getStartupFailure(),
                            () -> "context failed to start: " + context.getStartupFailure());
                    assertNotNull(context.getBean(WecomOutboundDispatcher.class));
                });
    }

    @Test
    void everyDeliveredComponentHasAnUnambiguousInjectionConstructor() {
        ClassPathScanningCandidateComponentProvider scanner =
                new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Component.class));
        for (String root : List.of("com.aliyun.autowonder.integration",
                "com.aliyun.autowonder.im")) {
            Set<BeanDefinition> components = scanner.findCandidateComponents(root);
            assertFalse(components.isEmpty(), "expected Spring components under " + root);
            assertInjectionIsUnambiguous(root, components);
        }
    }

    private static void assertInjectionIsUnambiguous(String root, Set<BeanDefinition> components) {
        for (BeanDefinition definition : components) {
            Class<?> type = load(definition.getBeanClassName());
            if (Modifier.isAbstract(type.getModifiers())) {
                continue;
            }
            Constructor<?>[] constructors = Arrays.stream(type.getDeclaredConstructors())
                    .filter(constructor -> !constructor.isSynthetic())
                    .toArray(Constructor<?>[]::new);
            boolean autowired = Arrays.stream(constructors)
                    .anyMatch(constructor -> constructor.isAnnotationPresent(Autowired.class));
            boolean noArg = Arrays.stream(constructors)
                    .anyMatch(constructor -> constructor.getParameterCount() == 0);
            assertTrue(constructors.length == 1 || autowired || noArg,
                    root + " " + type.getSimpleName() + " has multiple unannotated constructors;"
                            + " Spring 2.7 then looks for a no-arg constructor and fails the context"
                            + " refresh");
        }
    }

    private static Class<?> load(String className) {
        try {
            return Class.forName(className);
        } catch (ClassNotFoundException e) {
            throw new AssertionError("cannot load " + className, e);
        }
    }
}