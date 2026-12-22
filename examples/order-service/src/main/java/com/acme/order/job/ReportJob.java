package com.acme.order.job;

import com.acme.order.service.OrderService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class ReportJob {
    private final OrderService orderService;

    public ReportJob(OrderService orderService) {
        this.orderService = orderService;
    }

    @Scheduled(cron = "0 0 2 * * *")
    public void nightlyReport() {
        orderService.findOrder(0L);
    }
}
