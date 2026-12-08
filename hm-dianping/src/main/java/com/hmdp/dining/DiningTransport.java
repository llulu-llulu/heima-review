package com.hmdp.dining;

public interface DiningTransport {
    void publish(String orderId, String kind) throws Exception;
}
