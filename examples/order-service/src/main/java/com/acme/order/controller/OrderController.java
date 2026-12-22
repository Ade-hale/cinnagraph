package com.acme.order.controller;

import com.acme.order.service.OrderService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/orders")
public class OrderController {
    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @GetMapping("/{id}")
    public String getOrder(@PathVariable long id) {
        return orderService.findOrder(id);
    }

    @PostMapping
    public String createOrder(@RequestBody String body) {
        return orderService.createOrder(body);
    }

    @DeleteMapping("/{id}")
    public void cancelOrder(@PathVariable long id) {
        orderService.cancelOrder(id);
    }
}
