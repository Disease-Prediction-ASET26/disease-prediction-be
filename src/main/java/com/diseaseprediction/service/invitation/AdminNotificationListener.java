package com.diseaseprediction.service.invitation;

import com.diseaseprediction.domain.User;
import com.diseaseprediction.domain.enums.AccountStatus;
import com.diseaseprediction.domain.enums.UserRole;
import com.diseaseprediction.repository.UserRepository;
import com.diseaseprediction.service.mail.EmailMessage;
import com.diseaseprediction.service.mail.EmailSender;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.List;

/**
 * Tells every active administrator that a doctor waits for verification (MDD Iteration 12c), so
 * reports do not sit unrouted until someone happens to open the console. The email names the doctor
 * and the specialty only; the licence number is checked in the console. A failed email is logged;
 * the Overview and the Doctors page still show the doctor.
 */
@Component
public class AdminNotificationListener {

    static final String SUBJECT = "A doctor is waiting for verification";

    private static final Logger log = LoggerFactory.getLogger(AdminNotificationListener.class);

    private final UserRepository userRepository;
    private final EmailSender emailSender;
    private final InvitationProperties properties;

    public AdminNotificationListener(
            UserRepository userRepository,
            EmailSender emailSender,
            InvitationProperties properties) {
        this.userRepository = userRepository;
        this.emailSender = emailSender;
        this.properties = properties;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onDoctorAwaitingVerification(DoctorAwaitingVerification event) {
        List<User> admins =
                userRepository.findByRoleAndStatus(UserRole.ADMIN, AccountStatus.ACTIVE);
        String body = body(event);
        int sent = 0;
        for (User admin : admins) {
            try {
                emailSender.send(new EmailMessage(admin.getEmail(), SUBJECT, body));
                sent++;
            } catch (RuntimeException failure) {
                log.warn(
                        "Could not tell administrator {} about doctor {} ({})",
                        admin.getId(),
                        event.doctorId(),
                        failure.getClass().getSimpleName());
            }
        }
        log.info(
                "Doctor {} awaits verification; {} of {} administrator(s) emailed",
                event.doctorId(),
                sent,
                admins.size());
    }

    private String body(DoctorAwaitingVerification event) {
        return """
                Hello,

                %s (%s) accepted the invitation to Pocket Doc and is waiting for verification.
                Patient reports reach them only after an administrator has checked their licence
                number and verified the account.

                Review the doctor here:
                %s

                You get this email because you are an administrator of Pocket Doc.
                """
                .formatted(
                        event.fullName(), event.specialty(), properties.pageUrl("admin/doctors"));
    }
}
