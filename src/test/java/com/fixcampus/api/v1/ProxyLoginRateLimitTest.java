package com.fixcampus.api.v1;

import java.io.IOException;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fixcampus.config.TrustedProxyConfig;
import jakarta.servlet.ServletException;
import org.apache.catalina.connector.Connector;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.core.StandardContext;
import org.apache.catalina.valves.RemoteIpValve;
import org.apache.catalina.valves.ValveBase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.web.ServerProperties;
import org.springframework.boot.autoconfigure.web.embedded.TomcatWebServerFactoryCustomizer;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.boot.autoconfigure.web.ServerProperties.ForwardHeadersStrategy.NATIVE;
import static org.springframework.boot.autoconfigure.web.ServerProperties.ForwardHeadersStrategy.NONE;

class ProxyLoginRateLimitTest {
    private static final String DEFAULT_PROXY = "10.249.250.2";
    private static final String SAME_BRIDGE_NON_PROXY = "10.249.250.129";
    private static final String CLIENT_A = "10.249.250.131";
    private static final String CLIENT_B = "10.249.250.132";
    private static final String STRATEGY_ENV = "SERVER_FORWARD_HEADERS_STRATEGY";
    private static final String TRUSTED_IP_ENV = "FIXCAMPUS_PROXY_TRUSTED_IP";
    private static final String COMPOSE_BACKEND_ENV = "services.backend.environment.";
    private static final String COMPOSE_WEB_IP = "services.web.networks.default.ipv4_address";

    private final ObjectMapper mapper = new ObjectMapper();
    private final ApiRateLimitFilter limit = new ApiRateLimitFilter(mapper,
            new ApiRateLimitFilter.Settings(true, 1, 60, 120, 60, 10000));

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", DEFAULT_PROXY})
    void defaultStrategyUsesSocketPeerForLoginQuota(String peer) throws Exception {
        assertThat(tomcat(Map.of(), NONE).getEngineValves()).isEmpty();
        assertThat(login(null, peer, "198.51.100.1", peer).getStatus()).isEqualTo(200);
        assertRateLimited(login(null, peer, "198.51.100.2", peer));
    }

    @Test
    void composeNativeStrategyTrustsOnlyConfiguredProxyAndSeparatesClients() throws Exception {
        var compose = new YamlPropertySourceLoader()
                .load("compose", new FileSystemResource("docker-compose.yml")).getFirst();
        String expectedExpr = "${FIXCAMPUS_PROXY_IP:-" + DEFAULT_PROXY + "}";
        assertThat(compose.getProperty(COMPOSE_WEB_IP)).isEqualTo(expectedExpr);
        assertThat(compose.getProperty(COMPOSE_BACKEND_ENV + TRUSTED_IP_ENV)).isEqualTo(expectedExpr);
        assertThat(compose.getProperty(COMPOSE_BACKEND_ENV + STRATEGY_ENV)).isEqualTo("native");

        var valve = nativeProxyValve(DEFAULT_PROXY);
        assertThat(login(valve, DEFAULT_PROXY, CLIENT_A, CLIENT_A).getStatus()).isEqualTo(200);
        assertRateLimited(login(valve, DEFAULT_PROXY, CLIENT_A, CLIENT_A));
        assertThat(login(valve, DEFAULT_PROXY, CLIENT_B, CLIENT_B).getStatus()).isEqualTo(200);

        assertThat(login(valve, SAME_BRIDGE_NON_PROXY, "198.51.100.1", SAME_BRIDGE_NON_PROXY).getStatus()).isEqualTo(200);
        assertRateLimited(login(valve, SAME_BRIDGE_NON_PROXY, "198.51.100.2", SAME_BRIDGE_NON_PROXY));

        String untrusted = "192.0.2.20";
        assertThat(login(valve, untrusted, "198.51.100.1", untrusted).getStatus()).isEqualTo(200);
        assertRateLimited(login(valve, untrusted, "198.51.100.2", untrusted));
    }

    @Test
    void customConfiguredProxyIpIsMatchedLiterallyAndRejectsOtherPeers() throws Exception {
        String customProxy = "10.250.9.2";
        var valve = nativeProxyValve(customProxy);

        assertThat(login(valve, customProxy, "10.250.9.131", "10.250.9.131").getStatus()).isEqualTo(200);
        assertThat(login(valve, DEFAULT_PROXY, "198.51.100.1", DEFAULT_PROXY).getStatus()).isEqualTo(200);
        assertRateLimited(login(valve, DEFAULT_PROXY, "198.51.100.2", DEFAULT_PROXY));

        assertThatThrownBy(() -> tomcat(Map.of(STRATEGY_ENV, "native", TRUSTED_IP_ENV, "10\\.250\\.9\\.2"), NATIVE))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> tomcat(Map.of(TRUSTED_IP_ENV, customProxy), NONE))
                .isInstanceOf(IllegalStateException.class);
    }

    private static RemoteIpValve nativeProxyValve(String proxyIp) {
        var valves = tomcat(Map.of(STRATEGY_ENV, "native", TRUSTED_IP_ENV, proxyIp), NATIVE).getEngineValves();
        assertThat(valves).hasSize(1);
        assertThat(valves.iterator().next()).isInstanceOf(RemoteIpValve.class);
        return (RemoteIpValve) valves.iterator().next();
    }

    private static TomcatServletWebServerFactory tomcat(Map<String, Object> overrides,
            ServerProperties.ForwardHeadersStrategy expectedStrategy) {
        var environment = new MockEnvironment();
        environment.getPropertySources().addFirst(new SystemEnvironmentPropertySource(
                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, overrides));
        ConfigDataEnvironmentPostProcessor.applyTo(environment);
        var properties = Binder.get(environment).bind("server", ServerProperties.class).get();
        assertThat(properties.getForwardHeadersStrategy()).isEqualTo(expectedStrategy);
        var factory = new TomcatServletWebServerFactory();
        new TomcatWebServerFactoryCustomizer(environment, properties).customize(factory);
        TrustedProxyConfig.applyTrustedProxy(factory, environment.getProperty("fixcampus.proxy.trusted-ip", ""));
        return factory;
    }

    private MockHttpServletResponse login(RemoteIpValve proxyValve, String peer, String forwarded, String expected)
            throws IOException, ServletException {
        var request = new Request(new Connector());
        var coyote = new org.apache.coyote.Request();
        request.setCoyoteRequest(coyote);
        request.getMappingData().context = new StandardContext();
        request.setRemoteAddr(peer);
        coyote.setMethod("POST");
        coyote.requestURI().setString("/api/v1/auth/login");
        coyote.scheme().setString("http");
        coyote.protocol().setString("HTTP/1.1");
        coyote.getMimeHeaders().addValue("X-Forwarded-For").setString(forwarded);

        var result = new MockHttpServletResponse();
        var application = new ValveBase() {
            @Override
            public void invoke(Request req, Response res) throws IOException, ServletException {
                assertThat(req.getRemoteAddr()).isEqualTo(expected);
                limit.doFilter(req, result, (servletRequest, servletResponse) -> { });
            }
        };
        if (proxyValve == null) {
            application.invoke(request, new Response());
        } else {
            proxyValve.setNext(application);
            proxyValve.invoke(request, new Response());
        }
        return result;
    }

    private void assertRateLimited(MockHttpServletResponse response) throws IOException {
        assertThat(response.getStatus()).isEqualTo(429);
        assertThat(response.getHeader(HttpHeaders.RETRY_AFTER)).isNotBlank();
        assertThat(mapper.readTree(response.getContentAsByteArray()).path("code").asText()).isEqualTo("RATE_LIMITED");
    }
}
