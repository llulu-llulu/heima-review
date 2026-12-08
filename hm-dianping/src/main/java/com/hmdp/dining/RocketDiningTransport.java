package com.hmdp.dining;

import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.common.message.MessageExt;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import lombok.extern.slf4j.Slf4j;
import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;

@Component
@Slf4j
@ConditionalOnProperty(name="dining.transport",havingValue="rocketmq")
public class RocketDiningTransport implements DiningTransport {
    private static final String TOPIC="DiningOrders";
    private final DefaultMQProducer producer=new DefaultMQProducer("dining-publisher");
    private final DefaultMQPushConsumer consumer=new DefaultMQPushConsumer("dining-fulfillment");
    private final DiningOrderService orders;
    @Value("${dining.max-reconsume-times:8}")
    private int reconsumeTimes;

    public RocketDiningTransport(DiningOrderService orders,@Value("${dining.namesrv:localhost:9876}") String namesrv) {
        this.orders=orders;
        producer.setNamesrvAddr(namesrv);
        consumer.setNamesrvAddr(namesrv);
    }

    @PostConstruct
    public void start() throws Exception {
        consumer.setConsumeMessageBatchMaxSize(1);
        consumer.setMaxReconsumeTimes(reconsumeTimes);
        consumer.setConsumeFromWhere(org.apache.rocketmq.common.consumer.ConsumeFromWhere.CONSUME_FROM_FIRST_OFFSET);
        consumer.setPostSubscriptionWhenPull(true);
        consumer.subscribe(TOPIC,"*");
        consumer.registerMessageListener((MessageListenerConcurrently)(messages,ctx)->{
            for (MessageExt message:messages) {
                String id=new String(message.getBody(),StandardCharsets.UTF_8);
                try {
                    if ("EXPIRE".equals(message.getTags())) orders.expire(id);
                    else if ("CREATE".equals(message.getTags())) orders.create(id);
                    else throw new IllegalArgumentException("未知订单消息类型");
                    log.info("Handled dining event {} for {}",message.getTags(),id);
                } catch (RuntimeException e) {
                    log.warn("Dining message {} for {} will retry",message.getMsgId(),id,e);
                    return ConsumeConcurrentlyStatus.RECONSUME_LATER;
                }
            }
            return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
        });
        producer.start();
        try { consumer.start(); }
        catch (Exception e) { producer.shutdown(); throw e; }
    }

    public void publish(String id,String kind) throws Exception {
        Message message=new Message(TOPIC,kind,id,id.getBytes(StandardCharsets.UTF_8));
        if ("EXPIRE".equals(kind)) message.setDelayTimeLevel(16);
        if (producer.send(message).getSendStatus()!=SendStatus.SEND_OK)
            throw new IllegalStateException("Broker did not confirm delivery");
    }

    @PreDestroy
    public void stop() {
        consumer.shutdown();
        producer.shutdown();
    }
}
