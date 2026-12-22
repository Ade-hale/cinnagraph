package demo;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.EnableAspectJAutoProxy;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Service;

/**
 * Small real Spring Boot app for the AOP + runtime-agent demo.
 * Two PayService implementations exist statically; the property picks
 * NewPayService at runtime, so the static graph and the runtime dump
 * disagree about OldPayService — exactly the conflict --runtime resolves.
 */
@SpringBootApplication
@EnableAspectJAutoProxy
public class DemoApplication {
    public static void main(String[] args) {
        ConfigurableApplicationContext ctx = SpringApplication.run(DemoApplication.class, args);
        OrderService orders = ctx.getBean(OrderService.class);
        System.out.println("demo result: " + orders.placeOrder("book"));
        ctx.close();
    }
}

interface PayService {
    String pay(String item);
}

@Service
@ConditionalOnProperty(name = "pay.impl", havingValue = "old")
class OldPayService implements PayService {
    public String pay(String item) { return "old-pay:" + item; }
}

@Service
@ConditionalOnProperty(name = "pay.impl", havingValue = "new", matchIfMissing = true)
class NewPayService implements PayService {
    public String pay(String item) { return "new-pay:" + item; }
}

@Service
class OrderService {
    private final PayService payService;
    OrderService(PayService payService) { this.payService = payService; }
    public String placeOrder(String item) { return payService.pay(item); }
}

@Aspect
@Component
class LogAspect {
    @Around("execution(* demo.OrderService.placeOrder(..))")
    public Object log(ProceedingJoinPoint pjp) throws Throwable {
        System.out.println("aspect: before " + pjp.getSignature().getName());
        return pjp.proceed();
    }
}
