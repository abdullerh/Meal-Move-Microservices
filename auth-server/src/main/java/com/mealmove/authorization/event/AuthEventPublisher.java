package com.mealmove.authorization.event;

/** The Auth Server's outgoing events. Swap the implementation for Kafka without touching callers. */
public interface AuthEventPublisher {

    void publish(UserRegisteredEvent event);

    void publish(VerificationCodeRequestedEvent event);

    void publish(UserRoleChangedEvent event);
}