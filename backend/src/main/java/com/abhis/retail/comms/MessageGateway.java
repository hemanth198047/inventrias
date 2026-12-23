package com.abhis.retail.comms;

/** A delivery provider. Only the sandbox exists today: it records what would have been sent and never reaches a real person. */
public interface MessageGateway {
    record Outcome(boolean accepted, String error) {}
    String name();
    boolean isLive();
    Outcome send(String channel, String to, String subject, String body);
}
