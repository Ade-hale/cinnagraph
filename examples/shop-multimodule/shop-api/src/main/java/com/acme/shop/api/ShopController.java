package com.acme.shop.api;

import com.acme.shop.service.ShopService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/shop")
public class ShopController {
    private final ShopService shopService;
    public ShopController(ShopService shopService) { this.shopService = shopService; }

    @GetMapping("/items/{id}")
    public String item(@PathVariable long id) { return shopService.describe(id); }

    @PostMapping("/items")
    public String create(@RequestBody String name) { return shopService.create(name); }
}
