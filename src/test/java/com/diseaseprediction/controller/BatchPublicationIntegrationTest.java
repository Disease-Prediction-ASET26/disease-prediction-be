package com.diseaseprediction.controller;

import static org.assertj.core.api.Assertions.assertThat;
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

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.stream.StreamSupport;

/** Publishing a day's slots together, against real PostgreSQL. */
class BatchPublicationIntegrationTest extends AuthenticatedApiTest {
    private static final ZoneId ZONE = ZoneId.of("Europe/Bucharest");

    @Autowired DoctorRepository doctors;
    @Autowired JdbcTemplate db;
    private final JsonMapper json = JsonMapper.builder().build();
    private final LocalDate day = LocalDate.now(ZONE).plusDays(3);

    private record Account(String token, UUID id) {}

    private Account doctor(boolean verified) {
        var session = TestTokens.token().email("doc@example.com", true);
        var doctor =
                doctors.saveAndFlush(
                        new Doctor(
                                session.subjectValue(),
                                UUID.randomUUID() + "@example.com",
                                "Dr Same Name",
                                "Neurology",
                                "LIC-" + UUID.randomUUID()));
        if (verified)
            db.update("UPDATE doctors SET is_verified=true WHERE user_id=?", doctor.getId());
        return new Account(session.build(), doctor.getId());
    }

    private String patient() throws Exception {
        String token = TestTokens.token().email(UUID.randomUUID() + "@example.com", true).build();
        call(
                        post("/api/me")
                                .content(
                                        "{\"fullName\":\"Ana Pop\",\"dateOfBirth\":\"1990-04-12\",\"consentGranted\":true}"),
                        token)
                .andExpect(status().isCreated());
        return token;
    }

    private ResultActions call(MockHttpServletRequestBuilder request, String token)
            throws Exception {
        return mockMvc.perform(
                request.header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON));
    }

    private Instant at(int hour, int minute) {
        return day.atTime(hour, minute).atZone(ZONE).toInstant();
    }

    /** Every half hour from start (included) to end (excluded). */
    private static List<Instant> range(Instant start, Instant end) {
        var times = new ArrayList<Instant>();
        for (var t = start; t.isBefore(end); t = t.plusSeconds(1800)) times.add(t);
        return times;
    }

    private ResultActions batch(String token, List<?> starts, List<?> reopen) throws Exception {
        return call(
                post("/api/doctor/slots/batch")
                        .content(
                                json.writeValueAsString(
                                        Map.of(
                                                "startsAt",
                                                starts.stream().map(String::valueOf).toList(),
                                                "reopen",
                                                reopen.stream().map(String::valueOf).toList()))),
                token);
    }

    private JsonNode body(ResultActions response) throws Exception {
        return json.readTree(response.andReturn().getResponse().getContentAsString());
    }

    private static List<Instant> starts(JsonNode rows) {
        return StreamSupport.stream(rows.spliterator(), false)
                .map(row -> Instant.parse(row.get("startsAt").asString()))
                .toList();
    }

    private int slots(Account doctor, boolean active) {
        return db.queryForObject(
                "SELECT count(*) FROM appointment_slots WHERE doctor_id=? AND (withdrawn_at IS NULL)=?",
                Integer.class,
                doctor.id(),
                active);
    }

    private ResultActions book(String patient, String slot) throws Exception {
        return call(
                post("/api/appointments")
                        .content(
                                "{\"slotId\":\""
                                        + slot
                                        + "\",\"requestId\":\""
                                        + UUID.randomUUID()
                                        + "\"}"),
                patient);
    }

    private JsonNode schedule(Account doctor) throws Exception {
        return body(
                call(
                                get("/api/doctor/schedule")
                                        .param("from", at(0, 0).toString())
                                        .param(
                                                "to",
                                                day.plusDays(1)
                                                        .atStartOfDay(ZONE)
                                                        .toInstant()
                                                        .toString()),
                                doctor.token())
                        .andExpect(status().isOk()));
    }

    private <T> List<T> together(Callable<T> first, Callable<T> second) throws Exception {
        var gate = new CyclicBarrier(2);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var futures =
                    List.of(first, second).stream()
                            .map(
                                    task ->
                                            executor.submit(
                                                    () -> {
                                                        gate.await();
                                                        return task.call();
                                                    }))
                            .toList();
            return List.of(futures.get(0).get(), futures.get(1).get());
        }
    }

    @Test
    void publishesTheRestOfADayAroundABookedVisitAndRetriesSafely() throws Exception {
        var doc = doctor(true);
        var day = new ArrayList<>(range(at(9, 0), at(12, 0)));
        day.addAll(range(at(13, 0), at(16, 0)));
        assertThat(day).hasSize(12);
        day.remove(at(10, 30));

        String slot =
                body(batch(doc.token(), List.of(at(14, 0)), List.of()).andExpect(status().isOk()))
                        .get("created")
                        .get(0)
                        .get("slotId")
                        .asString();
        String visit = body(book(patient(), slot)).get("appointmentId").asString();

        var result = body(batch(doc.token(), day, List.of()).andExpect(status().isOk()));
        assertThat(result.get("created")).hasSize(10);
        assertThat(starts(result.get("created"))).isSorted().doesNotContain(at(14, 0), at(10, 30));
        assertThat(starts(result.get("skipped"))).containsExactly(at(14, 0));
        assertThat(result.get("skipped").get(0).get("reason").asString()).isEqualTo("BOOKED");

        var retry = body(batch(doc.token(), day, List.of()).andExpect(status().isOk()));
        assertThat(retry.get("created")).isEmpty();
        assertThat(retry.get("skipped")).hasSize(11);
        assertThat(slots(doc, true)).isEqualTo(11);
        assertThat(slots(doc, false)).isZero();
        var booked = new ArrayList<String>();
        for (var row : schedule(doc).get("entries"))
            if (row.hasNonNull("appointmentId")) booked.add(row.get("appointmentId").asString());
        assertThat(booked).containsExactly(visit);
    }

    @Test
    void rejectsAnInvalidBatchAsAWhole() throws Exception {
        var doc = doctor(true);
        var good = at(9, 0);
        var tooMany = range(good, good.plusSeconds(51 * 1800));
        for (List<?> starts :
                List.of(
                        List.of(good, good),
                        // The same instant with another offset.
                        List.of(good, good.atOffset(ZoneOffset.ofHours(7))),
                        List.of(good, good.plusSeconds(60)),
                        List.of(good, good.plusSeconds(86400)),
                        List.of(good, Instant.now().minusSeconds(86400)))) {
            batch(doc.token(), starts, List.of())
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("invalid-slots"));
        }
        batch(doc.token(), List.of(good), List.of(at(9, 30)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid-slots"));
        batch(doc.token(), tooMany, List.of()).andExpect(status().isBadRequest());
        batch(doc.token(), List.of(), List.of()).andExpect(status().isBadRequest());
        call(post("/api/doctor/slots/batch").content("{}"), doc.token())
                .andExpect(status().isBadRequest());
        // A local time without an offset is ambiguous.
        batch(doc.token(), List.of(day.atTime(9, 0) + ":00"), List.of())
                .andExpect(status().isBadRequest());
        assertThat(slots(doc, true)).isZero();
    }

    @Test
    void onlyActiveVerifiedDoctorsPublish() throws Exception {
        batch(doctor(false).token(), List.of(at(9, 0)), List.of())
                .andExpect(status().isForbidden());
        batch(patient(), List.of(at(9, 0)), List.of()).andExpect(status().isForbidden());
        var gone = doctor(true);
        db.update("UPDATE users SET status='DEACTIVATED' WHERE id=?", gone.id());
        batch(gone.token(), List.of(at(9, 0)), List.of()).andExpect(status().isForbidden());
        assertThat(slots(gone, true)).isZero();
    }

    @Test
    void keepsClosedTimesClosedUnlessTheDoctorReopensThem() throws Exception {
        var doc = doctor(true);
        var times = range(at(9, 0), at(10, 30));
        var created = body(batch(doc.token(), times, List.of())).get("created");
        call(delete("/api/doctor/slots/" + created.get(0).get("slotId").asString()), doc.token())
                .andExpect(status().isNoContent());
        String visit =
                body(book(patient(), created.get(1).get("slotId").asString()))
                        .get("appointmentId")
                        .asString();
        call(post("/api/appointments/" + visit + "/cancel"), doc.token())
                .andExpect(status().isOk());
        assertThat(StreamSupport.stream(schedule(doc).get("withdrawn").spliterator(), false))
                .map(value -> Instant.parse(value.asString()))
                .containsExactly(at(9, 0), at(9, 30));

        var retry = body(batch(doc.token(), times, List.of()).andExpect(status().isOk()));
        assertThat(retry.get("created")).isEmpty();
        assertThat(retry.get("skipped").valueStream().map(r -> r.get("reason").asString()))
                .containsExactly("WITHDRAWN", "WITHDRAWN", "OPEN");

        var reopened = body(batch(doc.token(), times, List.of(at(9, 0))));
        assertThat(starts(reopened.get("created"))).containsExactly(at(9, 0));
        assertThat(schedule(doc).get("withdrawn")).hasSize(1);
    }

    @Test
    void concurrentSubmissionsPublishEachTimeOnce() throws Exception {
        var doc = doctor(true);
        var times = range(at(9, 0), at(17, 0));
        Callable<Integer> submit =
                () ->
                        body(batch(doc.token(), times, List.of()).andExpect(status().isOk()))
                                .get("created")
                                .size();
        assertThat(together(submit, submit)).containsExactlyInAnyOrder(16, 0);
        assertThat(slots(doc, true)).isEqualTo(16);
    }

    @Test
    void aRetryRacingAWithdrawalNeverReopensTheTime() throws Exception {
        for (int attempt = 0; attempt < 8; attempt++) {
            var doc = doctor(true);
            var time = List.of(at(9, 0));
            String slot =
                    body(batch(doc.token(), time, List.of()))
                            .get("created")
                            .get(0)
                            .get("slotId")
                            .asString();
            Callable<Integer> withdraw =
                    () ->
                            call(delete("/api/doctor/slots/" + slot), doc.token())
                                    .andReturn()
                                    .getResponse()
                                    .getStatus();
            Callable<Integer> retry =
                    () -> batch(doc.token(), time, List.of()).andReturn().getResponse().getStatus();
            assertThat(together(withdraw, retry)).containsExactly(204, 200);
            assertThat(slots(doc, true)).isZero();
        }
    }

    @Test
    void publishesWholeClockChangeDays() throws Exception {
        var rules = ZONE.getRules();
        var first = rules.nextTransition(Instant.now());
        for (var change : List.of(first, rules.nextTransition(first.getInstant()))) {
            var date = change.getDateTimeBefore().toLocalDate();
            var times =
                    range(
                            date.atStartOfDay(ZONE).toInstant(),
                            date.plusDays(1).atStartOfDay(ZONE).toInstant());
            assertThat(times).hasSize(change.isGap() ? 46 : 50);
            var doc = doctor(true);
            var result = body(batch(doc.token(), times, List.of()).andExpect(status().isOk()));
            assertThat(starts(result.get("created"))).isEqualTo(times);
        }
    }

    @Test
    void availabilityTellsDoctorsWithTheSameNameApart() throws Exception {
        var one = doctor(true);
        var two = doctor(true);
        for (var doc : List.of(one, two)) batch(doc.token(), List.of(at(20, 0)), List.of());
        var ids = new ArrayList<String>();
        var rows =
                body(
                        call(
                                get("/api/availability")
                                        .param("from", at(20, 0).toString())
                                        .param("to", at(20, 30).toString())
                                        .param("specialty", "Neurology"),
                                patient()));
        for (var row : rows.get("entries")) {
            assertThat(row.get("doctorName").asString()).isEqualTo("Dr Same Name");
            ids.add(row.get("doctorId").asString());
        }
        assertThat(ids).contains(one.id().toString(), two.id().toString());
        assertThat(rows.get("withdrawn")).isNullOrEmpty();
    }
}
