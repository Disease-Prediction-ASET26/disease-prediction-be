package com.diseaseprediction.service.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.diseaseprediction.api.model.DeactivateUserRequest;
import com.diseaseprediction.domain.Administrator;
import com.diseaseprediction.domain.Doctor;
import com.diseaseprediction.domain.StoredReport;
import com.diseaseprediction.domain.enums.ReportStatus;
import com.diseaseprediction.repository.StoredReportRepository;
import com.diseaseprediction.repository.UserRepository;
import com.diseaseprediction.service.assessment.ReportRoutingService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@ExtendWith(OutputCaptureExtension.class)
class AccountAdminServiceLoggingTest {
    private static final UUID DOCTOR_ID = UUID.fromString("e7862492-d056-4ac7-8dc6-7dfb3a5bb5d8");
    private static final UUID ADMIN_ID = UUID.fromString("f7862492-d056-4ac7-8dc6-7dfb3a5bb5d8");
    private static final String EMAIL = "doctor-canary@example.test";
    private static final String NAME = "doctor-name-canary";
    private static final String SPECIALTY = "specialty-canary";

    @Test
    void reportsHandoffCountsWithoutLoggingDoctorIdentity(CapturedOutput output) {
        CurrentAdministrator currentAdministrator = mock(CurrentAdministrator.class);
        Administrator actor = new Administrator("admin-sub", "admin@example.test", "Admin");
        ReflectionTestUtils.setField(actor, "id", ADMIN_ID);
        when(currentAdministrator.require()).thenReturn(actor);

        Doctor doctor = new Doctor("doctor-sub", EMAIL, NAME, SPECIALTY, "license-canary");
        ReflectionTestUtils.setField(doctor, "id", DOCTOR_ID);
        UserRepository users = mock(UserRepository.class);
        when(users.findById(DOCTOR_ID)).thenReturn(Optional.of(doctor));

        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList("SELECT role FROM users WHERE id = ?", String.class, DOCTOR_ID))
                .thenReturn(List.of("DOCTOR"));
        when(jdbc.queryForList(
                        "SELECT status FROM users WHERE id = ? FOR UPDATE",
                        String.class,
                        DOCTOR_ID))
                .thenReturn(List.of("ACTIVE"));

        StoredReport report = mock(StoredReport.class);
        StoredReportRepository reports = mock(StoredReportRepository.class);
        when(reports.findByDoctorIdAndStatusIn(
                        DOCTOR_ID, List.of(ReportStatus.SENT, ReportStatus.OPENED)))
                .thenReturn(List.of(report));
        ReportRoutingService routing = mock(ReportRoutingService.class);
        when(routing.handOn(eq(report), eq(SPECIALTY), any())).thenReturn(true);

        AccountAdminService service =
                new AccountAdminService(currentAdministrator, users, reports, routing, jdbc);
        service.deactivate(DOCTOR_ID, new DeactivateUserRequest().reason("test reason"));

        assertThat(output.getAll())
                .contains("Doctor deactivated: 1 report(s) handed on, 0 back to DRAFT")
                .doesNotContain(DOCTOR_ID.toString(), ADMIN_ID.toString(), EMAIL, NAME, SPECIALTY);
    }
}
