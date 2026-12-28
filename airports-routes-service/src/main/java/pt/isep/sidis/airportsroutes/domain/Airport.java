package pt.isep.sidis.airportsroutes.domain;

import jakarta.persistence.*;
import org.springframework.util.Assert;

import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

@Entity
public class Airport {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long pk;

    @Version
    private Long version;

    @Embedded
    @AttributeOverride(name = "code", column = @Column(name = "iata_code", unique = true, nullable = false))
    private IATACode iataCode;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private String city;

    @Column(nullable = false)
    private String country;

    @Column(nullable = false)
    private String timezone;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AirportType type;

    @Embedded
    private Coordinates coordinates;

    @OneToMany(cascade = CascadeType.ALL, orphanRemoval = true)
    @JoinColumn(name = "airport_pk")
    private List<Runway> runways = new ArrayList<>();

    @OneToMany(cascade = CascadeType.ALL, orphanRemoval = true)
    @JoinColumn(name = "airport_pk")
    private List<AirplaneCertification> certifications = new ArrayList<>();

    @Column(nullable = false)
    private Integer hourlySlotCapacity = 10;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "airport_certified_categories", joinColumns = @JoinColumn(name = "airport_pk"))
    @Column(name = "category")
    private Set<String> certifiedCategories = new HashSet<>();

    @Column(nullable = true)
    private LocalTime curfewStart;

    @Column(nullable = true)
    private LocalTime curfewEnd;

    @Column(nullable = true)
    private String imageUrl;

    @Column(nullable = true)
    private String operationalHours;

    @Column(nullable = true)
    private String contactInformation;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AirportStatus status = AirportStatus.OPERATIONAL;

    @ElementCollection
    private List<Facility> facilities = new ArrayList<>();

    protected Airport() {}

    public Airport(IATACode iataCode, String name, String city, String country, String timezone, AirportType type, Coordinates coordinates) {
        Assert.notNull(iataCode, "The IATA code is mandatory.");
        Assert.hasText(name, "The airport name is required.");
        Assert.hasText(city, "The city is required.");
        Assert.hasText(country, "The country is required.");
        Assert.hasText(timezone, "The timezone is required.");
        ZoneId.of(timezone.trim());
        Assert.notNull(type, "The type of airport is mandatory.");
        Assert.notNull(coordinates, "Coordinates are required.");

        this.iataCode = iataCode;
        this.name = name;
        this.city = city;
        this.country = country;
        this.timezone = timezone.trim();
        this.type = type;
        this.coordinates = coordinates;
    }

    public void updateHourlySlotCapacity(Integer hourlySlotCapacity) {
        Assert.notNull(hourlySlotCapacity, "Hourly slot capacity cannot be null.");
        Assert.isTrue(hourlySlotCapacity > 0, "Hourly slot capacity must be positive.");
        this.hourlySlotCapacity = hourlySlotCapacity;
    }

    public void addCertifiedCategory(String category) {
        Assert.hasText(category, "Certification category cannot be empty.");
        this.certifiedCategories.add(category.trim().toUpperCase());
    }

    public boolean isCertifiedFor(String aircraftModelOrCategory) {
        if (aircraftModelOrCategory == null || aircraftModelOrCategory.isBlank()) {
            return false;
        }
        String normalized = aircraftModelOrCategory.trim().toUpperCase();
        boolean matchesCategory = this.certifiedCategories.contains(normalized);
        boolean matchesModel = this.certifications.stream()
                .anyMatch(c -> c.getAircraftModelName().equalsIgnoreCase(normalized));
        return matchesCategory || matchesModel;
    }

    public void configureNightCurfew(LocalTime curfewStart, LocalTime curfewEnd) {
        if (curfewStart == null || curfewEnd == null) {
            this.curfewStart = null;
            this.curfewEnd = null;
            return;
        }
        Assert.isTrue(!curfewStart.equals(curfewEnd), "Curfew start and end times cannot be identical.");
        this.curfewStart = curfewStart;
        this.curfewEnd = curfewEnd;
    }

    public boolean isWithinCurfew(LocalTime localTime) {
        if (this.curfewStart == null || this.curfewEnd == null || localTime == null) {
            return false;
        }
        if (curfewStart.isBefore(curfewEnd)) {
            return !localTime.isBefore(curfewStart) && localTime.isBefore(curfewEnd);
        } else {
            return !localTime.isBefore(curfewStart) || localTime.isBefore(curfewEnd);
        }
    }

    public void updateDetails(String operationalHours, String contactInformation) {
        if (operationalHours != null && !operationalHours.isBlank()) {
            this.operationalHours = operationalHours;
        }
        if (contactInformation != null && !contactInformation.isBlank()) {
            this.contactInformation = contactInformation;
        }
    }

    public void updateImage(String newImageUrl) {
        this.imageUrl = newImageUrl;
    }

    public void addRunway(Runway runway) {
        Assert.notNull(runway, "Runway must not be null.");
        this.runways.add(runway);
    }

    public void addOrUpdateAirplaneCertification(AirplaneCertification newCertification) {
        Assert.notNull(newCertification, "Certification must not be null.");
        this.certifications.removeIf(existingCert ->
                existingCert.getAircraftModelName().equalsIgnoreCase(newCertification.getAircraftModelName())
        );
        this.certifications.add(newCertification);
    }

    public void updateStatus(AirportStatus newStatus) {
        Assert.notNull(newStatus, "Status cannot be null.");
        this.status = newStatus;
    }

    public void addFacility(Facility facility) {
        Assert.notNull(facility, "Facility cannot be null.");
        this.facilities.add(facility);
    }

    public Long getPk() { return pk; }
    public Long getVersion() { return version; }
    public IATACode getIataCode() { return iataCode; }
    public String getName() { return name; }
    public String getCity() { return city; }
    public String getCountry() { return country; }
    public String getTimezone() { return timezone; }
    public Coordinates getCoordinates() { return coordinates; }
    public AirportType getType() { return type; }
    public List<Runway> getRunways() { return runways; }
    public List<AirplaneCertification> getCertifications() { return certifications; }
    public Integer getHourlySlotCapacity() { return hourlySlotCapacity; }
    public Set<String> getCertifiedCategories() { return certifiedCategories; }
    public LocalTime getCurfewStart() { return curfewStart; }
    public LocalTime getCurfewEnd() { return curfewEnd; }
    public String getImageUrl() { return imageUrl; }
    public String getOperationalHours() { return operationalHours; }
    public String getContactInformation() { return contactInformation; }
    public AirportStatus getStatus() { return status; }
    public List<Facility> getFacilities() { return facilities; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        Airport airport = (Airport) o;
        return Objects.equals(iataCode, airport.iataCode);
    }

    @Override
    public int hashCode() {
        return Objects.hash(iataCode);
    }
}