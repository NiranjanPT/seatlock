package com.seatlock.catalog.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.annotations.UuidGenerator;

/** A cinema in a city. Schema: V2__create_theatres_screens_layouts.sql. */
@Entity
@Table(name = "theatres")
public class Theatre {

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(nullable = false, length = 120)
    private String name;

    @Column(nullable = false, length = 80)
    private String city;

    @Column(nullable = false, length = 300)
    private String address;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private long version;

    /** For JPA only. */
    protected Theatre() {
    }

    public Theatre(String name, String city, String address) {
        apply(name, city, address);
    }

    // Not final: LAZY associations make Hibernate hand out proxy subclasses of this entity, and a proxy cannot forward
    // a final method, so the change would land on the proxy and be lost (Sonar java:S8947, EntityProxyUpdateIT). The
    // constructor calls the private apply(...) instead, so it never calls an overridable method.
    public void update(String name, String city, String address) {
        apply(name, city, address);
    }

    private void apply(String name, String city, String address) {
        this.name = name;
        this.city = city;
        this.address = address;
    }

    public UUID getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getCity() {
        return city;
    }

    public String getAddress() {
        return address;
    }
}
