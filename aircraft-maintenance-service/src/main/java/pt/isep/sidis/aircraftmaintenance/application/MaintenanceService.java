package pt.isep.sidis.aircraftmaintenance.application;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import pt.isep.sidis.aircraftmaintenance.application.dto.*;
import pt.isep.sidis.aircraftmaintenance.domain.*;
import pt.isep.sidis.aircraftmaintenance.events.MaintenanceRecordCreatedEvent;
import pt.isep.sidis.aircraftmaintenance.eventsourcing.AircraftDomainEvent;
import pt.isep.sidis.aircraftmaintenance.eventsourcing.AircraftEventStoreService;
import pt.isep.sidis.aircraftmaintenance.eventsourcing.CurrentPrincipalProvider;
import pt.isep.sidis.aircraftmaintenance.repositories.*;
import org.springframework.transaction.annotation.Transactional;
import pt.isep.sidis.aircraftmaintenance.events.MaintenanceRecordCompletedEvent;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class MaintenanceService {

    private final MaintenanceTemplateRepository templateRepository;
    private final MaintenanceRecordRepository recordRepository;
    private final AircraftRepository aircraftRepository;
    private final AircraftModelRepository aircraftModelRepository;
    private final MaintenancePartRepository partRepository;
    private final ApplicationEventPublisher applicationEventPublisher;
    private final AircraftEventStoreService eventStoreService;
    private final CurrentPrincipalProvider principalProvider;

    public MaintenanceService(
            MaintenanceTemplateRepository templateRepository,
            MaintenanceRecordRepository recordRepository,
            AircraftRepository aircraftRepository,
            AircraftModelRepository aircraftModelRepository,
            MaintenancePartRepository partRepository,
            ApplicationEventPublisher applicationEventPublisher,
            AircraftEventStoreService eventStoreService,
            CurrentPrincipalProvider principalProvider) {
        this.templateRepository = templateRepository;
        this.recordRepository = recordRepository;
        this.aircraftRepository = aircraftRepository;
        this.aircraftModelRepository = aircraftModelRepository;
        this.partRepository = partRepository;
        this.applicationEventPublisher = applicationEventPublisher;
        this.eventStoreService = eventStoreService;
        this.principalProvider = principalProvider;
    }

    public MaintenanceTemplate createTemplate(CreateMaintenanceTemplateDTO dto) {
        if (templateRepository.findByTemplateName(dto.templateName()).isPresent()) {
            throw new IllegalArgumentException("Template name already exists: " + dto.templateName());
        }
        List<AircraftModel> models = (List<AircraftModel>) aircraftModelRepository.findAllById(dto.applicableModelIds());
        List<ChecklistItem> items = dto.checklistItems().stream()
                .map(itemDto -> new ChecklistItem(itemDto.taskDescription(), itemDto.isMandatory()))
                .toList();
        Checklist checklist = new Checklist(dto.checklistTitle(), dto.checklistVersion(), items);
        MaintenanceTemplate template = new MaintenanceTemplate(
                dto.templateName(), dto.templateType(), dto.flightHoursInterval(), dto.calendarDaysInterval(), checklist, models
        );
        return templateRepository.save(template);
    }

    @Transactional
    public MaintenanceRecord registerMaintenance(RegisterMaintenanceDTO dto) {
        Aircraft aircraft = aircraftRepository.findByRegistrationNumber(new RegistrationNumber(dto.registrationNumber()))
                .orElseThrow(() -> new IllegalArgumentException("Aircraft not found with registration: " + dto.registrationNumber()));
        MaintenanceTemplate template = templateRepository.findById(dto.templateId())
                .orElseThrow(() -> new IllegalArgumentException("Maintenance template not found with ID: " + dto.templateId()));

        LocalDateTime startDate = LocalDateTime.parse(dto.startDate());
        MaintenanceRecord record = new MaintenanceRecord(
                aircraft, template, dto.description(), dto.expectedDuration(), dto.componentCategory(), startDate, dto.cost()
        );
        MaintenanceRecord saved = recordRepository.save(record);

        String normalizedReg = AircraftEventStoreService.normalizeId(aircraft.getRegistrationNumber().number());
        Instant startInstant = saved.getStartDate().toInstant(java.time.ZoneOffset.UTC);
        Instant endInstant = startInstant.plus(java.time.Duration.ofHours(saved.getExpectedDuration()));
        String principal = principalProvider.getCurrentPrincipal();
        String traceId = org.slf4j.MDC.get("traceId");

        eventStoreService.appendWithRetry(normalizedReg, principal, null, traceId, 5,
                s -> new AircraftDomainEvent.MaintenanceRecorded(
                        normalizedReg,
                        String.valueOf(saved.getPk()),
                        saved.getTemplate().getTemplateName(),
                        saved.getDescription(),
                        saved.getComponentCategory().name(),
                        startInstant,
                        endInstant,
                        saved.getExpectedDuration(),
                        saved.getCost(),
                        saved.getStatus().name()
                ));

        applicationEventPublisher.publishEvent(
                new MaintenanceRecordCreatedEvent(
                        UUID.randomUUID(),
                        saved.getPk(),
                        aircraft.getRegistrationNumber().number(),
                        aircraft.getAircraftModel().getModelName().name(),
                        saved.getStatus().name(),
                        saved.getDescription(),
                        saved.getStartDate(),
                        saved.getExpectedDuration(),
                        saved.getCompletionNotes(),
                        saved.getCost(),
                        saved.getCompletionDate(),
                        saved.getComponentCategory().name(),
                        saved.getTemplate().getPk(),
                        Instant.now()
                )
        );

        return saved;
    }

    public List<MaintenanceRecord> getAircraftHistory(String registrationNumber) {
        return recordRepository.findByAircraft_RegistrationNumber(new RegistrationNumber(registrationNumber));
    }

    public Integer getTotalMaintenanceHours() {
        return recordRepository.findAll().stream()
                .filter(record -> record.getStatus() == MaintenanceRecordStatus.COMPLETED)
                .mapToInt(MaintenanceRecord::getExpectedDuration)
                .sum();
    }

    public Integer getTotalMaintenanceHoursByAircraft(String registrationNumber) {
        return recordRepository.findByAircraft_RegistrationNumber(new RegistrationNumber(registrationNumber))
                .stream()
                .filter(record -> record.getStatus() == MaintenanceRecordStatus.COMPLETED)
                .mapToInt(MaintenanceRecord::getExpectedDuration)
                .sum();
    }

    @Transactional
    public MaintenanceRecord completeMaintenance(
            Long recordId,
            CompleteMaintenanceDTO dto) {

        MaintenanceRecord record = recordRepository.findById(recordId)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Maintenance record not found with ID: " + recordId
                ));

        record.complete(dto.completionNotes());

        MaintenanceRecord saved = recordRepository.save(record);

        applicationEventPublisher.publishEvent(
                new MaintenanceRecordCompletedEvent(
                        UUID.randomUUID(),
                        saved.getPk(),
                        saved.getAircraft().getRegistrationNumber().number(),
                        saved.getStatus().name(),
                        saved.getCompletionNotes(),
                        saved.getCompletionDate(),
                        Instant.now()
                )
        );

        return saved;
    }

    public Page<MaintenanceRecord> searchMaintenanceRecords(
            String registrationNumber, String fromDate, String toDate, ComponentCategory category, Pageable pageable) {

        LocalDateTime start = (fromDate != null && !fromDate.isBlank()) ? java.time.LocalDate.parse(fromDate).atStartOfDay() : null;
        LocalDateTime end = (toDate != null && !toDate.isBlank()) ? java.time.LocalDate.parse(toDate).atTime(23, 59, 59) : null;

        return recordRepository.searchRecords(registrationNumber, start, end, category, pageable);
    }

    public List<MaintenanceRecord> getOngoingMaintenances() {
        return recordRepository.findByStatus(MaintenanceRecordStatus.IN_PROGRESS);
    }

    public List<MaintenanceCostDTO> getMaintenanceCosts(String groupBy) {
        List<Object[]> results;
        if ("model".equalsIgnoreCase(groupBy)) {
            results = recordRepository.getMaintenanceCostsByAircraftModel();
        } else {
            results = recordRepository.getMaintenanceCostsByAircraft();
        }
        return results.stream()
                .map(row -> new MaintenanceCostDTO(row[0].toString(), (Double) row[1]))
                .collect(Collectors.toList());
    }

    public List<TurnaroundTimeDTO> getTurnaroundTimePerAircraftModel() {
        List<MaintenanceRecord> completedRecords = recordRepository.findByStatus(MaintenanceRecordStatus.COMPLETED);
        Map<String, List<MaintenanceRecord>> recordsByModel = completedRecords.stream()
                .filter(r -> r.getCompletionDate() != null)
                .collect(Collectors.groupingBy(r -> r.getAircraft().getAircraftModel().getModelName().toString()));

        return recordsByModel.entrySet().stream()
                .map(entry -> {
                    String modelName = entry.getKey();
                    List<MaintenanceRecord> records = entry.getValue();
                    double averageHours = records.stream()
                            .mapToLong(r -> java.time.temporal.ChronoUnit.HOURS.between(r.getStartDate(), r.getCompletionDate()))
                            .average()
                            .orElse(0.0);
                    return new TurnaroundTimeDTO(modelName, averageHours);
                })
                .collect(Collectors.toList());
    }

    public List<MaintenanceAlertDTO> generateMaintenanceAlerts() {
        List<MaintenanceAlertDTO> alerts = new ArrayList<>();
        List<Aircraft> allAircraft = aircraftRepository.findAll();
        for (Aircraft aircraft : allAircraft) {
            if (aircraft.getStatus() != AircraftStatus.ACTIVE) continue;
            List<MaintenanceTemplate> templates = templateRepository.findByAppliesToContaining(aircraft.getAircraftModel());
            for (MaintenanceTemplate template : templates) {
                if (template.getFlightHoursInterval() != null) {
                    if (aircraft.getTotalFlightHours() >= template.getFlightHoursInterval()) {
                        alerts.add(new MaintenanceAlertDTO(aircraft.getRegistrationNumber().toString(), "FLIGHT_HOURS", "Limit reached."));
                    }
                }
                if (template.getCalendarDaysInterval() != null) {
                    Optional<MaintenanceRecord> lastRecord = recordRepository.findTopByAircraftAndStatusOrderByCompletionDateDesc(aircraft, MaintenanceRecordStatus.COMPLETED);
                    java.time.LocalDate referenceDate = lastRecord.isPresent() && lastRecord.get().getCompletionDate() != null ? lastRecord.get().getCompletionDate().toLocalDate() : aircraft.getManufacturingDate();
                    long daysPassed = java.time.temporal.ChronoUnit.DAYS.between(referenceDate, java.time.LocalDate.now());
                    if (daysPassed >= (template.getCalendarDaysInterval() - 15)) {
                        alerts.add(new MaintenanceAlertDTO(aircraft.getRegistrationNumber().toString(), "CALENDAR_DAYS", "Upcoming maintenance warning."));
                    }
                }
            }
        }
        return alerts;
    }

    public List<LowStockAlertDTO> generateLowStockAlerts() {
        return partRepository.findPartsWithLowStock().stream()
                .map(part -> new LowStockAlertDTO(part.getPartNumber().getNumber(), part.getName(), part.getStockQuantity(), part.getMinimumThreshold(), "CRITICAL"))
                .collect(Collectors.toList());
    }
}