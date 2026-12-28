package pt.isep.sidis.flightoperations.application.projections;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import pt.isep.sidis.flightoperations.domain.ScheduledFlight;
import pt.isep.sidis.flightoperations.repositories.ScheduledFlightReadRepository;
import pt.isep.sidis.flightoperations.repositories.ScheduledFlightRepository;

@Component
public class ScheduledFlightReadModelInitializer
        implements ApplicationRunner {

    private static final Logger logger =
            LoggerFactory.getLogger(
                    ScheduledFlightReadModelInitializer.class);

    private final ScheduledFlightRepository writeRepository;
    private final ScheduledFlightReadRepository readRepository;
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    public ScheduledFlightReadModelInitializer(
            ScheduledFlightRepository writeRepository,
            ScheduledFlightReadRepository readRepository,
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager) {

        this.writeRepository = writeRepository;
        this.readRepository = readRepository;
        this.jdbcTemplate = jdbcTemplate;

        this.transactionTemplate =
                new TransactionTemplate(transactionManager);

        this.transactionTemplate.setPropagationBehavior(
                TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public void run(ApplicationArguments args) {

        int synchronizedFlights = 0;
        int concurrentlyInsertedFlights = 0;

        for (ScheduledFlight flight :
                writeRepository.findAll()) {

            if (readRepository.existsById(flight.getFlightUuid())) {
                continue;
            }

            try {

                transactionTemplate.executeWithoutResult(
                        transactionStatus -> {

                            jdbcTemplate.update(
                                    """
                                    INSERT INTO scheduled_flight_read_model
                                    (
                                        id,
                                        route_id,
                                        aircraft_registration_number,
                                        scheduled_date_time,
                                        status
                                    )
                                    VALUES (?, ?, ?, ?, ?)
                                    """,
                                    flight.getFlightUuid(),
                                    flight.getRouteId(),
                                    flight.getAircraftRegistrationNumber(),
                                    flight.getScheduledDateTime(),
                                    flight.getStatus().name()
                            );
                        });

                synchronizedFlights++;

            } catch (DuplicateKeyException exception) {

                // Another replica may have inserted the same flight.
                // The failed insertion has already been rolled back.

                if (!readRepository.existsById(flight.getFlightUuid())) {
                    throw exception;
                }

                concurrentlyInsertedFlights++;

                logger.debug(
                        "Flight {} was already projected by another replica",
                        flight.getFlightUuid());
            }
        }

        logger.info(
                "CQRS - READ MODEL INITIALIZED: {} missing flights "
                        + "synchronized, {} concurrently inserted",
                synchronizedFlights,
                concurrentlyInsertedFlights);
    }
}