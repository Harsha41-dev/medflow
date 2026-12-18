package com.medflow.service;

import com.medflow.dto.AppointmentResponse;
import com.medflow.dto.CreateDoctorRequest;
import com.medflow.dto.DoctorRequest;
import com.medflow.dto.DoctorResponse;
import com.medflow.entity.AuditAction;
import com.medflow.entity.Doctor;
import com.medflow.entity.Role;
import com.medflow.entity.User;
import com.medflow.exception.BadRequestException;
import com.medflow.exception.ResourceNotFoundException;
import com.medflow.repository.AppointmentRepository;
import com.medflow.repository.DoctorRepository;
import com.medflow.util.DtoMapper;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.data.domain.PageImpl;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class DoctorService {

    private final DirectoryCache cache;
    private final DoctorRepository doctorRepository;
    private final AppointmentRepository appointmentRepository;
    private final UserService userService;
    private final PasswordEncoder passwordEncoder;
    private final AuthorizationService authorizationService;
    private final AuditService auditService;
    private final DtoMapper dtoMapper;

    public Page<DoctorResponse> getDoctors(Pageable pageable) {
        return doctorRepository.findAll(pageable).map(dtoMapper::toDoctorResponse);
    }

    public Page<DoctorResponse> getActiveDoctors(Pageable pageable) {
        return getActiveDoctors(null, pageable);
    }

    public Page<DoctorResponse> getActiveDoctors(String specialization, Pageable pageable) {
        String filter = specialization == null ? "" : specialization.strip();
        String key = "active:" + pageable + ":" + filter;
        var hit = cache.read(key, DirectoryCache.Listing.class);
        if (hit != null && hit.ids() != null) {
            // Recheck status and hydrate contact details only from the live directory.
            var live = doctorRepository.findAllById(hit.ids()).stream()
                    .filter(Doctor::isActive)
                    .filter(d -> filter.isEmpty() || filter.equalsIgnoreCase(d.getSpecialization()))
                    .collect(Collectors.toMap(Doctor::getId, d -> d));
            if (live.size() == hit.ids().size() && live.keySet().containsAll(hit.ids())) {
                var rows = hit.ids().stream().map(live::get).map(dtoMapper::toDoctorResponse).toList();
                return new PageImpl<>(rows, pageable, hit.total());
            }
        }
        var page = filter.isEmpty() ? doctorRepository.findByActiveTrue(pageable)
                : doctorRepository.findByActiveTrueAndSpecializationIgnoreCase(filter, pageable);
        cache.write(key, new DirectoryCache.Listing(page.stream().map(Doctor::getId).toList(), page.getTotalElements()));
        return page.map(dtoMapper::toDoctorResponse);
    }

    public List<String> getSpecializations() {
        var hit = cache.read("specializations", DirectoryCache.Specializations.class);
        if (hit != null && hit.names() != null) return hit.names();
        var names = doctorRepository.activeSpecializations();
        cache.write("specializations", new DirectoryCache.Specializations(names));
        return names;
    }

    public DoctorResponse getDoctor(Long id) {
        return dtoMapper.toDoctorResponse(getDoctorEntityById(id));
    }

    public DoctorResponse getDoctorForCurrentUser(Long id, Authentication authentication) {
        Doctor doctor = getDoctorEntityById(id);
        authorizationService.checkDoctorProfileAccess(doctor, authentication);
        return dtoMapper.toDoctorResponse(doctor);
    }

    public Doctor getDoctorEntityById(Long id) {
        return doctorRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Doctor not found"));
    }

    public Doctor getDoctorEntityByUserId(Long userId) {
        return doctorRepository.findByUserId(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Doctor profile not found"));
    }

    public Page<AppointmentResponse> getDoctorAppointments(Long doctorId, Pageable pageable) {
        getDoctorEntityById(doctorId);
        return appointmentRepository.findByDoctorIdOrderByAppointmentDateTimeDesc(doctorId, pageable)
                .map(dtoMapper::toAppointmentResponse);
    }

    @Transactional
    public DoctorResponse createDoctorProfile(User user, DoctorRequest request) {
        validateDoctorUser(user);
        String licenseNumber = normalizeLicenseNumber(request.licenseNumber());

        if (doctorRepository.findByUserId(user.getId()).isPresent()) {
            throw new BadRequestException("Doctor profile already exists for this user");
        }
        if (doctorRepository.existsByLicenseNumber(licenseNumber)) {
            throw new BadRequestException("License number is already registered");
        }

        Doctor doctor = new Doctor();
        doctor.setUser(user);
        copyRequestToDoctor(request, doctor, licenseNumber);
        return dtoMapper.toDoctorResponse(doctorRepository.save(doctor));
    }

    @Transactional
    public DoctorResponse createDoctorAccount(CreateDoctorRequest request, Authentication authentication) {
        userService.ensureEmailAvailable(request.email());
        String encodedPassword = passwordEncoder.encode(request.password());
        User user = userService.createDoctorUser(request.email(), encodedPassword);

        DoctorRequest doctorRequest = new DoctorRequest(
                request.firstName(),
                request.lastName(),
                request.specialization(),
                request.licenseNumber(),
                true
        );

        DoctorResponse doctorResponse = createDoctorProfile(user, doctorRequest);
        auditService.record(authentication, AuditAction.DOCTOR_CREATED, "Doctor", doctorResponse.id());
        return doctorResponse;
    }

    @Transactional
    public DoctorResponse updateDoctor(Long id, DoctorRequest request) {
        Doctor doctor = getDoctorEntityById(id);
        String licenseNumber = normalizeLicenseNumber(request.licenseNumber());

        if (!doctor.getLicenseNumber().equals(licenseNumber)
                && doctorRepository.existsByLicenseNumber(licenseNumber)) {
            throw new BadRequestException("License number is already registered");
        }

        copyRequestToDoctor(request, doctor, licenseNumber);
        return dtoMapper.toDoctorResponse(doctorRepository.save(doctor));
    }

    private void validateDoctorUser(User user) {
        if (user == null) {
            throw new BadRequestException("User is required");
        }
        if (user.getRole() != Role.DOCTOR) {
            throw new BadRequestException("Doctor profile can only be created for DOCTOR users");
        }
    }

    private void copyRequestToDoctor(DoctorRequest request, Doctor doctor, String licenseNumber) {
        doctor.setFirstName(request.firstName());
        doctor.setLastName(request.lastName());
        doctor.setSpecialization(request.specialization());
        doctor.setLicenseNumber(licenseNumber);
        doctor.setActive(request.active());
    }

    private String normalizeLicenseNumber(String licenseNumber) {
        if (licenseNumber == null || licenseNumber.isBlank()) {
            throw new BadRequestException("License number is required");
        }
        return licenseNumber.trim().toUpperCase();
    }
}
