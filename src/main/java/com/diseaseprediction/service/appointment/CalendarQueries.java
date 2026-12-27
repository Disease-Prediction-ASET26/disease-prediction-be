package com.diseaseprediction.service.appointment;

import com.diseaseprediction.api.model.CalendarEntry;
import com.diseaseprediction.domain.User;
import com.diseaseprediction.repository.UserRepository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Resolve names through the encrypted User mapping, in one batch per calendar. */
@Repository
public class CalendarQueries {
    private final JdbcTemplate db;
    private final UserRepository users;

    public CalendarQueries(JdbcTemplate db, UserRepository users) {
        this.db = db;
        this.users = users;
    }

    private static final String COLUMNS =
            """
        SELECT s.id, s.starts_at, s.doctor_id, s.address, d.specialty,
               a.id AS visit, a.patient_id, a.cancelled_at, a.cancelled_by
        FROM appointment_slots s JOIN doctors d ON d.user_id=s.doctor_id
        """;
    private static final String OPEN =
            COLUMNS
                    + """
        JOIN users u ON u.id=s.doctor_id
        LEFT JOIN appointments a ON a.slot_id=s.id AND a.cancelled_at IS NULL
        WHERE a.id IS NULL AND s.withdrawn_at IS NULL AND s.starts_at>now()
          AND d.is_verified AND u.status='ACTIVE'
        """;
    private static final String VISITS =
            COLUMNS + " JOIN appointments a ON a.slot_id=s.id WHERE TRUE ";
    private static final String RANGE = " AND s.starts_at>=? AND s.starts_at<? ";
    private static final String ORDER = " ORDER BY starts_at, id, visit";

    public List<CalendarEntry> available(OffsetDateTime from, OffsetDateTime to, String specialty) {
        return read(
                false,
                OPEN + RANGE + " AND (?='' OR d.specialty=?)" + ORDER,
                from,
                to,
                specialty,
                specialty);
    }

    public List<CalendarEntry> mine(OffsetDateTime from, OffsetDateTime to, UUID patient) {
        return read(false, VISITS + RANGE + " AND a.patient_id=?" + ORDER, from, to, patient);
    }

    public List<CalendarEntry> schedule(OffsetDateTime from, OffsetDateTime to, UUID doctor) {
        // A cancelled visit remains in history even after its time becomes open again.
        return read(
                true,
                OPEN
                        + RANGE
                        + " AND s.doctor_id=? UNION ALL "
                        + VISITS
                        + RANGE
                        + " AND s.doctor_id=?"
                        + ORDER,
                from,
                to,
                doctor,
                from,
                to,
                doctor);
    }

    public CalendarEntry visit(UUID visit, boolean doctor) {
        return read(doctor, VISITS + " AND a.id=?", visit).getFirst();
    }

    private record Row(UUID doctor, UUID patient, CalendarEntry entry) {}

    private List<CalendarEntry> read(boolean showPatient, String sql, Object... args) {
        var rows =
                db.query(
                        sql,
                        (rs, i) ->
                                new Row(
                                        rs.getObject("doctor_id", UUID.class),
                                        showPatient ? rs.getObject("patient_id", UUID.class) : null,
                                        new CalendarEntry()
                                                .slotId(rs.getObject("id", UUID.class))
                                                .startsAt(
                                                        rs.getObject(
                                                                "starts_at", OffsetDateTime.class))
                                                .address(rs.getString("address"))
                                                .specialty(rs.getString("specialty"))
                                                .appointmentId(rs.getObject("visit", UUID.class))
                                                .cancelledAt(
                                                        rs.getObject(
                                                                "cancelled_at",
                                                                OffsetDateTime.class))
                                                .cancelledBy(rs.getString("cancelled_by"))),
                        args);
        var ids =
                rows.stream()
                        .flatMap(r -> Stream.ofNullable(r.patient()))
                        .collect(Collectors.toSet());
        rows.forEach(r -> ids.add(r.doctor()));
        var names =
                users.findAllById(ids).stream()
                        .collect(Collectors.toMap(User::getId, User::getFullName));
        return rows.stream()
                .map(
                        r ->
                                r.entry()
                                        .doctorName(names.get(r.doctor()))
                                        .patientName(
                                                r.patient() == null
                                                        ? null
                                                        : names.get(r.patient())))
                .toList();
    }
}
