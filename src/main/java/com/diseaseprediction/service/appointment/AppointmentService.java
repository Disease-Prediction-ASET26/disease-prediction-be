package com.diseaseprediction.service.appointment;

import com.diseaseprediction.api.model.BookingRequest;
import com.diseaseprediction.api.model.CalendarEntry;
import com.diseaseprediction.api.model.PublishSlot;
import com.diseaseprediction.api.model.PublishSlots;
import com.diseaseprediction.api.model.PublishedSlots;
import com.diseaseprediction.api.model.SkippedSlot;
import com.diseaseprediction.api.model.VisitCalendar;
import com.diseaseprediction.domain.Doctor;
import com.diseaseprediction.domain.enums.AccessAction;
import com.diseaseprediction.domain.enums.ResourceType;
import com.diseaseprediction.exception.ApiProblemException;
import com.diseaseprediction.security.CurrentUserService;
import com.diseaseprediction.security.access.AuditedAccess;
import com.diseaseprediction.security.access.RequiresActiveConsent;
import com.diseaseprediction.service.profile.ProfileService;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

@Service
@Transactional
public class AppointmentService {
    private static final ZoneId CLINIC_ZONE = ZoneId.of("Europe/Bucharest");
    private static final int MAX_BATCH = 50;

    private final ProfileService profiles;
    private final CurrentUserService current;
    private final JdbcTemplate db;
    private final CalendarQueries queries;

    public AppointmentService(
            ProfileService profiles,
            CurrentUserService current,
            JdbcTemplate db,
            CalendarQueries queries) {
        this.profiles = profiles;
        this.current = current;
        this.db = db;
        this.queries = queries;
    }

    private VisitCalendar calendar(OffsetDateTime from, OffsetDateTime to) {
        if (!from.isBefore(to) || Duration.between(from, to).compareTo(Duration.ofDays(31)) > 0)
            throw new ApiProblemException(
                    HttpStatus.BAD_REQUEST, "invalid-range", "Choose a range of up to 31 days.");
        return new VisitCalendar();
    }

    @AuditedAccess(action = AccessAction.READ, resource = ResourceType.SLOT)
    public VisitCalendar available(OffsetDateTime from, OffsetDateTime to, String specialty) {
        profiles.requirePatient();
        return calendar(from, to)
                .entries(queries.available(from, to, specialty == null ? "" : specialty.strip()));
    }

    @AuditedAccess(action = AccessAction.READ, resource = ResourceType.APPOINTMENT)
    public VisitCalendar schedule(OffsetDateTime from, OffsetDateTime to) {
        Doctor doctor = profiles.requireVerifiedDoctor();
        return calendar(from, to)
                .clinic(doctor.getClinic())
                .entries(queries.schedule(from, to, doctor.getId()))
                .withdrawn(queries.withdrawn(from, to, doctor.getId()));
    }

    @AuditedAccess(action = AccessAction.READ, resource = ResourceType.APPOINTMENT)
    public VisitCalendar mine(OffsetDateTime from, OffsetDateTime to) {
        UUID id = profiles.requirePatient().getId();
        return calendar(from, to).entries(queries.mine(from, to, id));
    }

    private static ApiProblemException missing() {
        return new ApiProblemException(
                HttpStatus.NOT_FOUND, "visit-not-found", "This visit is unavailable.");
    }

    private static ApiProblemException unavailable() {
        return new ApiProblemException(
                HttpStatus.CONFLICT, "slot-unavailable", "That time is no longer available.");
    }

    @AuditedAccess(action = AccessAction.CREATE, resource = ResourceType.SLOT)
    public CalendarEntry publish(PublishSlot request) {
        Doctor doctor = profiles.requireVerifiedDoctor();
        String clinic = doctor.getClinic();
        lockAccounts(doctor.getId(), doctor.getId());
        var start = request.getStartsAt();
        if (!isFutureSlot(start))
            throw new ApiProblemException(
                    HttpStatus.BAD_REQUEST, "invalid-slot", "Choose a future hour or half hour.");
        return insert(doctor, clinic, start).orElseThrow(AppointmentService::unavailable);
    }

    private static boolean isFutureSlot(OffsetDateTime start) {
        return start != null
                && start.getNano() == 0
                && start.toEpochSecond() % 1800 == 0
                && start.isAfter(OffsetDateTime.now());
    }

    /** Empty when the doctor already has an active slot at this time. */
    private Optional<CalendarEntry> insert(Doctor doctor, String clinic, OffsetDateTime start) {
        UUID id = UUID.randomUUID();
        if (db.update(
                        "INSERT INTO appointment_slots(id,doctor_id,starts_at,address) VALUES(?,?,?,?) ON CONFLICT DO NOTHING",
                        id,
                        doctor.getId(),
                        start,
                        clinic)
                == 0) return Optional.empty();
        return Optional.of(
                new CalendarEntry(id, start, doctor.getFullName(), doctor.getSpecialty(), clinic)
                        .doctorId(doctor.getId()));
    }

    /** Publishes the missing times of one clinic day. Existing slots and bookings never change. */
    @AuditedAccess(action = AccessAction.CREATE, resource = ResourceType.SLOT)
    public PublishedSlots publishBatch(PublishSlots request) {
        Doctor doctor = profiles.requireVerifiedDoctor();
        String clinic = doctor.getClinic();
        Set<Instant> starts = clinicDay(request.getStartsAt());
        Set<Instant> reopen = distinct(request.getReopen());
        if (!starts.containsAll(reopen)) throw invalidSlots();
        lockAccounts(doctor.getId(), doctor.getId());
        Map<Instant, SkippedSlot.ReasonEnum> existing =
                queries.lockTimes(doctor.getId(), starts.stream().toList());
        var result = new PublishedSlots(new ArrayList<>(), new ArrayList<>());
        for (Instant instant : starts) {
            var start = instant.atOffset(ZoneOffset.UTC);
            var reason = existing.get(instant);
            if (reason == null
                    || (reason == SkippedSlot.ReasonEnum.WITHDRAWN && reopen.contains(instant)))
                result.addCreatedItem(
                        insert(doctor, clinic, start).orElseThrow(AppointmentService::unavailable));
            else result.addSkippedItem(new SkippedSlot(start, reason));
        }
        return result;
    }

    private static ApiProblemException invalidSlots() {
        return new ApiProblemException(
                HttpStatus.BAD_REQUEST,
                "invalid-slots",
                "Choose distinct future times on the hour or half hour, all on one day.");
    }

    private static Set<Instant> clinicDay(List<OffsetDateTime> times) {
        var starts = distinct(times);
        if (starts.isEmpty()
                || !times.stream().allMatch(AppointmentService::isFutureSlot)
                || starts.stream().map(i -> i.atZone(CLINIC_ZONE).toLocalDate()).distinct().count()
                        != 1) throw invalidSlots();
        return starts;
    }

    /** Compares instants, so one time written with two offsets counts as a duplicate. */
    private static Set<Instant> distinct(List<OffsetDateTime> times) {
        var instants = new TreeSet<Instant>();
        if (times == null) return instants;
        if (times.size() > MAX_BATCH) throw invalidSlots();
        for (var time : times)
            if (time == null || !instants.add(time.toInstant())) throw invalidSlots();
        return instants;
    }

    @AuditedAccess(action = AccessAction.UPDATE, resource = ResourceType.SLOT, resourceId = "#id")
    public void withdraw(UUID id) {
        UUID doctor = profiles.requireVerifiedDoctor().getId();
        if (db.queryForList(
                        "SELECT id FROM appointment_slots WHERE id=? AND doctor_id=? FOR UPDATE",
                        UUID.class,
                        id,
                        doctor)
                .isEmpty()) throw missing();
        if (db.update(
                        """
            UPDATE appointment_slots SET withdrawn_at=now() WHERE id=? AND starts_at>clock_timestamp()
            AND NOT EXISTS (SELECT 1 FROM appointments WHERE slot_id=? AND cancelled_at IS NULL)
            """,
                        id,
                        id)
                == 0) throw unavailable();
    }

    // Serialize writes with account deactivation and other bookings in a consistent order.
    private void lockAccounts(UUID doctor, UUID patient) {
        var ids =
                db.queryForList(
                        "SELECT id FROM users WHERE id IN (?,?) AND status='ACTIVE' ORDER BY id FOR UPDATE",
                        UUID.class,
                        doctor,
                        patient);
        if (!ids.contains(doctor) || !ids.contains(patient)) throw unavailable();
    }

    public record Booking(CalendarEntry entry, boolean created) {}

    private Optional<Booking> findPreviousBooking(UUID patient, UUID key, UUID slot) {
        var previous =
                db.queryForList(
                        "SELECT id FROM appointments WHERE patient_id=? AND request_id=?",
                        UUID.class,
                        patient,
                        key);
        if (previous.isEmpty()) return Optional.empty();
        var existing = queries.visit(previous.getFirst(), false);
        if (!slot.equals(existing.getSlotId()))
            throw new ApiProblemException(
                    HttpStatus.CONFLICT,
                    "request-reused",
                    "This request already identifies another visit.");
        return Optional.of(new Booking(existing, false));
    }

    @AuditedAccess(action = AccessAction.CREATE, resource = ResourceType.APPOINTMENT)
    @RequiresActiveConsent
    public Booking book(BookingRequest request) {
        UUID patient = profiles.requirePatient().getId();
        UUID slot = request.getSlotId();
        UUID key = request.getRequestId();
        if (slot == null || key == null)
            throw new ApiProblemException(
                    HttpStatus.BAD_REQUEST,
                    "invalid-booking",
                    "Select a slot and supply a request ID.");
        UUID doctor =
                db
                        .queryForList(
                                "SELECT doctor_id FROM appointment_slots WHERE id=?",
                                UUID.class,
                                slot)
                        .stream()
                        .findFirst()
                        .orElseThrow(AppointmentService::missing);
        lockAccounts(doctor, patient);
        // Consent can change while waiting for the account lock. Read the latest committed grant.
        if (!Boolean.TRUE.equals(
                db.queryForObject(
                        "SELECT coalesce((SELECT granted FROM consents WHERE patient_id=? ORDER BY recorded_at DESC LIMIT 1), false)",
                        Boolean.class,
                        patient))) throw ApiProblemException.consentRequired(HttpStatus.FORBIDDEN);
        var previous = findPreviousBooking(patient, key, slot);
        if (previous.isPresent()) return previous.get();
        var times =
                db.queryForList(
                        """
            SELECT s.starts_at FROM appointment_slots s JOIN doctors d ON d.user_id=s.doctor_id
            WHERE s.id=? AND d.is_verified AND s.withdrawn_at IS NULL FOR UPDATE OF s
            """,
                        OffsetDateTime.class,
                        slot);
        if (times.isEmpty() || !times.getFirst().isAfter(OffsetDateTime.now())) throw unavailable();
        var start = times.getFirst();
        if (!db.queryForList(
                        "SELECT id FROM appointments WHERE patient_id=? AND starts_at=? AND cancelled_at IS NULL",
                        UUID.class,
                        patient,
                        start)
                .isEmpty())
            throw new ApiProblemException(
                    HttpStatus.CONFLICT,
                    "patient-time-conflict",
                    "You already have a visit at this time.");
        UUID id = UUID.randomUUID();
        if (db.update(
                        "INSERT INTO appointments(id,patient_id,slot_id,starts_at,request_id) VALUES(?,?,?,?,?) ON CONFLICT DO NOTHING",
                        id,
                        patient,
                        slot,
                        start,
                        key)
                == 0) throw unavailable();
        return new Booking(queries.visit(id, false), true);
    }

    @AuditedAccess(
            action = AccessAction.UPDATE,
            resource = ResourceType.APPOINTMENT,
            resourceId = "#id")
    public CalendarEntry cancel(UUID id) {
        boolean doctor =
                current.currentUser().orElseThrow(ApiProblemException::forbidden) instanceof Doctor;
        UUID actor =
                doctor
                        ? profiles.requireVerifiedDoctor().getId()
                        : profiles.requirePatient().getId();
        var slots =
                db.queryForList(
                        """
            SELECT s.id FROM appointment_slots s JOIN appointments a ON a.slot_id=s.id
            WHERE a.id=? AND (a.patient_id=? OR s.doctor_id=?) FOR UPDATE OF s
            """,
                        UUID.class,
                        id,
                        actor,
                        actor);
        if (slots.isEmpty()) throw missing();
        var visit = queries.visit(id, doctor);
        if (visit.getCancelledAt() != null) return visit;
        if (db.update(
                        """
            UPDATE appointments SET cancelled_by=?,cancelled_at=now()
            WHERE id=? AND cancelled_at IS NULL AND starts_at>clock_timestamp()
            """,
                        doctor ? "DOCTOR" : "PATIENT",
                        id)
                == 0)
            throw new ApiProblemException(
                    HttpStatus.CONFLICT,
                    "appointment-started",
                    "This visit can no longer be cancelled.");
        if (doctor)
            db.update(
                    "UPDATE appointment_slots SET withdrawn_at=now() WHERE id=?", slots.getFirst());
        return queries.visit(id, doctor);
    }
}
