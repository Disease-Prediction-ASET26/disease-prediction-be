package com.diseaseprediction.controller;

import com.diseaseprediction.api.AppointmentsApi;
import com.diseaseprediction.api.model.BookingRequest;
import com.diseaseprediction.api.model.CalendarEntry;
import com.diseaseprediction.api.model.PublishSlot;
import com.diseaseprediction.api.model.PublishSlots;
import com.diseaseprediction.api.model.PublishedSlots;
import com.diseaseprediction.api.model.VisitCalendar;
import com.diseaseprediction.service.appointment.AppointmentService;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

import java.time.OffsetDateTime;
import java.util.UUID;

@RestController
public class AppointmentController implements AppointmentsApi {
    private final AppointmentService service;

    public AppointmentController(AppointmentService service) {
        this.service = service;
    }

    @Override
    public ResponseEntity<CalendarEntry> publishSlot(PublishSlot request) {
        return ResponseEntity.status(201).body(service.publish(request));
    }

    @Override
    public ResponseEntity<PublishedSlots> publishSlots(PublishSlots request) {
        return ResponseEntity.ok(service.publishBatch(request));
    }

    @Override
    public ResponseEntity<Void> withdrawSlot(UUID id) {
        service.withdraw(id);
        return ResponseEntity.noContent().build();
    }

    @Override
    public ResponseEntity<VisitCalendar> doctorSchedule(OffsetDateTime from, OffsetDateTime to) {
        return ResponseEntity.ok(service.schedule(from, to));
    }

    @Override
    public ResponseEntity<VisitCalendar> availability(
            OffsetDateTime from, OffsetDateTime to, String specialty) {
        return ResponseEntity.ok(service.available(from, to, specialty));
    }

    @Override
    public ResponseEntity<VisitCalendar> myAppointments(OffsetDateTime from, OffsetDateTime to) {
        return ResponseEntity.ok(service.mine(from, to));
    }

    @Override
    public ResponseEntity<CalendarEntry> bookAppointment(BookingRequest request) {
        var result = service.book(request);
        return ResponseEntity.status(result.created() ? 201 : 200).body(result.entry());
    }

    @Override
    public ResponseEntity<CalendarEntry> cancelAppointment(UUID id) {
        return ResponseEntity.ok(service.cancel(id));
    }
}
