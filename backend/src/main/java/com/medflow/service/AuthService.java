package com.medflow.service;

import com.google.api.client.googleapis.auth.oauth2.GoogleIdToken;
import com.google.api.client.googleapis.auth.oauth2.GoogleIdTokenVerifier;
import com.medflow.dto.AuthResponse;
import com.medflow.dto.LoginRequest;
import com.medflow.dto.PatientRequest;
import com.medflow.dto.PatientResponse;
import com.medflow.dto.RegisterRequest;
import com.medflow.entity.AuditAction;
import com.medflow.entity.User;
import com.medflow.exception.ResourceNotFoundException;
import com.medflow.security.CustomUserDetails;
import com.medflow.security.JwtService;
import java.io.IOException;
import java.security.GeneralSecurityException;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AuthService {

    private static final String TOKEN_TYPE = "Bearer";

    private final AuthenticationManager authenticationManager;
    private final PasswordEncoder passwordEncoder;
    private final UserService userService;
    private final PatientService patientService;
    private final DoctorService doctorService;
    private final JwtService jwtService;
    private final AuditService auditService;
    private final GoogleIdTokenVerifier googleIdTokenVerifier;

    @Value("${app.google.client-id:}")
    private String googleClientId;

    @Transactional
    public AuthResponse register(RegisterRequest request) {
        userService.ensureEmailAvailable(request.email());
        String encodedPassword = passwordEncoder.encode(request.password());
        User user = userService.createPatientUser(request.email(), encodedPassword);
        PatientResponse patient = patientService.createPatientProfile(user, toPatientRequest(request));

        return createAuthResponse(CustomUserDetails.from(user), patient.id());
    }

    public AuthResponse login(LoginRequest request) {
        String email = normalizeEmail(request.email());

        try {
            Authentication authentication = authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(email, request.password())
            );

            CustomUserDetails userDetails = (CustomUserDetails) authentication.getPrincipal();
            AuthResponse response = createAuthResponse(userDetails, getProfileId(userDetails));
            auditService.record(authentication, AuditAction.USER_LOGIN_SUCCESS, "User", userDetails.getId());
            return response;
        } catch (AuthenticationException ex) {
            auditService.recordFailedLoginIfUserExists(email);
            throw ex;
        }
    }

    public AuthResponse loginWithGoogle(String credential) {
        if (googleClientId == null || googleClientId.isBlank()) {
            throw new IllegalStateException("Google sign-in is not configured on this service");
        }

        try {
            GoogleIdToken idToken = googleIdTokenVerifier.verify(credential);
            if (idToken == null) {
                throw new BadCredentialsException("Google credential is invalid or expired");
            }

            GoogleIdToken.Payload payload = idToken.getPayload();
            if (!Boolean.TRUE.equals(payload.getEmailVerified())) {
                throw new BadCredentialsException("Verify your Google email address before signing in");
            }

            User user = userService.getUserEntityByEmail(payload.getEmail());
            if (!user.isEnabled()) {
                throw new DisabledException("User account is disabled");
            }

            CustomUserDetails userDetails = CustomUserDetails.from(user);
            Authentication authentication = UsernamePasswordAuthenticationToken.authenticated(
                    userDetails, null, userDetails.getAuthorities()
            );
            AuthResponse response = createAuthResponse(userDetails, getProfileId(userDetails));
            auditService.record(authentication, AuditAction.USER_LOGIN_SUCCESS, "User", userDetails.getId());
            return response;
        } catch (GeneralSecurityException | IOException ex) {
            throw new BadCredentialsException("Could not verify the Google credential", ex);
        } catch (ResourceNotFoundException ex) {
            throw new BadCredentialsException("No MedFlow account uses this Google email. Create a patient account first.", ex);
        }
    }

    private AuthResponse createAuthResponse(CustomUserDetails userDetails, Long profileId) {
        String accessToken = jwtService.generateToken(userDetails);
        return new AuthResponse(
                accessToken,
                TOKEN_TYPE,
                userDetails.getId(),
                profileId,
                userDetails.getUsername(),
                userDetails.getRole()
        );
    }

    private Long getProfileId(CustomUserDetails userDetails) {
        try {
            return switch (userDetails.getRole()) {
                case PATIENT -> patientService.getPatientEntityByUserId(userDetails.getId()).getId();
                case DOCTOR -> doctorService.getDoctorEntityByUserId(userDetails.getId()).getId();
                case ADMIN -> null;
            };
        } catch (ResourceNotFoundException ex) {
            return null;
        }
    }

    private PatientRequest toPatientRequest(RegisterRequest request) {
        return new PatientRequest(
                request.firstName(),
                request.lastName(),
                request.dateOfBirth(),
                request.gender(),
                request.phone(),
                request.address(),
                request.emergencyContact()
        );
    }

    private String normalizeEmail(String email) {
        if (email == null) {
            return "";
        }
        return email.trim().toLowerCase();
    }
}
