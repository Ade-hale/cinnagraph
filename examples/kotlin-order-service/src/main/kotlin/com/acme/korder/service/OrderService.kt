package com.acme.korder.service

import com.acme.korder.mapper.OrderMapper
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class OrderService(private val orderMapper: OrderMapper) {

    fun findOrder(id: Long): String = orderMapper.selectOrder(id)

    @Transactional
    fun createOrder(body: String): String {
        orderMapper.insertOrder(body)
        return "created"
    }
}
