package com.valxel.bff;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.factory.AbstractGatewayFilterFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ReactiveClientRegistrationRepository;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

/** Exchange the authenticated subject at the configured issuer. Never forward the input bearer. */
@Component
public final class DestinationTokenGatewayFilterFactory
        extends AbstractGatewayFilterFactory<DestinationTokenGatewayFilterFactory.Config> {

    private static final String ACCESS = "urn:ietf:params:oauth:token-type:access_token";
    private final ReactiveClientRegistrationRepository clients;
    private final WebClient http = WebClient.create();
    private final ConcurrentHashMap<String, NimbusReactiveJwtDecoder> decoders = new ConcurrentHashMap<>();

    public DestinationTokenGatewayFilterFactory(ReactiveClientRegistrationRepository clients) {
        super(Config.class);
        this.clients = clients;
    }

    public static final class Config {
        private String audience;
        public void setAudience(String audience) { this.audience = audience; }
        public String getAudience() { return audience; }
    }

    @Override
    public List<String> shortcutFieldOrder() { return List.of("audience"); }

    @Override
    public GatewayFilter apply(Config config) {
        String audience = config.getAudience();
        return (exchange, chain) -> {
            String header = exchange.getRequest().getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
            if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)
                    || audience == null || "unconfigured".equals(audience) || !audience.matches("[a-zA-Z0-9._:-]+")) {
                exchange.getResponse().setStatusCode(HttpStatus.FORBIDDEN);
                return exchange.getResponse().setComplete();
            }
            // Convert only exchange failures here. Downstream errors must never retry the request.
            return exchange.<Authentication>getPrincipal()
                    .flatMap(auth -> clients.findByRegistrationId("keycloak").flatMap(client ->
                            issue(client, header.substring(7), audience, SecurityConfig.person(auth))))
                    .timeout(Duration.ofSeconds(5))
                    .onErrorResume(error -> Mono.empty())
                    .defaultIfEmpty("")
                    .flatMap(token -> {
                        if (token.isEmpty()) {
                            exchange.getResponse().setStatusCode(HttpStatus.BAD_GATEWAY);
                            return exchange.getResponse().setComplete();
                        }
                        var request = exchange.getRequest().mutate().headers(h -> h.setBearerAuth(token)).build();
                        return chain.filter(exchange.mutate().request(request).build());
                    });
        };
    }

    private record Reply(String access_token, String token_type, String issued_token_type) {}

    private Mono<String> issue(ClientRegistration client, String subjectToken, String audience, String person) {
        var provider = client.getProviderDetails();
        var decoder = decoders.computeIfAbsent(provider.getJwkSetUri(), uri -> {
            var jwt = NimbusReactiveJwtDecoder.withJwkSetUri(uri).build();
            jwt.setJwtValidator(JwtValidators.createDefaultWithIssuer(provider.getIssuerUri()));
            return jwt;
        });
        return http.post().uri(provider.getTokenUri())
                .headers(h -> h.setBasicAuth(client.getClientId(), client.getClientSecret()))
                .body(BodyInserters.fromFormData("grant_type", "urn:ietf:params:oauth:grant-type:token-exchange")
                        .with("subject_token_type", ACCESS).with("requested_token_type", ACCESS)
                        .with("subject_token", subjectToken).with("audience", audience))
                .retrieve().bodyToMono(Reply.class)
                .filter(r -> "Bearer".equalsIgnoreCase(r.token_type()) && ACCESS.equals(r.issued_token_type())
                        && r.access_token() != null && !subjectToken.equals(r.access_token()))
                .flatMap(r -> decoder.decode(r.access_token()))
                .filter(jwt -> List.of(audience).equals(jwt.getAudience()) && person.equals(jwt.getSubject())
                        && jwt.getExpiresAt() != null && jwt.getExpiresAt().isAfter(Instant.now()))
                .map(jwt -> jwt.getTokenValue());
    }
}
