package com.safepath.backend.risk.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.servlet.autoconfigure.MultipartProperties;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mock.env.MockEnvironment;

class EventMediaUploadConfigurationTest {
    @Test
    void usesVoiceUploadDefaultsWhenNoSettingsAreProvided() {
        var config = new EventMediaUploadConfiguration().eventMediaMultipartConfig(
                new MultipartProperties(), new MockEnvironment());
        assertThat(config.getMaxFileSize()).isEqualTo(25L * 1024 * 1024);
        assertThat(config.getMaxRequestSize()).isEqualTo(26L * 1024 * 1024);
    }

    @Test
    void environmentOverrideTakesPrecedenceOverApplicationProperties() {
        var environment = new MockEnvironment();
        environment.getPropertySources().addLast(new MapPropertySource("applicationConfig", Map.of(
                "spring.servlet.multipart.max-file-size", "25MB",
                "spring.servlet.multipart.max-request-size", "26MB")));
        environment.getPropertySources().addFirst(new org.springframework.core.env.SystemEnvironmentPropertySource(
                "systemEnvironment", Map.of("SPRING_SERVLET_MULTIPART_MAX_REQUEST_SIZE", "27MB")));
        var properties = Binder.get(environment).bind("spring.servlet.multipart", MultipartProperties.class).get();
        var config = new EventMediaUploadConfiguration().eventMediaMultipartConfig(properties, environment);
        assertThat(config.getMaxFileSize()).isEqualTo(25L * 1024 * 1024);
        assertThat(config.getMaxRequestSize()).isEqualTo(27L * 1024 * 1024);
    }
}
