package com.diseaseprediction.repository;

import com.diseaseprediction.domain.User;
import com.diseaseprediction.domain.enums.AccountStatus;
import com.diseaseprediction.domain.enums.UserRole;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserRepository extends JpaRepository<User, UUID> {
    /** Finds the user linked to an identity-provider account (the token's "sub" claim). */
    Optional<User> findByIdentityId(String identityId);

    /** Whether any account uses this email, ignoring case (MDD Iteration 12c, invitations). */
    boolean existsByEmailIgnoreCase(String email);

    /** Whether an account with this role and status exists, e.g. an active administrator. */
    boolean existsByRoleAndStatus(UserRole role, AccountStatus status);

    /** E.g. the active administrators, to tell them a doctor waits for verification. */
    List<User> findByRoleAndStatus(UserRole role, AccountStatus status);
}
