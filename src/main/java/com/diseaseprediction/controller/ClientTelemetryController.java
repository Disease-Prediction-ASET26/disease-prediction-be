package com.diseaseprediction.controller;

import com.diseaseprediction.api.ClientTelemetryApi;
import com.diseaseprediction.observability.ClientTelemetryService;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

import tools.jackson.databind.JsonNode;

/** Accepts fixed client error categories without storing or logging the request body. */
@RestController
public class ClientTelemetryController implements ClientTelemetryApi {
    private final ClientTelemetryService telemetry;

    public ClientTelemetryController(ClientTelemetryService telemetry) {
        this.telemetry = telemetry;
    }

    @Override
    public ResponseEntity<Void> reportClientError(JsonNode payload) {
        return telemetry.accept(payload)
                ? ResponseEntity.noContent().build()
                : ResponseEntity.badRequest().build();
    }
}
