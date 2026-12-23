package com.abhis.retail.comms;

import org.springframework.stereotype.Component;

@Component
public class SandboxGateway implements MessageGateway {
    @Override public String name() { return "sandbox"; }
    @Override public boolean isLive() { return false; }
    @Override public Outcome send(String channel, String to, String subject, String body) { return new Outcome(true, null); }
}
