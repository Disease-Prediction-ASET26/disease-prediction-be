package com.diseaseprediction.repository;

import com.diseaseprediction.domain.UserInvitation;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Invitations for doctors and administrators (MDD Iteration 12c). */
public interface UserInvitationRepository extends JpaRepository<UserInvitation, UUID> {

    Optional<UserInvitation> findByTokenHash(String tokenHash);

    /** The open invitation for an address, ignoring case; the database allows at most one. */
    @Query(
            "SELECT i FROM UserInvitation i WHERE lower(i.email) = lower(:email)"
                    + " AND i.status = com.diseaseprediction.domain.enums.InvitationStatus.PENDING")
    Optional<UserInvitation> findPendingByEmail(@Param("email") String email);

    /** Open invitations for the first administrator, issued from configuration. */
    @Query(
            "SELECT i FROM UserInvitation i WHERE i.invitedBy IS NULL"
                    + " AND i.role = com.diseaseprediction.domain.enums.UserRole.ADMIN"
                    + " AND i.status = com.diseaseprediction.domain.enums.InvitationStatus.PENDING")
    List<UserInvitation> findPendingBootstrapInvitations();

    List<UserInvitation> findAllByOrderByCreatedAtDesc();
}
