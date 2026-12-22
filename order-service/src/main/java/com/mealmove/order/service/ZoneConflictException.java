package com.mealmove.order.service;

/** Admin tried to create a zone whose code or name is already used, or whose code is outside its
 *  category's reserved range (101–199 MAIN_CAMPUS, 201–299 PHASE_II, 301–399 HOSTEL, 401–499 OFF_CAMPUS). */
public class ZoneConflictException extends RuntimeException {
    public ZoneConflictException(String message) {
        super(message);
    }
}
