package com.reboot.publication.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "publications")
public class Publication {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(updatable = false, nullable = false)
    private UUID id;

    @Column(name = "device_id")
    private UUID deviceId;

    private Long ownershipRevision;
    private UUID heldAttempt;

    public Long getOwnershipRevision() { return ownershipRevision; }
    public void bindRevision(long revision) {
        if (ownershipRevision != null) throw new IllegalStateException("Ownership already bound");
        ownershipRevision = revision;
    }

    public UUID getHeldAttempt() { return heldAttempt; }
    public void setHeldAttempt(UUID attempt) { heldAttempt = attempt; }

    @Column(name = "owner_user_id", nullable = false, updatable = false)
    private UUID ownerUserId;

    @Column(name = "owner_organization_id", updatable = false)
    private UUID ownerOrganizationId;

    @Enumerated(EnumType.STRING)
    @Column(name = "publication_type", nullable = false, length = 32)
    private PublicationType publicationType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private PublicationStatus status = PublicationStatus.DRAFT;

    @Column(length = 150)
    private String title;

    @Column(columnDefinition = "text")
    private String description;

    @Column(length = 64)
    private String category;

    @Column(name = "device_condition", length = 32)
    private String deviceCondition;

    @Column(length = 128)
    private String location;

    @Column(precision = 12, scale = 2)
    private BigDecimal price;

    @Column(length = 3)
    private String currency = "USD";

    @Column(name = "ai_generated", nullable = false)
    private boolean aiGenerated;

    @Column(name = "user_confirmed", nullable = false)
    private boolean userConfirmed;

    @Version
    @Column(nullable = false)
    private long version;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    protected Publication() {
    }

    public Publication(UUID deviceId, UUID ownerUserId, UUID ownerOrganizationId,
                       PublicationType publicationType) {
        this.deviceId = deviceId;
        this.ownerUserId = ownerUserId;
        this.ownerOrganizationId = ownerOrganizationId;
        this.publicationType = publicationType;
    }

    public UUID getId() {
        return id;
    }

    public void attachDevice(UUID deviceId) {
        if (this.deviceId != null || status != PublicationStatus.DRAFT) {
            throw new IllegalStateException("Cannot attach device.");
        }
        this.deviceId = deviceId;
    }

    public UUID getDeviceId() {
        return deviceId;
    }

    public UUID getOwnerUserId() {
        return ownerUserId;
    }

    public UUID getOwnerOrganizationId() {
        return ownerOrganizationId;
    }

    public PublicationType getPublicationType() {
        return publicationType;
    }

    public PublicationStatus getStatus() {
        return status;
    }

    public void setStatus(PublicationStatus status) {
        this.status = status;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getCategory() {
        return category;
    }

    public void setCategory(String category) {
        this.category = category;
    }

    public String getDeviceCondition() {
        return deviceCondition;
    }

    public void setDeviceCondition(String deviceCondition) {
        this.deviceCondition = deviceCondition;
    }

    public String getLocation() {
        return location;
    }

    public void setLocation(String location) {
        this.location = location;
    }

    public BigDecimal getPrice() {
        return price;
    }

    public void setPrice(BigDecimal price) {
        this.price = price;
    }

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public boolean isAiGenerated() {
        return aiGenerated;
    }

    public void setAiGenerated(boolean aiGenerated) {
        this.aiGenerated = aiGenerated;
    }

    public boolean isUserConfirmed() {
        return userConfirmed;
    }

    public void setUserConfirmed(boolean userConfirmed) {
        this.userConfirmed = userConfirmed;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public OffsetDateTime getUpdatedAt() {
        return updatedAt;
    }

    public long getVersion() {
        return version;
    }
}
