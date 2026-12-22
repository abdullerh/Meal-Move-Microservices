package com.mealmove.authorization.model;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** Reference data: CUSTOMER, VENDOR, RIDER, ADMIN. The name is the natural primary key. */
@Entity
@Table(name = "roles")
@Getter
@NoArgsConstructor
public class Role {

    @Id
    private String name;
}
