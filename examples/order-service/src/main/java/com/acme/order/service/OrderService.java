package com.acme.order.service;

import com.acme.order.client.InventoryClient;
import com.acme.order.mapper.OrderMapper;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OrderService {
    private final OrderMapper orderMapper;
    private final InventoryClient inventoryClient;
    private final KafkaTemplate<String, String> kafkaTemplate;

    public OrderService(OrderMapper orderMapper, InventoryClient inventoryClient,
                        KafkaTemplate<String, String> kafkaTemplate) {
        this.orderMapper = orderMapper;
        this.inventoryClient = inventoryClient;
        this.kafkaTemplate = kafkaTemplate;
    }

    public String findOrder(long id) {
        return orderMapper.selectOrder(id);
    }

    @Transactional
    public String createOrder(String body) {
        inventoryClient.reserve(body);
        orderMapper.insertOrder(body);
        orderMapper.insertItem(body);
        kafkaTemplate.send("order-created", body);
        return "created";
    }

    @Transactional
    public void cancelOrder(long id) {
        orderMapper.updateStatus(id, "CANCELLED");
        kafkaTemplate.send("order-cancelled", String.valueOf(id));
    }
}
