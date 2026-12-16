package com.diseaseprediction.service.assessment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.diseaseprediction.api.model.AssessmentRequest;
import com.diseaseprediction.api.model.AssessmentResponse;
import com.diseaseprediction.api.model.FollowUp;
import com.diseaseprediction.api.model.FollowupAnswer;
import com.diseaseprediction.api.model.FollowupRequest;
import com.diseaseprediction.api.model.PredictionResult;
import com.diseaseprediction.api.model.RedFlag;
import com.diseaseprediction.api.model.SymptomEntry;
import com.diseaseprediction.api.model.Urgency;
import com.diseaseprediction.domain.Patient;
import com.diseaseprediction.domain.StoredAssessment;
import com.diseaseprediction.exception.ApiProblemException;
import com.diseaseprediction.exception.InvalidAssessmentRequestException;
import com.diseaseprediction.service.prediction.PredictionClient;
import com.diseaseprediction.service.profile.ProfileService;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import io.micrometer.tracing.Tracer;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

class AssessmentApiServiceTest {

    /** The service with storage and the patient lookup stubbed: these tests cover the logic. */
    static AssessmentApiService serviceWith(PredictionClient client) {
        return serviceWith(client, null);
    }

    private static AssessmentApiService serviceWith(
            PredictionClient client, MeterRegistry meterRegistry) {
        Patient patient = Mockito.mock(Patient.class);
        Mockito.when(patient.getId()).thenReturn(UUID.randomUUID());
        ProfileService profiles = Mockito.mock(ProfileService.class);
        Mockito.when(profiles.requireConsentingPatient()).thenReturn(patient);
        StoredAssessment stored = Mockito.mock(StoredAssessment.class);
        Mockito.when(stored.getId()).thenReturn(UUID.randomUUID());
        AssessmentHistoryService history = Mockito.mock(AssessmentHistoryService.class);
        Mockito.when(
                        history.create(
                                Mockito.any(),
                                Mockito.any(),
                                Mockito.any(),
                                Mockito.anyInt(),
                                Mockito.any(),
                                Mockito.anyBoolean()))
                .thenReturn(stored);
        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        if (meterRegistry != null) {
            beanFactory.addBean("meterRegistry", meterRegistry);
        }
        return new AssessmentApiService(
                client,
                profiles,
                history,
                new AssessmentSnapshots(JsonMapper.builder().build()),
                beanFactory.getBeanProvider(Tracer.class),
                beanFactory.getBeanProvider(MeterRegistry.class));
    }

    @Test
    void recordsBoundedProfileAndPersistenceStageMetrics() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AssessmentApiService service =
                serviceWith(clientReturning(new PredictionResult()), registry);

        service.runAssessment(
                new AssessmentRequest()
                        .freeText("private clinical note")
                        .symptomEntries(List.of()));

        var stageTimers = registry.find("disease_prediction_backend_stage_duration").timers();
        assertEquals(6, stageTimers.size());
        for (Timer timer : stageTimers) {
            assertEquals(
                    List.of("stage"),
                    timer.getId().getTags().stream().map(tag -> tag.getKey()).toList());
        }
        assertEquals(
                1,
                registry.get("disease_prediction_backend_stage_duration")
                        .tag("stage", "profile.lookup")
                        .timer()
                        .count());
        assertEquals(
                1,
                registry.get("disease_prediction_backend_stage_duration")
                        .tag("stage", "persistence.create")
                        .timer()
                        .count());
        assertEquals(
                0,
                registry.get("disease_prediction_backend_stage_duration")
                        .tag("stage", "persistence.update")
                        .timer()
                        .count());
    }

    @Test
    void recordsStageFailuresWithOnlyTheFixedStageLabel() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        Patient patient = Mockito.mock(Patient.class);
        ProfileService profiles = Mockito.mock(ProfileService.class);
        Mockito.when(profiles.requireConsentingPatient()).thenReturn(patient);
        AssessmentHistoryService history = Mockito.mock(AssessmentHistoryService.class);
        Mockito.when(
                        history.create(
                                Mockito.any(),
                                Mockito.any(),
                                Mockito.any(),
                                Mockito.anyInt(),
                                Mockito.any(),
                                Mockito.anyBoolean()))
                .thenAnswer(
                        invocation -> {
                            throw new IllegalStateException("private failure detail");
                        });
        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("meterRegistry", registry);
        AssessmentApiService service =
                new AssessmentApiService(
                        clientReturning(new PredictionResult()),
                        profiles,
                        history,
                        new AssessmentSnapshots(JsonMapper.builder().build()),
                        beanFactory.getBeanProvider(Tracer.class),
                        beanFactory.getBeanProvider(MeterRegistry.class));

        IllegalStateException failure =
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                service.runAssessment(
                                        new AssessmentRequest()
                                                .freeText("private clinical note")
                                                .symptomEntries(List.of())));

        assertEquals("private failure detail", failure.getMessage());
        var stageCounters = registry.find("disease_prediction_backend_stage_failures").counters();
        assertEquals(6, stageCounters.size());
        for (var counter : stageCounters) {
            assertEquals(
                    List.of("stage"),
                    counter.getId().getTags().stream().map(tag -> tag.getKey()).toList());
        }
        assertEquals(
                1,
                registry.get("disease_prediction_backend_stage_failures")
                        .tag("stage", "persistence.create")
                        .counter()
                        .count());
        assertEquals(
                0,
                registry.get("disease_prediction_backend_stage_failures")
                        .tag("stage", "profile.lookup")
                        .counter()
                        .count());
    }

    @Test
    void doesNotCountExpectedClientProblemsAsStageFailures() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ProfileService profiles = Mockito.mock(ProfileService.class);
        Mockito.when(profiles.requireConsentingPatient())
                .thenThrow(ApiProblemException.profileNotFound());
        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("meterRegistry", registry);
        AssessmentApiService service =
                new AssessmentApiService(
                        clientReturning(new PredictionResult()),
                        profiles,
                        Mockito.mock(AssessmentHistoryService.class),
                        new AssessmentSnapshots(JsonMapper.builder().build()),
                        beanFactory.getBeanProvider(Tracer.class),
                        beanFactory.getBeanProvider(MeterRegistry.class));

        assertThrows(
                ApiProblemException.class,
                () ->
                        service.runAssessment(
                                new AssessmentRequest()
                                        .freeText("cough")
                                        .symptomEntries(List.of())));

        assertEquals(
                0,
                registry.get("disease_prediction_backend_stage_failures")
                        .tag("stage", "profile.lookup")
                        .counter()
                        .count());
    }

    @Test
    void exportsDashboardCompatiblePrometheusHistogramWithoutClinicalLabels() {
        PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        AssessmentApiService service =
                serviceWith(clientReturning(new PredictionResult()), registry);

        service.runAssessment(
                new AssessmentRequest()
                        .freeText("private clinical note")
                        .symptomEntries(List.of()));

        String scrape = registry.scrape();
        assertTrue(scrape.contains("disease_prediction_backend_stage_duration_seconds_bucket"));
        assertTrue(scrape.contains("disease_prediction_backend_stage_failures_total"));
        assertTrue(scrape.contains("stage=\"profile.lookup\""));
        assertTrue(scrape.contains("stage=\"persistence.create\""));
        assertFalse(scrape.contains("private clinical note"));
        registry.close();
    }

    /** Records what the follow-up path forwarded to the prediction client. */
    private static final class RecordingPredictionClient implements PredictionClient {
        List<String> lastConfirmed;
        List<String> lastDenied;
        int lastRounds = -1;
        PredictionResult followUpResult = new PredictionResult();

        @Override
        public PredictionResult predict(String freeText, List<SymptomEntry> symptomEntries) {
            throw new AssertionError("predict() must not be called on the follow-up path.");
        }

        @Override
        public PredictionResult predictFollowUp(
                List<String> confirmedSymptoms, List<String> deniedSymptoms, int roundsUsed) {
            this.lastConfirmed = new ArrayList<>(confirmedSymptoms);
            this.lastDenied = new ArrayList<>(deniedSymptoms);
            this.lastRounds = roundsUsed;
            return followUpResult;
        }
    }

    /** A client whose initial prediction carries the given urgency. */
    private static PredictionClient clientReturning(PredictionResult result) {
        return new PredictionClient() {
            @Override
            public PredictionResult predict(String freeText, List<SymptomEntry> symptomEntries) {
                return result;
            }

            @Override
            public PredictionResult predictFollowUp(
                    List<String> confirmed, List<String> denied, int roundsUsed) {
                return result;
            }
        };
    }

    private static PredictionResult resultWithUrgency(Urgency urgency) {
        return new PredictionResult()
                .predictions(List.of())
                .redFlags(
                        urgency == null
                                ? List.of()
                                : List.of(
                                        new RedFlag()
                                                .name("rule")
                                                .urgency(urgency)
                                                .message("message")
                                                .matchedSymptoms(List.of("chest_pain"))))
                .highestUrgency(urgency);
    }

    private static AssessmentResponse assess(PredictionResult result) {
        AssessmentApiService service = serviceWith(clientReturning(result));
        return service.runAssessment(
                new AssessmentRequest().freeText("chest pain").symptomEntries(List.of()));
    }

    @Test
    void emergencyUrgencyFromThePredictionServiceSetsEmergencyDetected() {
        PredictionResult result = resultWithUrgency(Urgency.EMERGENCY);

        AssessmentResponse response = assess(result);

        assertTrue(response.getEmergencyDetected());
        // The result is relayed so the client can show the red flags; it leads with the alert.
        assertSame(result, response.getResult());
        assertEquals(Urgency.EMERGENCY, response.getResult().getHighestUrgency());
    }

    @Test
    void urgentUrgencyIsNotAnEmergency() {
        AssessmentResponse response = assess(resultWithUrgency(Urgency.URGENT));

        assertFalse(response.getEmergencyDetected());
        assertEquals(Urgency.URGENT, response.getResult().getHighestUrgency());
    }

    @Test
    void noRedFlagMeansNoEmergencyEvenForAlarmingWords() {
        // The backend keeps no keyword list: "chest pain" alone is not an emergency unless the
        // prediction service says so.
        AssessmentResponse response = assess(resultWithUrgency(null));

        assertFalse(response.getEmergencyDetected());
        assertNull(response.getResult().getHighestUrgency());
    }

    @Test
    void followUpRelaysEmergencyUrgency() {
        AssessmentApiService service =
                serviceWith(clientReturning(resultWithUrgency(Urgency.EMERGENCY)));

        AssessmentResponse response =
                service.continueAssessment(
                        new FollowupRequest()
                                .confirmedSymptoms(new ArrayList<>(List.of("chest_pain")))
                                .roundsUsed(0)
                                .answer(new FollowupAnswer().symptom("sweating").present(true)));

        assertTrue(response.getEmergencyDetected());
    }

    @Test
    void followUpYesAnswerAddsToConfirmedAndCountsTheRound() {
        RecordingPredictionClient client = new RecordingPredictionClient();
        AssessmentApiService service = serviceWith(client);

        FollowupRequest request =
                new FollowupRequest()
                        .confirmedSymptoms(new ArrayList<>(List.of("cough")))
                        .deniedSymptoms(new ArrayList<>())
                        .roundsUsed(0)
                        .answer(new FollowupAnswer().symptom("high_fever").present(true));

        var response = service.continueAssessment(request);

        assertFalse(response.getEmergencyDetected());
        assertEquals(List.of("cough", "high_fever"), client.lastConfirmed);
        assertEquals(List.of(), client.lastDenied);
        assertEquals(1, client.lastRounds);
    }

    @Test
    void followUpNoAnswerAddsToDeniedAndCountsTheRound() {
        RecordingPredictionClient client = new RecordingPredictionClient();
        AssessmentApiService service = serviceWith(client);

        FollowupRequest request =
                new FollowupRequest()
                        .confirmedSymptoms(new ArrayList<>(List.of("cough")))
                        .deniedSymptoms(new ArrayList<>())
                        .roundsUsed(1)
                        .answer(new FollowupAnswer().symptom("high_fever").present(false));

        service.continueAssessment(request);

        assertEquals(List.of("cough"), client.lastConfirmed);
        assertEquals(List.of("high_fever"), client.lastDenied);
        assertEquals(2, client.lastRounds);
    }

    @Test
    void followUpWithoutAnswerJustReRanksTheCarriedSymptoms() {
        RecordingPredictionClient client = new RecordingPredictionClient();
        client.followUpResult =
                new PredictionResult()
                        .needsFollowUp(true)
                        .followUp(new FollowUp().symptom("chills").question("Do you have chills?"));
        AssessmentApiService service = serviceWith(client);

        FollowupRequest request =
                new FollowupRequest()
                        .confirmedSymptoms(new ArrayList<>(List.of("cough")))
                        .roundsUsed(0);

        var response = service.continueAssessment(request);

        assertEquals(List.of("cough"), client.lastConfirmed);
        assertEquals(0, client.lastRounds);
        assertTrue(response.getResult().getNeedsFollowUp());
    }

    @Test
    void followUpWithNoConfirmedSymptomsIsRejected() {
        RecordingPredictionClient client = new RecordingPredictionClient();
        AssessmentApiService service = serviceWith(client);

        FollowupRequest request =
                new FollowupRequest().confirmedSymptoms(new ArrayList<>()).roundsUsed(0);

        assertThrows(
                InvalidAssessmentRequestException.class, () -> service.continueAssessment(request));
    }
}
