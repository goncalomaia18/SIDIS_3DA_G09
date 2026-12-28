package pt.isep.sidis.airportsroutes.bootstrapper;

import org.springframework.boot.CommandLineRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import pt.isep.sidis.airportsroutes.application.AirportService;
import pt.isep.sidis.airportsroutes.application.dto.AddCertificationDTO;
import pt.isep.sidis.airportsroutes.application.dto.FacilityDTO;
import pt.isep.sidis.airportsroutes.application.dto.RegisterAirportDTO;
import pt.isep.sidis.airportsroutes.application.dto.RunwayDTO;
import pt.isep.sidis.airportsroutes.application.dto.UpdateAirportDetailsDTO;
import pt.isep.sidis.airportsroutes.repositories.AirportRepository;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

@Component
@Order(3)
public class AirportBootstrapper implements CommandLineRunner {

    private final AirportService airportService;
    private final AirportRepository airportRepository;

    public AirportBootstrapper(AirportService airportService, AirportRepository airportRepository) {
        this.airportService = airportService;
        this.airportRepository = airportRepository;
    }

    @Override
    @Transactional
    public void run(String... args) throws Exception {
        if (airportRepository.count() > 0) {
            System.out.println("BOOTSTRAP: Airports already exist in DB, skipping seed.");
            return;
        }

        try {
            // --- 1. CRIAR OS AEROPORTOS E PISTAS ---

            airportService.registerAirport(new RegisterAirportDTO(
                    "OPO", "Aeroporto Francisco Sá Carneiro", "Porto", "Portugal", "Europe/Lisbon",
                    "INTERNATIONAL", 41.2356, -8.6781,
                    List.of(new RunwayDTO("17/35", 3480.0, "North-South")),
                    List.of(),
                    null
            ));

            airportService.registerAirport(new RegisterAirportDTO(
                    "LIS", "Aeroporto Humberto Delgado", "Lisbon", "Portugal", "Europe/Lisbon",
                    "INTERNATIONAL", 38.7742, -9.1342,
                    List.of(new RunwayDTO("03/21", 3805.0, "North-South")),
                    List.of(),
                    null
            ));

            airportService.registerAirport(new RegisterAirportDTO(
                    "JFK", "John F. Kennedy International Airport", "New York", "USA", "America/New_York",
                    "INTERNATIONAL", 40.6413, -73.7781,
                    List.of(
                            new RunwayDTO("04L/22R", 3460.0, "Northeast-Southwest"),
                            new RunwayDTO("13R/31L", 4442.0, "Northwest-Southeast")
                    ),
                    List.of(),
                    null
            ));

            // --- 2. ADICIONAR CERTIFICAÇÕES DE MODELOS (US106a) ---

            LocalDate issueDate = LocalDate.now();
            LocalDate expiryDate = LocalDate.now().plusYears(5);

            airportService.addCertification("OPO", new AddCertificationDTO(
                    "CERT-OPO-001", "A320neo", issueDate, expiryDate
            ));

            airportService.addCertification("LIS", new AddCertificationDTO(
                    "CERT-LIS-001", "B737 MAX", issueDate, expiryDate
            ));

            airportService.addCertification("JFK", new AddCertificationDTO(
                    "CERT-JFK-001", "A320neo", issueDate, expiryDate
            ));
            airportService.addCertification("JFK", new AddCertificationDTO(
                    "CERT-JFK-002", "B737 MAX", issueDate, expiryDate
            ));

            System.out.println("BOOTSTRAP: 3 Airports (OPO, LIS, JFK) with runways and certifications successfully added!");

            // --- 3. WP2B (Facilities e Detalhes) ---

            airportService.updateAirportDetails("OPO", new UpdateAirportDetailsDTO(
                    "24/7 Operations",
                    "Phone: +351 229 432 400 | Email: porto@ana.pt"
            ));

            airportService.registerAirport(new RegisterAirportDTO(
                    "CDG", "Aéroport de Paris-Charles de Gaulle", "Paris", "France", "Europe/Paris",
                    "INTERNATIONAL", 49.0097, 2.5479,
                    List.of(new RunwayDTO("09L/27R", 4200.0, "East-West")),
                    List.of(
                            new FacilityDTO("Terminal", "Terminal 1 - Star Alliance"),
                            new FacilityDTO("Lounge", "Air France VIP Lounge")
                    ),
                    "https://images.unsplash.com/photo-1542273917-6d6014e08c84"
            ));

            airportService.registerAirport(new RegisterAirportDTO(
                    "LHR", "Heathrow Airport", "London", "UK", "Europe/London",
                    "INTERNATIONAL", 51.4700, -0.4543,
                    List.of(new RunwayDTO("09L/27R", 3902.0, "East-West")),
                    List.of(new FacilityDTO("Terminal", "Terminal 5")),
                    "https://images.unsplash.com/photo-1576883600124-64c5aa295b28"
            ));

            // --- 4. ASSIGNMENT 3: CAPACIDADE DE SLOTS, CATEGORIAS E NIGHT CURFEW (VARIANTE R0) ---

            airportRepository.findByIataCodeString("OPO").ifPresent(opo -> {
                opo.updateHourlySlotCapacity(2);
                opo.addCertifiedCategory("CAT_A");
                opo.addCertifiedCategory("CAT_B");
                opo.addCertifiedCategory("CAT_C");
                opo.configureNightCurfew(LocalTime.of(23, 0), LocalTime.of(6, 0));
                airportRepository.save(opo);
            });

            airportRepository.findByIataCodeString("LIS").ifPresent(lis -> {
                lis.updateHourlySlotCapacity(5);
                lis.addCertifiedCategory("CAT_A");
                lis.addCertifiedCategory("CAT_B");
                lis.addCertifiedCategory("CAT_C");
                airportRepository.save(lis);
            });

            airportRepository.findByIataCodeString("JFK").ifPresent(jfk -> {
                jfk.updateHourlySlotCapacity(10);
                jfk.addCertifiedCategory("CAT_B");
                jfk.addCertifiedCategory("CAT_C");
                jfk.configureNightCurfew(LocalTime.of(0, 0), LocalTime.of(5, 30));
                airportRepository.save(jfk);
            });

            airportRepository.findByIataCodeString("CDG").ifPresent(cdg -> {
                cdg.updateHourlySlotCapacity(8);
                cdg.addCertifiedCategory("CAT_A");
                cdg.addCertifiedCategory("CAT_B");
                cdg.addCertifiedCategory("CAT_C");
                airportRepository.save(cdg);
            });

            airportRepository.findByIataCodeString("LHR").ifPresent(lhr -> {
                lhr.updateHourlySlotCapacity(8);
                lhr.addCertifiedCategory("CAT_B");
                lhr.addCertifiedCategory("CAT_C");
                lhr.configureNightCurfew(LocalTime.of(23, 30), LocalTime.of(6, 0));
                airportRepository.save(lhr);
            });

            System.out.println("BOOTSTRAP ASSIGNMENT 3: Slot capacities, certification categories, and Night Curfews (R0) configured!");

        } catch (Exception e) {
            System.out.println("Note: Airports/Certifications might already exist or: " + e.getMessage());
        }
    }
}