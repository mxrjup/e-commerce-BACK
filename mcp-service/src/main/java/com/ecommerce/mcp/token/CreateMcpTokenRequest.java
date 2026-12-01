package com.ecommerce.mcp.token;

import jakarta.validation.constraints.Future;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.Set;

/**
 * @param name      what the token is for, e.g. « Claude Desktop - Marius »
 * @param expiresAt required, one year at most (audit A-19: a forgotten token must not stay open forever)
 */
public record CreateMcpTokenRequest(
        @NotBlank(message = "name must not be blank")
        @Size(max = 100, message = "name must be at most 100 characters")
        String name,

        @NotEmpty(message = "scopes must contain at least one scope")
        Set<@NotNull(message = "scopes must not contain null") McpScope> scopes,

        @NotNull(message = "expiresAt is required")
        @Future(message = "expiresAt must be in the future")
        Instant expiresAt) {
}
