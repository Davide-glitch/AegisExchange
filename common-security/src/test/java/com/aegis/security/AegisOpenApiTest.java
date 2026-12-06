package com.aegis.security;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.*;

/** The login documented in every node's OpenAPI document: scheme, global requirement, 401/403. */
class AegisOpenApiTest {

    private static OpenAPI document() {
        Operation protectedOp = new Operation().responses(new ApiResponses().addApiResponse("200", new ApiResponse()));
        Operation publicOp = new Operation().responses(new ApiResponses().addApiResponse("200", new ApiResponse()));
        publicOp.setSecurity(new ArrayList<>()); // what @SecurityRequirements (empty) produces
        return new OpenAPI()
                .info(new Info().title("node").description("A node."))
                .paths(new Paths()
                        .addPathItem("/api/orders", new PathItem().post(protectedOp))
                        .addPathItem("/api/auth/login", new PathItem().post(publicOp)));
    }

    @Test
    void bearerSchemeIsRequiredGloballyAndProtectedOperationsDocument401And403() {
        OpenAPI api = document();
        AegisOpenApiAutoConfiguration.addLogin(api, false);

        SecurityScheme scheme = api.getComponents().getSecuritySchemes().get(AegisOpenApiAutoConfiguration.BEARER_SCHEME);
        assertEquals(SecurityScheme.Type.HTTP, scheme.getType());
        assertEquals("bearer", scheme.getScheme());
        assertEquals("JWT", scheme.getBearerFormat());
        assertTrue(api.getSecurity().get(0).containsKey(AegisOpenApiAutoConfiguration.BEARER_SCHEME));

        ApiResponses protectedResponses = api.getPaths().get("/api/orders").getPost().getResponses();
        assertNotNull(protectedResponses.get("401"));
        assertNotNull(protectedResponses.get("403"));
        assertNotNull(protectedResponses.get("401").getContent().get("application/json"));

        ApiResponses publicResponses = api.getPaths().get("/api/auth/login").getPost().getResponses();
        assertNull(publicResponses.get("401"), "public operations need no token");
        assertTrue(api.getInfo().getDescription().startsWith("A node."));
        assertTrue(api.getInfo().getDescription().contains("Authorize"));
    }

    @Test
    void theConsoleDocumentsItsSessionCookie() {
        OpenAPI api = document();
        AegisOpenApiAutoConfiguration.addLogin(api, true);

        SecurityScheme scheme = api.getComponents().getSecuritySchemes().get(AegisOpenApiAutoConfiguration.COOKIE_SCHEME);
        assertEquals(SecurityScheme.Type.APIKEY, scheme.getType());
        assertEquals(SecurityScheme.In.COOKIE, scheme.getIn());
        assertEquals("AEGIS_SESSION", scheme.getName());
    }

    @Test
    void anExplicit403IsKept() {
        OpenAPI api = document();
        api.getPaths().get("/api/orders").getPost().getResponses()
                .addApiResponse("403", new ApiResponse().description("Account frozen"));
        AegisOpenApiAutoConfiguration.addLogin(api, false);
        assertEquals("Account frozen",
                api.getPaths().get("/api/orders").getPost().getResponses().get("403").getDescription());
    }
}
