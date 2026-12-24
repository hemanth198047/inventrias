package com.abhis.retail.catalogue;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public final class CatalogueDtos {
    private CatalogueDtos() {}

    public record BarcodeIn(String code, String symbology, @NotBlank String origin, BigDecimal packQuantity, Boolean primary) {}
    public record AttrIn(UUID attributeId, UUID optionId) {}
    public record VariantIn(@NotBlank @Size(max = 40) String sku, @Size(max = 120) String variantName,
                            BigDecimal standardMrp, BigDecimal standardCost, BigDecimal standardSellingPrice,
                            Boolean isDefault, List<AttrIn> attributes, @Valid List<BarcodeIn> barcodes) {}
    public record ProductIn(@NotBlank @Size(max = 200) String name, @Size(max = 2000) String description,
                            UUID categoryId, UUID brandId, @NotBlank String itemType, @NotBlank String trackingMode,
                            Boolean expiryTracked, @NotBlank String baseUom, String hsnSac, UUID taxClassId,
                            String ownershipModel, Integer warrantyMonths, String serialKind, List<UUID> axisAttributeIds,
                            @NotEmpty @Valid List<VariantIn> variants) {}
    /** itemType, trackingMode, expiry and base unit are fixed at creation: they cannot change once stock can exist. */
    public record ProductUpdate(@NotBlank @Size(max = 200) String name, @Size(max = 2000) String description,
                                UUID categoryId, UUID brandId, String hsnSac, UUID taxClassId,
                                String ownershipModel, Integer warrantyMonths, int version) {}
    public record PriceUpdate(BigDecimal standardMrp, BigDecimal standardCost, BigDecimal standardSellingPrice, int version) {}
    public record LifecycleChange(@NotBlank String to, int version) {}
    public record NameIn(@NotBlank @Size(max = 100) String name, UUID parentId) {}

    public record Page<T>(List<T> items, long total, int limit, int offset) {}
    public record ProductSummary(UUID id, String name, String lifecycleState, String itemType, String trackingMode,
                                 String category, String brand, long variantCount, String primaryBarcode, int version) {}
    public record BarcodeOut(UUID id, String code, String symbology, String origin, BigDecimal packQuantity, boolean primary) {}
    public record AttrOut(String attribute, String value) {}
    public record VariantOut(UUID id, String sku, String variantName, BigDecimal standardMrp, BigDecimal standardCost,
                             BigDecimal standardSellingPrice, boolean isDefault, boolean active,
                             List<AttrOut> attributes, List<BarcodeOut> barcodes, int version) {}
    public record ProductDetail(UUID id, String name, String description, UUID categoryId, String category, UUID brandId, String brand,
                                String itemType, String trackingMode, boolean expiryTracked, String baseUom, String hsnSac,
                                UUID taxClassId, String lifecycleState, String ownershipModel, Integer warrantyMonths, String serialKind,
                                boolean hasVariants, List<VariantOut> variants, int version) {}
    public record LookupHit(UUID variantId, UUID productId, String name, String variantName, String sku, String matchedBy,
                            BigDecimal packQuantity, String lifecycleState, String trackingMode, boolean expiryTracked,
                            BigDecimal standardMrp, BigDecimal standardSellingPrice) {}
    public record CategoryOut(UUID id, UUID parentId, String name, boolean active) {}
    public record BrandOut(UUID id, String name, boolean active) {}
    public record UnitOut(String code, String name, String dimension, int quantityScale) {}
    public record TaxClassOut(UUID id, String code, String name, BigDecimal gstRatePct, BigDecimal cessRatePct, String sourceReference) {}
}
