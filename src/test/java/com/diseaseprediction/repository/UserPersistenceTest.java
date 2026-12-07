package com.diseaseprediction.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.diseaseprediction.TestcontainersConfiguration;
import com.diseaseprediction.domain.AccountStatusEvent;
import com.diseaseprediction.domain.Administrator;
import com.diseaseprediction.domain.Consent;
import com.diseaseprediction.domain.Doctor;
import com.diseaseprediction.domain.Patient;
import com.diseaseprediction.domain.User;
import com.diseaseprediction.domain.enums.AccountStatus;
import com.diseaseprediction.domain.enums.UserRole;
import com.diseaseprediction.security.FieldEncryptor;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Validates MDD Iteration 5 against a real PostgreSQL: the Flyway V1 + V2 schema, JOINED
 * inheritance with the role discriminator, unique keys, cascade deletion, the consent history and
 * field-level encryption of personal data. Hibernate runs with ddl-auto=validate, so the context
 * only starts if the entities match the migration.
 */
@DataJpaTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({TestcontainersConfiguration.class, FieldEncryptor.class})
class UserPersistenceTest {

    @Autowired private UserRepository userRepository;
    @Autowired private PatientRepository patientRepository;
    @Autowired private DoctorRepository doctorRepository;
    @Autowired private ConsentRepository consentRepository;
    @Autowired private EntityManager entityManager;

    @Test
    void patientIsStoredInUsersAndPatientsWithRolePatient() {
        Patient patient =
                patientRepository.saveAndFlush(
                        new Patient(
                                "kc-patient-1",
                                "ana@example.com",
                                "Ana Pop",
                                LocalDate.of(1990, 5, 1)));

        assertThat(roleInUsersTable(patient.getId())).isEqualTo("PATIENT");
        assertThat(countRows("patients", "user_id", patient.getId())).isEqualTo(1);
        assertThat(countRows("doctors", "user_id", patient.getId())).isZero();
    }

    @Test
    void doctorAndAdministratorGetTheirOwnTypeTables() {
        Doctor doctor =
                doctorRepository.saveAndFlush(
                        new Doctor(
                                "kc-doctor-1",
                                "dr@example.com",
                                "Dr. Ion",
                                "Cardiology",
                                "LIC-001"));
        Administrator admin =
                userRepository.saveAndFlush(
                        new Administrator("kc-admin-1", "admin@example.com", "Admin"));

        assertThat(roleInUsersTable(doctor.getId())).isEqualTo("DOCTOR");
        assertThat(countRows("doctors", "user_id", doctor.getId())).isEqualTo(1);
        assertThat(roleInUsersTable(admin.getId())).isEqualTo("ADMIN");
        assertThat(countRows("administrators", "user_id", admin.getId())).isEqualTo(1);
    }

    @Test
    void findByIdentityIdReturnsTheConcreteTypeWithItsRole() {
        patientRepository.saveAndFlush(
                new Patient("kc-patient-2", "maria@example.com", "Maria", null));
        entityManager.clear();

        User found = userRepository.findByIdentityId("kc-patient-2").orElseThrow();

        assertThat(found).isInstanceOf(Patient.class);
        assertThat(found.getRole()).isEqualTo(UserRole.PATIENT);
    }

    @Test
    void duplicateIdentityIdIsRejected() {
        patientRepository.saveAndFlush(new Patient("kc-same", "a@example.com", "A", null));

        assertThatThrownBy(
                        () ->
                                patientRepository.saveAndFlush(
                                        new Patient("kc-same", "b@example.com", "B", null)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void duplicateLicenseNumberIsRejected() {
        doctorRepository.saveAndFlush(
                new Doctor("kc-doc-a", "a@example.com", "Dr. A", "Neurology", "LIC-DUP"));

        assertThatThrownBy(
                        () ->
                                doctorRepository.saveAndFlush(
                                        new Doctor(
                                                "kc-doc-b",
                                                "b@example.com",
                                                "Dr. B",
                                                "Neurology",
                                                "LIC-DUP")))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void grantThenRevokeKeepsBothRowsAndCurrentConsentIsRevoked() {
        Patient patient =
                patientRepository.save(new Patient("kc-consent", "c@example.com", "C", null));
        patient.giveConsent();
        patient.revokeConsent();
        patientRepository.saveAndFlush(patient);
        entityManager.clear();

        Patient reloaded = patientRepository.findById(patient.getId()).orElseThrow();
        Consent current =
                consentRepository.findFirstByPatientOrderByRecordedAtDesc(reloaded).orElseThrow();

        assertThat(countRows("consents", "patient_id", patient.getId())).isEqualTo(2);
        assertThat(reloaded.getConsents()).hasSize(2);
        assertThat(reloaded.hasActiveConsent()).isFalse();
        assertThat(current.isGranted()).isFalse();
    }

    @Test
    void deletingTheUserRowCascadesToProfileAndConsents() {
        Patient patient =
                patientRepository.save(new Patient("kc-delete", "d@example.com", "D", null));
        patient.giveConsent();
        patientRepository.saveAndFlush(patient);
        UUID id = patient.getId();
        entityManager.clear();

        // Delete in SQL to prove the cascade is enforced by the database (FR-G2), not by JPA.
        entityManager
                .createNativeQuery("DELETE FROM users WHERE id = :id")
                .setParameter("id", id)
                .executeUpdate();

        assertThat(countRows("users", "id", id)).isZero();
        assertThat(countRows("patients", "user_id", id)).isZero();
        assertThat(countRows("consents", "patient_id", id)).isZero();
    }

    @Test
    void personalDataIsEncryptedInTheDatabaseAndReadableThroughTheEntity() {
        Patient patient =
                patientRepository.saveAndFlush(
                        new Patient(
                                "kc-encrypted",
                                "e@example.com",
                                "Elena Ionescu",
                                LocalDate.of(1985, 3, 14)));
        entityManager.clear();

        String rawName = rawColumn("users", "full_name", "id", patient.getId());
        String rawBirthDate = rawColumn("patients", "date_of_birth", "user_id", patient.getId());

        assertThat(rawName).startsWith("v1:").doesNotContain("Elena");
        assertThat(rawBirthDate).startsWith("v1:").doesNotContain("1985");

        Patient reloaded = patientRepository.findById(patient.getId()).orElseThrow();
        assertThat(reloaded.getFullName()).isEqualTo("Elena Ionescu");
        assertThat(reloaded.getDateOfBirth()).isEqualTo(LocalDate.of(1985, 3, 14));
    }

    @Test
    void accountStatusAndItsHistoryAreStoredWithAnEncryptedReason() {
        Administrator admin =
                userRepository.saveAndFlush(
                        new Administrator("kc-status-admin", "sa@example.com", "Status Admin"));
        Patient patient =
                patientRepository.saveAndFlush(
                        new Patient("kc-status", "s@example.com", "S", null));
        assertThat(rawColumn("users", "status", "id", patient.getId())).isEqualTo("ACTIVE");

        patient.deactivate("Sent abusive messages", admin);
        patientRepository.saveAndFlush(patient);
        patient.reactivate(admin);
        patientRepository.saveAndFlush(patient);
        entityManager.clear();

        assertThat(rawColumn("users", "status", "id", patient.getId())).isEqualTo("ACTIVE");
        assertThat(countRows("account_status_events", "user_id", patient.getId())).isEqualTo(2);
        String rawReason =
                (String)
                        entityManager
                                .createNativeQuery(
                                        "SELECT reason FROM account_status_events WHERE user_id"
                                                + " = :id AND status = 'DEACTIVATED'")
                                .setParameter("id", patient.getId())
                                .getSingleResult();
        assertThat(rawReason).startsWith("v1:").doesNotContain("abusive");

        Patient reloaded = patientRepository.findById(patient.getId()).orElseThrow();
        assertThat(reloaded.getStatusEvents())
                .extracting(
                        AccountStatusEvent::getStatus,
                        AccountStatusEvent::getReason,
                        AccountStatusEvent::getChangedBy)
                .containsExactly(
                        tuple(AccountStatus.DEACTIVATED, "Sent abusive messages", admin.getId()),
                        tuple(AccountStatus.ACTIVE, null, admin.getId()));
    }

    @Test
    void aDeactivationWithoutAReasonIsRejectedByTheDatabase() {
        Patient patient =
                patientRepository.saveAndFlush(
                        new Patient("kc-no-reason", "n@example.com", "N", null));

        assertThatThrownBy(
                        () ->
                                entityManager
                                        .createNativeQuery(
                                                "INSERT INTO account_status_events (id, user_id,"
                                                        + " status, changed_at) VALUES"
                                                        + " (gen_random_uuid(), :id,"
                                                        + " 'DEACTIVATED', now())")
                                        .setParameter("id", patient.getId())
                                        .executeUpdate())
                .isInstanceOf(PersistenceException.class);
    }

    private String rawColumn(String table, String column, String idColumn, UUID id) {
        return (String)
                entityManager
                        .createNativeQuery(
                                "SELECT " + column + " FROM " + table + " WHERE " + idColumn
                                        + " = :id")
                        .setParameter("id", id)
                        .getSingleResult();
    }

    private String roleInUsersTable(UUID id) {
        return (String)
                entityManager
                        .createNativeQuery("SELECT role FROM users WHERE id = :id")
                        .setParameter("id", id)
                        .getSingleResult();
    }

    private long countRows(String table, String idColumn, UUID id) {
        Number count =
                (Number)
                        entityManager
                                .createNativeQuery(
                                        "SELECT count(*) FROM "
                                                + table
                                                + " WHERE "
                                                + idColumn
                                                + " = :id")
                                .setParameter("id", id)
                                .getSingleResult();
        return count.longValue();
    }
}
