package lab.flashsale.waitingroom.service;

/** A queue token for polling status, and the user's queue position. */
public record JoinResult(String token, long position) {}
