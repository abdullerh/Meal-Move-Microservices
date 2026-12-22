package com.mealmove.order;

import com.mealmove.order.config.PaymentProperties;
import com.mealmove.order.config.VendorClientProperties;
import com.mealmove.order.config.ZoneProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties({ PaymentProperties.class, ZoneProperties.class, VendorClientProperties.class })
public class OrderServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(OrderServiceApplication.class, args);
    }
}
