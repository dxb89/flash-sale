package lab.flashsale.common.token;

import java.time.Instant;

/** The claims a signed token carries: its type ({@code typ}), the user ({@code sub}) and its expiry ({@code exp}). */
public record Token(TokenType type, String subject, Instant expiresAt) {}
