package com.hmdp.ai.client;

/** Only these stable codes cross the API boundary. Never forward provider response bodies. */
public class LlmException extends RuntimeException {

    public enum Reason {
        INVALID_INPUT, BUSY, TIMEOUT, INTERRUPTED, UNAVAILABLE, INVALID_RESPONSE
    }

    public LlmException(Reason reason) {
        super(reason.name());
    }
}
