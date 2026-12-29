package com.diseaseprediction.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.diseaseprediction.domain.Doctor;
import com.diseaseprediction.repository.DoctorRepository;
import com.diseaseprediction.security.AuthenticatedApiTest;
import com.diseaseprediction.security.TestTokens;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import tools.jackson.databind.json.JsonMapper;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

class AppointmentIntegrationTest extends AuthenticatedApiTest {
    @Autowired DoctorRepository doctors;
    @Autowired JdbcTemplate db;
    private final OffsetDateTime start =
            OffsetDateTime.now(ZoneOffset.UTC)
                    .plusDays(2)
                    .withHour(10)
                    .withMinute(0)
                    .withSecond(0)
                    .withNano(0);
    private final JsonMapper json = JsonMapper.builder().build();

    private ResultActions call(MockHttpServletRequestBuilder req, String token) throws Exception {
        return mockMvc.perform(
                req.header("Authorization", bearer(token)).contentType(MediaType.APPLICATION_JSON));
    }

    private String patient() throws Exception {
        String token = TestTokens.token().email(UUID.randomUUID() + "@example.com", true).build();
        call(
                        post("/api/me")
                                .content(
                                        """
            {"fullName":"Ana Pop","dateOfBirth":"1990-04-12","consentGranted":true}
            """),
                        token)
                .andExpect(status().isCreated());
        return token;
    }

    private String doctor(boolean verified) {
        var session = TestTokens.token().email("doc@example.com", true);
        var doctor =
                doctors.saveAndFlush(
                        new Doctor(
                                session.subjectValue(),
                                UUID.randomUUID() + "@example.com",
                                "Dr Test",
                                "Cardiology",
                                "LIC-" + UUID.randomUUID()));
        if (verified)
            db.update("UPDATE doctors SET is_verified=true WHERE user_id=?", doctor.getId());
        return session.build();
    }

    private MockHttpServletRequestBuilder window(String url) {
        return get(url).param("from", start.minusHours(1).toString())
                .param("to", start.plusHours(1).toString());
    }

    private ResultActions publish(String token) throws Exception {
        return call(post("/api/doctor/slots").content("{\"startsAt\":\"" + start + "\"}"), token);
    }

    private String field(ResultActions response, String field) throws Exception {
        return json.readTree(response.andReturn().getResponse().getContentAsString())
                .get(field)
                .asString();
    }

    private ResultActions book(String token, String slot, UUID key) throws Exception {
        return call(
                post("/api/appointments")
                        .content("{\"slotId\":\"" + slot + "\",\"requestId\":\"" + key + "\"}"),
                token);
    }

    @Test
    void concurrentRequestsCannotDoubleBookASlotOrPatient() throws Exception {
        String first = field(publish(doctor(true)).andExpect(status().isCreated()), "slotId");
        String second = field(publish(doctor(true)).andExpect(status().isCreated()), "slotId");
        String third = field(publish(doctor(true)).andExpect(status().isCreated()), "slotId");
        race(patient(), first, patient(), first);
        String same = patient();
        race(same, second, same, third);
    }

    private void race(String p1, String s1, String p2, String s2) throws Exception {
        var gate = new java.util.concurrent.CyclicBarrier(2);
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var a =
                    executor.submit(
                            () -> {
                                gate.await();
                                return book(p1, s1, UUID.randomUUID())
                                        .andReturn()
                                        .getResponse()
                                        .getStatus();
                            });
            var b =
                    executor.submit(
                            () -> {
                                gate.await();
                                return book(p2, s2, UUID.randomUUID())
                                        .andReturn()
                                        .getResponse()
                                        .getStatus();
                            });
            org.assertj.core.api.Assertions.assertThat(java.util.List.of(a.get(), b.get()))
                    .containsExactlyInAnyOrder(201, 409);
        }
    }

    @Autowired com.diseaseprediction.repository.UserRepository users;

    @Test
    void revokedConsentBlocksNewBookingsButKeepsCancellationAndHistory() throws Exception {
        String doc = doctor(true), ana = patient();
        String slot = field(publish(doc).andExpect(status().isCreated()), "slotId");
        String visit =
                field(
                        book(ana, slot, UUID.randomUUID()).andExpect(status().isCreated()),
                        "appointmentId");
        call(post("/api/me/consents").content("{\"granted\":false}"), ana)
                .andExpect(status().isCreated());
        call(window("/api/appointments"), ana)
                .andExpect(jsonPath("$.entries[0].appointmentId").value(visit));
        call(post("/api/appointments/" + visit + "/cancel"), ana).andExpect(status().isOk());
        book(ana, slot, UUID.randomUUID()).andExpect(status().isForbidden());
        call(delete("/api/doctor/slots/" + slot), doc).andExpect(status().isNoContent());
    }

    @Test
    void doctorDeactivationCancelsFutureAppointments() throws Exception {
        String doc = doctor(true), ana = patient();
        String slot = field(publish(doc).andExpect(status().isCreated()), "slotId");
        book(ana, slot, UUID.randomUUID()).andExpect(status().isCreated());
        var admin = TestTokens.token().email("admin@example.com", true);
        users.saveAndFlush(
                new com.diseaseprediction.domain.Administrator(
                        admin.subjectValue(), "admin@example.com", "Admin"));
        UUID doctorId =
                db.queryForObject(
                        "SELECT doctor_id FROM appointment_slots WHERE id=?",
                        UUID.class,
                        UUID.fromString(slot));
        call(
                        post("/api/admin/users/" + doctorId + "/deactivate")
                                .content("{\"reason\":\"Leaving\"}"),
                        admin.build())
                .andExpect(status().isOk());
        call(window("/api/appointments"), ana)
                .andExpect(jsonPath("$.entries[0].cancelledBy").value("SYSTEM"));
    }

    @Test
    void slotLifecycle() throws Exception {
        String doc = doctor(true), ana = patient(), other = patient();
        publish(doctor(false)).andExpect(status().isForbidden());
        String slot = field(publish(doc).andExpect(status().isCreated()), "slotId");
        publish(doc).andExpect(status().isConflict());
        call(window("/api/availability").param("specialty", "Cardiology"), ana)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.entries[0].address").value(Doctor.DEMO_CLINIC))
                .andExpect(jsonPath("$.entries[0].doctorName").value("Dr Test"));
        UUID key = UUID.randomUUID();
        String visit = field(book(ana, slot, key).andExpect(status().isCreated()), "appointmentId");
        book(ana, slot, key)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.appointmentId").value(visit));
        call(window("/api/appointments"), ana).andExpect(jsonPath("$.entries.length()").value(1));
        String differentSlot =
                field(publish(doctor(true)).andExpect(status().isCreated()), "slotId");
        book(ana, differentSlot, key)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("request-reused"));
        book(other, slot, UUID.randomUUID()).andExpect(status().isConflict());
        call(window("/api/doctor/schedule"), doc)
                .andExpect(jsonPath("$.entries[0].patientName").value("Ana Pop"));
        call(window("/api/appointments"), other).andExpect(jsonPath("$.entries").isEmpty());
        call(delete("/api/doctor/slots/" + slot), doc).andExpect(status().isConflict());
        String cancel = "/api/appointments/" + visit + "/cancel";
        call(post(cancel), other).andExpect(status().isNotFound());
        call(post(cancel), ana).andExpect(jsonPath("$.cancelledBy").value("PATIENT"));
        String next =
                field(
                        book(other, slot, UUID.randomUUID()).andExpect(status().isCreated()),
                        "appointmentId");
        call(post(cancel), ana).andExpect(status().isOk());
        book(ana, slot, UUID.randomUUID()).andExpect(status().isConflict());
        call(post("/api/appointments/" + next + "/cancel"), doc)
                .andExpect(jsonPath("$.cancelledBy").value("DOCTOR"));
        book(ana, slot, UUID.randomUUID()).andExpect(status().isConflict());
    }
}
