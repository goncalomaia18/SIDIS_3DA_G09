package pt.isep.sidis.airportsroutes.application;

import tools.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import pt.isep.sidis.airportsroutes.domain.*;
import pt.isep.sidis.airportsroutes.domain.AirportSlotReservation.ReservationStatus;
import pt.isep.sidis.airportsroutes.messaging.saga.ReleaseSlotCommand;
import pt.isep.sidis.airportsroutes.messaging.saga.ReserveRouteAndSlotCommand;
import pt.isep.sidis.airportsroutes.messaging.saga.RouteAndSlotReply;
import pt.isep.sidis.airportsroutes.repositories.AirportRepository;
import pt.isep.sidis.airportsroutes.repositories.AirportSlotReservationRepository;
import pt.isep.sidis.airportsroutes.repositories.ProcessedSagaMessageRepository;
import pt.isep.sidis.airportsroutes.repositories.RouteRepository;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

@Service
public class SlotReservationSagaService {

    private static final Logger log = LoggerFactory.getLogger(SlotReservationSagaService.class);

    private final RouteRepository routeRepository;
    private final AirportRepository airportRepository;
    private final AirportSlotReservationRepository reservationRepository;
    private final ProcessedSagaMessageRepository processedMessageRepository;
    private final ObjectMapper objectMapper;

    public SlotReservationSagaService(
            RouteRepository routeRepository,
            AirportRepository airportRepository,
            AirportSlotReservationRepository reservationRepository,
            ProcessedSagaMessageRepository processedMessageRepository,
            ObjectMapper objectMapper) {
        this.routeRepository = routeRepository;
        this.airportRepository = airportRepository;
        this.reservationRepository = reservationRepository;
        this.processedMessageRepository = processedMessageRepository;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public RouteAndSlotReply reserveRouteAndSlot(ReserveRouteAndSlotCommand cmd) {
        return reserveRouteAndSlot(cmd, null);
    }

    @Transactional
    public RouteAndSlotReply reserveRouteAndSlot(ReserveRouteAndSlotCommand cmd, String amqpMessageId) {
        String effectiveMessageId = resolveMessageId(cmd.messageId(), amqpMessageId);
        String messageKey = (effectiveMessageId != null && !effectiveMessageId.isBlank())
                ? effectiveMessageId
                : cmd.sagaId() + ":RESERVE";

        // 1. Idempotência por messageId (header AMQP ou payload)
        Optional<ProcessedSagaMessage> existingMsg = processedMessageRepository.findById(messageKey);
        if (existingMsg.isPresent()) {
            log.info("[SAGA-T2] Mensagem duplicada ignorada (idempotência): sagaId={}, airport={}, slotHour={}",
                    cmd.sagaId(), cmd.routeId(), truncatedHour(cmd.departureTime()));
            return deserializeReply(existingMsg.get().getReplyPayload());
        }

        // Idempotência por sagaId caso chegue um novo messageId para a mesma Saga
        Optional<AirportSlotReservation> existingReservation = reservationRepository.findBySagaId(cmd.sagaId());
        if (existingReservation.isPresent()) {
            AirportSlotReservation res = existingReservation.get();
            boolean isReserved = res.getStatus() == ReservationStatus.RESERVED;
            String status = isReserved ? ReservationStatus.RESERVED.name() : "ALREADY_RELEASED";
            String failureReason = isReserved ? null : "Reservation was already released/compensated";
            RouteAndSlotReply reply = new RouteAndSlotReply(
                    UUID.randomUUID().toString(),
                    cmd.sagaId(),
                    cmd.flightId(),
                    isReserved,
                    status,
                    failureReason,
                    res.getAirportIata(),
                    null,
                    null,
                    res.getSlotHour()
            );
            saveProcessedMessage(messageKey, cmd.sagaId(), "RESERVE", reply);
            return reply;
        }

        if (cmd.departureTime() == null) {
            return rejectAndRecord(messageKey, cmd, null, null, "INVALID_DEPARTURE_TIME: departureTime is required.");
        }

        // 2. Validar rota ativa
        Optional<Route> routeOpt = routeRepository.findByRouteId(new RouteId(cmd.routeId()));
        if (routeOpt.isEmpty()) {
            return rejectAndRecord(messageKey, cmd, null, null, "ROUTE_NOT_FOUND");
        }

        Route route = routeOpt.get();
        if (route.getStatus() != RouteStatus.ACTIVE) {
            return rejectAndRecord(messageKey, cmd,
                    route.getOrigin().getIataCode().code(),
                    route.getDestination().getIataCode().code(),
                    "ROUTE_INACTIVE");
        }

        String originCode = route.getOrigin().getIataCode().code();
        String destCode = route.getDestination().getIataCode().code();

        // 3. Lock pessimista no aeroporto de origem para concorrência entre réplicas
        Airport origin = airportRepository.findByIataCodeStringWithLock(originCode)
                .orElseThrow(() -> new IllegalStateException("Origin airport not found: " + originCode));
        Airport destination = airportRepository.findByIataCodeString(destCode)
                .orElseThrow(() -> new IllegalStateException("Destination airport not found: " + destCode));

        // 4. Estado operacional
        if (origin.getStatus() != AirportStatus.OPERATIONAL) {
            return rejectAndRecord(messageKey, cmd, originCode, destCode, "ORIGIN_AIRPORT_CLOSED");
        }
        if (destination.getStatus() != AirportStatus.OPERATIONAL) {
            return rejectAndRecord(messageKey, cmd, originCode, destCode, "DESTINATION_AIRPORT_CLOSED");
        }

        // 5. Certificação para categoria/modelo
        if (!origin.isCertifiedFor(cmd.aircraftModelOrCategory())) {
            return rejectAndRecord(messageKey, cmd, originCode, destCode, "ORIGIN_CERTIFICATION_MISMATCH");
        }
        if (!destination.isCertifiedFor(cmd.aircraftModelOrCategory())) {
            return rejectAndRecord(messageKey, cmd, originCode, destCode, "DESTINATION_CERTIFICATION_MISMATCH");
        }

        // 6. Variante R0 (Grupo 9) — Night Curfew na hora local do aeroporto de origem
        ZoneId originZone = ZoneId.of(origin.getTimezone());
        ZonedDateTime localDeparture = cmd.departureTime().atZone(originZone);
        LocalTime localTime = localDeparture.toLocalTime();

        if (origin.isWithinCurfew(localTime)) {
            String reason = String.format(
                    "NIGHT_CURFEW_VIOLATION (R0): departure=%s (%s) within [%s - %s]",
                    localTime, originZone, origin.getCurfewStart(), origin.getCurfewEnd()
            );
            log.warn("[SAGA-T2] R0 violation: sagaId={}, airport={}, slotHour={}",
                    cmd.sagaId(), originCode, truncatedHour(cmd.departureTime()));
            return rejectAndRecord(messageKey, cmd, originCode, destCode, reason);
        }

        // 7. Capacidade de slots por hora
        Instant slotHour = cmd.departureTime().truncatedTo(ChronoUnit.HOURS);
        long reservedCount = reservationRepository.countByAirportIataAndSlotHourAndStatus(
                originCode, slotHour, ReservationStatus.RESERVED
        );

        if (reservedCount >= origin.getHourlySlotCapacity()) {
            log.warn("[SAGA-T2] Slot capacity exceeded: sagaId={}, airport={}, slotHour={}",
                    cmd.sagaId(), originCode, slotHour);
            return rejectAndRecord(messageKey, cmd, originCode, destCode, "SLOT_CAPACITY_EXCEEDED");
        }

        // 8. Reserva do slot
        AirportSlotReservation reservation = new AirportSlotReservation(
                cmd.sagaId(),
                cmd.flightId(),
                cmd.routeId(),
                originCode,
                cmd.departureTime()
        );
        reservationRepository.save(reservation);

        RouteAndSlotReply successReply = new RouteAndSlotReply(
                UUID.randomUUID().toString(),
                cmd.sagaId(),
                cmd.flightId(),
                true,
                "RESERVED",
                null,
                originCode,
                destCode,
                route.getEstimatedFlightTime(),
                slotHour
        );

        saveProcessedMessage(messageKey, cmd.sagaId(), "RESERVE", successReply);
        log.info("[SAGA-T2] Slot reservado: sagaId={}, airport={}, slotHour={}, ocupação={}/{}",
                cmd.sagaId(), originCode, slotHour, reservedCount + 1, origin.getHourlySlotCapacity());

        return successReply;
    }

    @Transactional
    public RouteAndSlotReply releaseSlot(ReleaseSlotCommand cmd) {
        return releaseSlot(cmd, null);
    }

    @Transactional
    public RouteAndSlotReply releaseSlot(ReleaseSlotCommand cmd, String amqpMessageId) {
        String effectiveMessageId = resolveMessageId(cmd.messageId(), amqpMessageId);
        String messageKey = (effectiveMessageId != null && !effectiveMessageId.isBlank())
                ? effectiveMessageId
                : cmd.sagaId() + ":COMPENSATE";

        Optional<ProcessedSagaMessage> existingMsg = processedMessageRepository.findById(messageKey);
        if (existingMsg.isPresent()) {
            log.info("[SAGA-T2-COMPENSATE] Compensação duplicada ignorada: sagaId={}", cmd.sagaId());
            return deserializeReply(existingMsg.get().getReplyPayload());
        }

        Optional<AirportSlotReservation> reservationOpt = reservationRepository.findBySagaId(cmd.sagaId());
        String airportIata = null;
        Instant slotHour = null;

        if (reservationOpt.isPresent()) {
            AirportSlotReservation reservation = reservationOpt.get();
            airportIata = reservation.getAirportIata();
            slotHour = reservation.getSlotHour();
            if (reservation.release()) {
                reservationRepository.save(reservation);
                log.info("[SAGA-T2-COMPENSATE] Slot libertado: sagaId={}, airport={}, slotHour={}",
                        cmd.sagaId(), airportIata, slotHour);
            }
        } else {
            log.warn("[SAGA-T2-COMPENSATE] Sem reserva prévia para compensar (F4/out-of-order): sagaId={}", cmd.sagaId());
        }

        RouteAndSlotReply reply = new RouteAndSlotReply(
                UUID.randomUUID().toString(),
                cmd.sagaId(),
                cmd.flightId(),
                true,
                "RELEASED",
                cmd.reason(),
                airportIata,
                null,
                null,
                slotHour
        );

        saveProcessedMessage(messageKey, cmd.sagaId(), "COMPENSATE", reply);
        return reply;
    }

    private String resolveMessageId(String commandMessageId, String amqpMessageId) {
        if (amqpMessageId != null && !amqpMessageId.isBlank()) {
            return amqpMessageId;
        }
        return commandMessageId;
    }

    private Instant truncatedHour(Instant instant) {
        return instant != null ? instant.truncatedTo(ChronoUnit.HOURS) : null;
    }

    private RouteAndSlotReply rejectAndRecord(String messageKey, ReserveRouteAndSlotCommand cmd,
                                              String originIata, String destIata, String reason) {
        RouteAndSlotReply reply = new RouteAndSlotReply(
                UUID.randomUUID().toString(),
                cmd.sagaId(),
                cmd.flightId(),
                false,
                "REJECTED",
                reason,
                originIata,
                destIata,
                null,
                truncatedHour(cmd.departureTime())
        );
        saveProcessedMessage(messageKey, cmd.sagaId(), "RESERVE", reply);
        return reply;
    }

    private void saveProcessedMessage(String messageKey, String sagaId, String actionType, RouteAndSlotReply reply) {
        try {
            String json = objectMapper.writeValueAsString(reply);
            processedMessageRepository.save(new ProcessedSagaMessage(messageKey, sagaId, actionType, json));
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize saga reply for idempotency store", e);
        }
    }

    private RouteAndSlotReply deserializeReply(String json) {
        try {
            return objectMapper.readValue(json, RouteAndSlotReply.class);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to deserialize cached saga reply", e);
        }
    }
}