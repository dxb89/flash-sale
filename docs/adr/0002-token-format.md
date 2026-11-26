# 2. Token format: three-line body, HMAC-SHA256

Date: 2026-11-26
Status: Accepted

## Context

`SPEC.md` fixes the outline: HMAC-SHA256 signed, `body.mac` in base64url, with `typ`, `sub` and `exp`. It leaves the
body's encoding open. Every service verifies tokens through `common`, so the format is a contract between
deployables.

## Decision

The body is the UTF-8 text `typ\nsub\nexp` (exp in epoch seconds), base64url without padding; the MAC is HMAC-SHA256
over the encoded body, compared in constant time. `TokenSigner` in `common` is the only code that reads or writes it.
A subject is non-empty and single-line; user ids are already limited to letters, digits, `-` and `_`.

Three fixed fields need no JSON parser in `common`, and there is nothing to parse loosely: a body with the wrong
number of fields, an unknown type or a bad number fails verification.

## Consequences

- Adding a claim changes the format: expand first (verifiers accept both bodies), then switch signers, as for any
  contract between deployables.
- Verification says only valid or invalid, never why, so a caller can't probe which check failed.
