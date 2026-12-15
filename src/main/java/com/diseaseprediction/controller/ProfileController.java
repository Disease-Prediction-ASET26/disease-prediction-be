package com.diseaseprediction.controller;

import com.diseaseprediction.api.ProfileApi;
import com.diseaseprediction.api.model.AcceptInvitationRequest;
import com.diseaseprediction.api.model.ConsentRequest;
import com.diseaseprediction.api.model.CreateProfileRequest;
import com.diseaseprediction.api.model.InvitationLookupRequest;
import com.diseaseprediction.api.model.InvitationPreview;
import com.diseaseprediction.api.model.Profile;
import com.diseaseprediction.service.invitation.InvitationService;
import com.diseaseprediction.service.profile.ProfileService;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

/**
 * The signed-in user's profile and consent (MDD Iteration 6). Implements the generated {@link
 * ProfileApi} from {@code openapi/profile-api.yaml} and delegates to {@link ProfileService}.
 */
@RestController
public class ProfileController implements ProfileApi {

    private final ProfileService profileService;
    private final InvitationService invitationService;

    public ProfileController(ProfileService profileService, InvitationService invitationService) {
        this.profileService = profileService;
        this.invitationService = invitationService;
    }

    @Override
    public ResponseEntity<Profile> getProfile() {
        return ResponseEntity.ok(profileService.getProfile());
    }

    @Override
    public ResponseEntity<Profile> createProfile(CreateProfileRequest createProfileRequest) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(profileService.createPatientProfile(createProfileRequest));
    }

    /** MDD Iteration 12c: what an invitation link is for, before signing in (public). */
    @Override
    public ResponseEntity<InvitationPreview> lookupInvitation(InvitationLookupRequest request) {
        return ResponseEntity.ok(invitationService.lookup(request));
    }

    /** MDD Iteration 12c: create the profile from an invitation (doctor or administrator). */
    @Override
    public ResponseEntity<Profile> acceptInvitation(AcceptInvitationRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(invitationService.accept(request));
    }

    @Override
    public ResponseEntity<Profile> recordConsent(ConsentRequest consentRequest) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(profileService.recordConsent(consentRequest));
    }
}
