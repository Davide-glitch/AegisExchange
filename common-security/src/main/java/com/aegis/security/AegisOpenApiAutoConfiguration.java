package com.aegis.security;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;

/**
 * Adds the AegisExchange login to every node's OpenAPI document (Swagger UI at /swagger-ui.html):
 * <ul>
 *   <li>a security scheme, so Swagger UI shows an <b>Authorize</b> button: an HTTP Bearer JWT
 *       (the access token from {@code POST /api/auth/login}), or for the console (Node-9) its
 *       session cookie;</li>
 *   <li>a global security requirement: every operation needs it, except those that opt out with
 *       an empty {@code @SecurityRequirements} annotation (sign-in, public keys, market data);</li>
 *   <li>the 401 and 403 answers of every protected operation, with their JSON error body.</li>
 * </ul>
 * Each endpoint states the role it needs in its {@code @Operation} description.
 */
@AutoConfiguration
@ConditionalOnClass(name = "org.springdoc.core.customizers.OpenApiCustomizer")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class AegisOpenApiAutoConfiguration {

    /** Name of the security scheme for RS256 access tokens. */
    public static final String BEARER_SCHEME = "bearerAuth";
    /** Name of the security scheme for the console's session cookie (Node-9). */
    public static final String COOKIE_SCHEME = "sessionCookie";

    @Bean
    public OpenApiCustomizer aegisOpenApiSecurity(@Value("${aegis.openapi.auth:bearer}") String auth) {
        boolean cookie = "cookie".equalsIgnoreCase(auth.trim());
        return openApi -> addLogin(openApi, cookie);
    }

    static void addLogin(OpenAPI openApi, boolean cookie) {
        String name = cookie ? COOKIE_SCHEME : BEARER_SCHEME;
        SecurityScheme scheme = cookie
                ? new SecurityScheme()
                        .type(SecurityScheme.Type.APIKEY)
                        .in(SecurityScheme.In.COOKIE)
                        .name("AEGIS_SESSION")
                        .description("HttpOnly session cookie set by POST /dashboard/login. Sign in on the console "
                                + "in this browser first: Swagger UI then sends the cookie automatically.")
                : new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")
                        .description("RS256 access token issued by Node-2: POST /api/auth/login (directly on :8083 "
                                + "or through the gateway :8080) and paste the accessToken value here.");

        Components components = openApi.getComponents() == null ? new Components() : openApi.getComponents();
        components.addSecuritySchemes(name, scheme);
        openApi.setComponents(components);
        openApi.addSecurityItem(new SecurityRequirement().addList(name));

        if (openApi.getPaths() != null) {
            openApi.getPaths().values().forEach(path -> path.readOperations().forEach(AegisOpenApiAutoConfiguration::addAuthResponses));
        }

        Info info = openApi.getInfo() == null ? new Info() : openApi.getInfo();
        String description = info.getDescription() == null ? "" : info.getDescription() + "\n\n";
        info.setDescription(description + (cookie
                ? "**Authentication:** sign in on the console (`POST /dashboard/login`); the browser then sends "
                        + "the HttpOnly `AEGIS_SESSION` cookie. Officer endpoints need the OFFICER role, trader endpoints the TRADER role."
                : "**Authentication:** `POST /api/auth/login` on Node-2 (or the gateway `:8080`) returns an RS256 "
                        + "`accessToken`; click **Authorize** and paste it. Every node verifies the token itself with "
                        + "Node-2's public key (`GET /api/auth/jwks`). Each operation states the role it needs: "
                        + "TRADER, OFFICER or AGENT. Demo accounts: `officer` / `officer-pass`, `trader-1` / `trader-pass`."));
        openApi.setInfo(info);
    }

    /** Protected operations (no empty security override) answer 401 without and 403 with the wrong token. */
    private static void addAuthResponses(Operation operation) {
        if (operation.getSecurity() != null && operation.getSecurity().isEmpty()) {
            return; // public operation
        }
        ApiResponses responses = operation.getResponses() == null ? new ApiResponses() : operation.getResponses();
        responses.computeIfAbsent("401", code -> error("Missing, invalid or expired access token "
                + "(WWW-Authenticate: Bearer)"));
        responses.computeIfAbsent("403", code -> error("Valid token, but the caller's role (or account) "
                + "may not do this, e.g. \"Forbidden: secops-agent (AGENT) may not POST /proposals/{id}/approve\""));
        operation.setResponses(responses);
    }

    private static ApiResponse error(String description) {
        return new ApiResponse()
                .description(description)
                .content(new Content().addMediaType("application/json", new MediaType()
                        .schema(new ObjectSchema().addProperty("error", new StringSchema()))));
    }
}
