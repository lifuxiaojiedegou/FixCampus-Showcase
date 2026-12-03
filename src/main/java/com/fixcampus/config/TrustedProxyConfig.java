package com.fixcampus.config;

import java.util.regex.Pattern;
import org.apache.catalina.valves.RemoteIpValve;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

@Configuration
public class TrustedProxyConfig {
    private static final Pattern IPV4 = Pattern.compile("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$");

    @Bean
    @Order(Ordered.LOWEST_PRECEDENCE)
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> trustedProxyCustomizer(
            @Value("${fixcampus.proxy.trusted-ip:}") String trustedIp) {
        return factory -> applyTrustedProxy(factory, trustedIp);
    }

    public static void applyTrustedProxy(TomcatServletWebServerFactory factory, String trustedIp) {
        if (trustedIp == null || trustedIp.isBlank()) {
            return;
        }
        String normalized = validateIpv4Literal(trustedIp.trim());
        RemoteIpValve valve = factory.getEngineValves().stream()
                .filter(RemoteIpValve.class::isInstance)
                .map(RemoteIpValve.class::cast)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "fixcampus.proxy.trusted-ip requires server.forward-headers-strategy=native."));
        valve.setInternalProxies(Pattern.quote(normalized));
    }

    private static String validateIpv4Literal(String candidate) {
        var matcher = IPV4.matcher(candidate);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("fixcampus.proxy.trusted-ip must be an IPv4 literal: " + candidate);
        }
        for (int i = 1; i <= 4; i++) {
            int octet = Integer.parseInt(matcher.group(i));
            if (octet > 255) {
                throw new IllegalArgumentException("fixcampus.proxy.trusted-ip has out-of-range octet: " + candidate);
            }
        }
        return candidate;
    }
}
