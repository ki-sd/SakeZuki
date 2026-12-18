package com.sakezuki.backend.auth.withdrawal;

import java.time.Clock;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.support.SpringApplicationJsonEnvironmentPostProcessor;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;

import static org.junit.jupiter.api.Assertions.*;

class WithdrawalEnvironmentTests {
    private static final String KEY = Base64.getEncoder().encodeToString(new byte[32]);

    private WithdrawalPolicy bind(Map<String, Object> settings) throws Exception {
        // 실제 JVM의 환경변수 대신 합성 값과 운영 YAML의 동일한 바인딩 경로를 사용한다.
        var env = new StandardEnvironment();
        var sources = env.getPropertySources();
        sources.remove("systemProperties");
        var variables = new HashMap<>(settings);
        variables.put("MEMBER_INITIAL_BENEFIT_ENABLED", "true");
        variables.put("MEMBER_INITIAL_BENEFIT_CURRENT_KEY", "beta1");
        sources.replace("systemEnvironment", new SystemEnvironmentPropertySource("systemEnvironment", variables));
        new SpringApplicationJsonEnvironmentPostProcessor().postProcessEnvironment(env, new SpringApplication());
        new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yaml"))
                .forEach(sources::addLast);
        var policy = Binder.get(env).bind("member-cleanup", WithdrawalPolicy.class).get();
        assertTrue(policy.benefitEnabled());
        assertEquals("beta1", policy.currentKey());
        return policy;
    }

    @Test void splitPrefixDoesNotBindButExistingJsonRestoresKey() throws Exception {
        var settings = new HashMap<String, Object>();
        settings.put("MEMBER_CLEANUP_KEYS_BETA1", KEY);
        var missing = bind(settings);
        assertTrue(missing.keys().isEmpty());
        assertEquals("Current benefit key is missing", assertThrows(IllegalArgumentException.class,
                () -> new InitialBenefit(null, missing, Clock.systemUTC())).getMessage());

        settings.put("SPRING_APPLICATION_JSON",
                "{\"member-cleanup\":{\"keys\":{\"beta1\":\"" + KEY + "\",\"old\":\"" + KEY + "\"}}}");
        var restored = bind(settings);
        assertTrue(restored.keys().size() == 2 && KEY.equals(restored.keys().get("beta1")));
        new InitialBenefit(null, restored, Clock.systemUTC());
    }

    @Test void directMapBindingRemovesDashAndRejectsInvalidKeys() throws Exception {
        var direct = bind(Map.of("MEMBERCLEANUP_KEYS_BETA1", KEY));
        assertTrue(KEY.equals(direct.keys().get("beta1")));
        new InitialBenefit(null, direct, Clock.systemUTC());
        for (String value : new String[]{"!", "YQ=="}) {
            var invalid = bind(Map.of("MEMBERCLEANUP_KEYS_BETA1", value));
            assertThrows(IllegalArgumentException.class, () -> new InitialBenefit(null, invalid, Clock.systemUTC()));
        }
    }
}
