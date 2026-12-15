package com.diseaseprediction.service.admin;

import com.diseaseprediction.domain.Administrator;
import com.diseaseprediction.domain.User;
import com.diseaseprediction.exception.ApiProblemException;
import com.diseaseprediction.security.CurrentUserService;

import org.springframework.stereotype.Component;

/**
 * The signed-in administrator for admin operations (MDD Iteration 12c). The security chain already
 * requires the ADMIN role on {@code /api/admin/**}; services check again, so they stay safe if they
 * are called from somewhere else.
 */
@Component
public class CurrentAdministrator {

    private final CurrentUserService currentUserService;

    public CurrentAdministrator(CurrentUserService currentUserService) {
        this.currentUserService = currentUserService;
    }

    /**
     * @throws ApiProblemException 403 {@code forbidden} unless the caller is an active
     *     administrator
     */
    public Administrator require() {
        return currentUserService
                .currentUser()
                .filter(Administrator.class::isInstance)
                .filter(User::isActive)
                .map(Administrator.class::cast)
                .orElseThrow(ApiProblemException::forbidden);
    }
}
