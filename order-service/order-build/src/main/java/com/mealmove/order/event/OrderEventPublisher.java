package com.mealmove.order.event;

import com.mealmove.order.model.CustomerOrder;

public interface OrderEventPublisher {
    void publishStatusChanged(CustomerOrder order);
}
