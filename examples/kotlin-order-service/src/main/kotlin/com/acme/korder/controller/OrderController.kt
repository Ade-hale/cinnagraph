package com.acme.korder.controller

import com.acme.korder.service.OrderService
import org.springframework.web.bind.annotation.*

@RestController
@RequestMapping("/api/korders")
class OrderController(private val orderService: OrderService) {

    @GetMapping("/{id}")
    fun getOrder(@PathVariable id: Long): String {
        return orderService.findOrder(id)
    }

    @PostMapping
    fun createOrder(@RequestBody body: String, @RequestParam(required = false) source: String?): String {
        return orderService.createOrder(body)
    }
}
