package com.diseaseprediction.controller;

import com.diseaseprediction.api.DoctorInboxApi;
import com.diseaseprediction.api.model.DoctorReportDetail;
import com.diseaseprediction.api.model.DoctorReportSummary;
import com.diseaseprediction.api.model.ReviewReportRequest;
import com.diseaseprediction.service.doctor.DoctorInboxService;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Web entry point for the specialist inbox (MDD Iteration 12, FR-D1).
 *
 * <p>Contract-first: implements the generated {@link DoctorInboxApi} from {@code
 * src/main/resources/openapi/doctor-api.yaml}. A thin pass-through that delegates all
 * orchestration, validation and access control to {@link DoctorInboxService}.
 */
@RestController
public class DoctorInboxController implements DoctorInboxApi {

    private final DoctorInboxService doctorInboxService;

    public DoctorInboxController(DoctorInboxService doctorInboxService) {
        this.doctorInboxService = doctorInboxService;
    }

    /** The reports routed to the signed-in doctor, newest first. */
    @Override
    public ResponseEntity<List<DoctorReportSummary>> listDoctorReports() {
        return ResponseEntity.ok(doctorInboxService.listReports());
    }

    /** Open one report; a SENT report becomes OPENED. */
    @Override
    public ResponseEntity<DoctorReportDetail> openDoctorReport(UUID reportId) {
        return ResponseEntity.ok(doctorInboxService.openReport(reportId));
    }

    /** Review a report with clinical notes; the report becomes REVIEWED. */
    @Override
    public ResponseEntity<DoctorReportDetail> reviewDoctorReport(
            UUID reportId, ReviewReportRequest reviewReportRequest) {
        return ResponseEntity.ok(doctorInboxService.reviewReport(reportId, reviewReportRequest));
    }
}
