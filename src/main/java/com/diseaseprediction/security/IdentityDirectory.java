package com.diseaseprediction.security;

import com.diseaseprediction.cache.Cached;
import com.diseaseprediction.repository.UserRepository;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

/**
 * Role and status of an identity for the security chain, behind the method cache (bonus AOP
 * component). Without the cache, every API request reads the user from the database. A user without
 * a profile is not cached, so onboarding takes effect on the next request; status changes evict the
 * entry through {@code @EvictCache} on the admin operations.
 */
@Component
public class IdentityDirectory {

    public static final String CACHE = "identities";

    private final UserRepository userRepository;

    public IdentityDirectory(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    @Cached(cache = CACHE, key = "#identityId", unless = "#result.isEmpty()")
    @Transactional(readOnly = true)
    public Optional<IdentitySnapshot> find(String identityId) {
        return userRepository
                .findByIdentityId(identityId)
                .map(user -> new IdentitySnapshot(user.getId(), user.getRole(), user.getStatus()));
    }

    /** The identity of an app user, to name the cache entry to evict. Not cached. */
    @Transactional(readOnly = true)
    public String identityIdOf(UUID userId) {
        return userRepository.findById(userId).map(user -> user.getIdentityId()).orElse(null);
    }
}
