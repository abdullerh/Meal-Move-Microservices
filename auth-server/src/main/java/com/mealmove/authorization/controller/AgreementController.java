package com.mealmove.authorization.controller;

import com.mealmove.authorization.controller.AdminAgreementController.AgreementResponse;
import com.mealmove.authorization.enums.AgreementType;
import com.mealmove.authorization.service.AdminAgreementService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public read access to the agreement an applicant must currently accept. Nothing here mutates
 * anything, so this is safe to leave open: an applicant has to read the terms and get their hash
 * before they can ever call POST /api/v1/verification, which is where acceptance is recorded.
 */
@RestController
@RequestMapping("/api/v1/agreements")
@RequiredArgsConstructor
public class AgreementController {

    private final AdminAgreementService agreementService;

    @GetMapping("/current/{type}")
    public AgreementResponse current(@PathVariable AgreementType type) {
        return agreementService.current(type);
    }
}