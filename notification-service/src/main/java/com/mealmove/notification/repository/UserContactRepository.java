package com.mealmove.notification.repository;

import com.mealmove.notification.model.UserContact;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.UUID;

public interface UserContactRepository extends JpaRepository<UserContact, UUID> {}
