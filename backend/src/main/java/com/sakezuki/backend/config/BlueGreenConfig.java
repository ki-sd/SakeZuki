package com.sakezuki.backend.config;

import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.support.GenericConversionService;
import org.springframework.core.serializer.support.SerializingConverter;
import org.springframework.session.jdbc.config.annotation.web.http.EnableJdbcHttpSession;
import org.springframework.session.web.http.DefaultCookieSerializer;
import org.springframework.session.web.http.SessionRepositoryFilter;

import javax.sql.DataSource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.concurrent.Semaphore;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "sakezuki.blue-green.enabled", havingValue = "true")
@EnableJdbcHttpSession(maxInactiveIntervalInSeconds = 600)
public class BlueGreenConfig {
    @Bean
    FlywayMigrationStrategy validateOnly() {
        return flyway -> {
            flyway.validate();
            if (flyway.info().pending().length != 0 || Arrays.stream(flyway.info().all())
                    .anyMatch(info -> info.getState().name().startsWith("FUTURE_"))) {
                throw new IllegalStateException("Blue/Green requires identical applied migrations");
            }
        };
    }

    @Bean
    DefaultCookieSerializer cookieSerializer(@Value("${auth.secure-cookies}") boolean secure) {
        var cookie = new DefaultCookieSerializer();
        cookie.setCookieName("JSESSIONID");
        cookie.setCookiePath("/");
        cookie.setUseBase64Encoding(false);
        cookie.setUseHttpOnlyCookie(true);
        cookie.setUseSecureCookie(secure);
        cookie.setSameSite("Lax");
        return cookie;
    }

    @Bean
    GenericConversionService springSessionConversionService() {
        var conversion = new GenericConversionService();
        conversion.addConverter(Object.class, byte[].class, new SerializingConverter());
        conversion.addConverter(byte[].class, Object.class, bytes -> {
            try (var input = new ObjectInputStream(new ByteArrayInputStream(bytes))) {
                input.setObjectInputFilter(ObjectInputFilter.Config.createFilter(
                        "maxdepth=32;maxrefs=4096;maxbytes=131072;java.base/*;org.springframework.security.**;"
                                + "com.sakezuki.backend.security.oauth.SocialLoginState;"
                                + "com.sakezuki.backend.security.oauth.SocialSignupDTO;!*"));
                return input.readObject();
            } catch (IOException | ClassNotFoundException failure) {
                throw new IllegalArgumentException("Invalid shared session data", failure);
            }
        });
        return conversion;
    }

    @Bean
    FilterRegistrationBean<Filter> sharedAuthSessionLock(DataSource source) {
        // Leave connections available for session writes and application queries.
        var parallelSessions = new Semaphore(4);
        Filter filter = (request, response, chain) -> {
            var http = (HttpServletRequest) request;
            var cookies = http.getCookies();
            String session = cookies == null ? "" : Arrays.stream(cookies)
                    .filter(cookie -> "JSESSIONID".equals(cookie.getName()))
                    .map(jakarta.servlet.http.Cookie::getValue)
                    .filter(id -> id.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
                    .findFirst().orElse("");
            if (session.isEmpty()) {
                chain.doFilter(request, response);
                return;
            }
            if (!parallelSessions.tryAcquire()) {
                ((HttpServletResponse) response).sendError(503);
                return;
            }
            // Run outside SessionRepositoryFilter so the DB lock covers its final session write.
            try (var lock = new MysqlNamedLock(source, "sakezuki-auth:" + session, 5)) {
                if (lock.acquired()) chain.doFilter(request, response);
                else ((HttpServletResponse) response).sendError(503);
            } catch (SQLException failure) {
                if (!response.isCommitted()) ((HttpServletResponse) response).sendError(503);
                else throw new jakarta.servlet.ServletException("Shared session lock unavailable", failure);
            } finally {
                parallelSessions.release();
            }
        };
        var registration = new FilterRegistrationBean<>(filter);
        registration.setOrder(SessionRepositoryFilter.DEFAULT_ORDER - 1);
        registration.addUrlPatterns("/api/auth/*", "/oauth2/*", "/login/oauth2/*");
        return registration;
    }
}
