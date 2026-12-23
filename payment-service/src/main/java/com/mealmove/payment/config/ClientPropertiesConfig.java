package com.mealmove.payment.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties({PaystackProperties.class, OrderClientProperties.class,
        VendorClientProperties.class, PaymentProperties.class, PayoutProperties.class})
public class ClientPropertiesConfig {}
