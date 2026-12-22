package com.acme.order.messaging;

import com.acme.order.mapper.OrderMapper;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class OrderListener {
    private final OrderMapper orderMapper;

    public OrderListener(OrderMapper orderMapper) {
        this.orderMapper = orderMapper;
    }

    @KafkaListener(topics = "order-created", groupId = "order-audit")
    public void onOrderCreated(String payload) {
        orderMapper.insertItem(payload);
    }
}
