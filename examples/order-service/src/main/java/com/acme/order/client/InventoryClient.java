package com.acme.order.client;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;

@FeignClient(name = "inventory-service", url = "${inventory.url:}")
public interface InventoryClient {
    @PostMapping("/reserve")
    String reserve(String body);
}
