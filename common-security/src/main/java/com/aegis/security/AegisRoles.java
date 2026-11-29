package com.aegis.security;

/**
 * The identities of AegisExchange. Every access token carries exactly one of these roles in its
 * {@code roles} claim; Spring sees them as {@code ROLE_TRADER}, {@code ROLE_OFFICER} and
 * {@code ROLE_AGENT}.
 *
 * <p>Separation of duties: the AI side (AGENT) can only read surveillance and file PENDING
 * proposals; only a human compliance officer (OFFICER) can approve or lift a sanction; officers
 * never trade, and traders never see surveillance data.
 */
public final class AegisRoles {

    /** Market participant: places and cancels its own orders, sees its own wallet. */
    public static final String TRADER = "TRADER";

    /** Human compliance officer: sees surveillance, approves and lifts sanctions. Never trades. */
    public static final String OFFICER = "OFFICER";

    /** Non-human SecOps identity (AI agent, MCP server): reads surveillance, files PENDING proposals. */
    public static final String AGENT = "AGENT";

    /** The {@code iss} claim of every token: Node-2 (wallet SSOT) is the identity provider. */
    public static final String ISSUER = "aegis-node-2";

    /** Claim holding the role list. */
    public static final String ROLES_CLAIM = "roles";

    /** Claim holding a human-readable display name. */
    public static final String NAME_CLAIM = "name";

    private AegisRoles() {}
}
