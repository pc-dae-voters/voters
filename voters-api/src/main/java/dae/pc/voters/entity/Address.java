package dae.pc.voters.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.Formula;

/**
 * Entity representing an address, see db/addresses.sql. load-addresses.py leaves constituency_id NULL, the
 * constituency is found from the postcode using the con-postcodes table, see AddressService.constituencyOf.
 */
@Entity
@Table(name = "addresses")
public class Address {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer id;

    @Column(name = "address")
    private String address;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "place_id")
    private Place place;

    @Column(name = "postcode", length = 10)
    private String postcode;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "constituency_id")
    private Constituency constituency;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "country_id")
    private Country country;

    // Read-only, the constituency's name, from constituency_id or, if it's not set, the postcode, see
    // AddressService.constituencyOf, so lists can be sorted by it. con_postcodes is a view of "con-postcodes",
    // see db/extras.sql, Hibernate qualifies quoted names with the address's alias
    @Formula("(SELECT c.name FROM constituencies c WHERE c.id = constituency_id OR (constituency_id IS NULL"
            + " AND c.code = (SELECT cp.con_code FROM con_postcodes cp WHERE cp.postcode = postcode)))")
    private String constituencyName;

    public Address() {}

    public Integer getId() { return id; }
    public void setId(Integer id) { this.id = id; }

    public String getAddress() { return address; }
    public void setAddress(String address) { this.address = address; }

    public Place getPlace() { return place; }
    public void setPlace(Place place) { this.place = place; }

    public String getPostcode() { return postcode; }
    public void setPostcode(String postcode) { this.postcode = postcode; }

    public Constituency getConstituency() { return constituency; }
    public void setConstituency(Constituency constituency) { this.constituency = constituency; }

    public Country getCountry() { return country; }
    public void setCountry(Country country) { this.country = country; }

    public String getConstituencyName() { return constituencyName; }
}
