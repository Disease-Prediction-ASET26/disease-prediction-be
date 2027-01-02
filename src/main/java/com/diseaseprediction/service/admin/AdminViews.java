package com.diseaseprediction.service.admin;

import com.diseaseprediction.api.model.AccountStatus;
import com.diseaseprediction.api.model.AdminUser;
import com.diseaseprediction.api.model.Role;
import com.diseaseprediction.domain.AccountStatusEvent;
import com.diseaseprediction.domain.Doctor;
import com.diseaseprediction.domain.User;

import java.util.List;

/**
 * The administrator's view of an account (MDD Iteration 12c). It carries no health data: no
 * symptoms, predictions, reports or clinical notes.
 */
final class AdminViews {

    private AdminViews() {}

    static AdminUser user(User user) {
        AdminUser view =
                new AdminUser()
                        .id(user.getId())
                        .email(user.getEmail())
                        .fullName(user.getFullName())
                        .role(Role.fromValue(user.getRole().name()))
                        .status(AccountStatus.fromValue(user.getStatus().name()))
                        .createdAt(user.getCreatedAt());
        List<AccountStatusEvent> history = user.getStatusEvents();
        if (!history.isEmpty()) {
            AccountStatusEvent latest = history.getLast();
            view.statusChangedAt(latest.getChangedAt());
            if (!user.isActive()) {
                view.statusReason(latest.getReason());
            }
        }
        if (user instanceof Doctor doctor) {
            view.specialty(doctor.getSpecialty())
                    .clinic(doctor.getClinic())
                    .licenseNumber(doctor.getLicenseNumber())
                    .doctorVerified(doctor.isVerified());
        }
        return view;
    }
}
