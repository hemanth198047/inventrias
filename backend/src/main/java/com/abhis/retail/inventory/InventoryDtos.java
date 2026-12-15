package com.abhis.retail.inventory;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class InventoryDtos {
    private InventoryDtos() {}
    public record BatchIn(@NotBlank @Size(max = 60) String batchNo, LocalDate mfgDate, LocalDate expiryDate, BigDecimal mrp) {}
    /** type: OPENING (qty>0), ADJUSTMENT (signed qty), WRITE_OFF (qty>0, removes stock). */
    public record ManualMovementIn(@NotNull UUID locationId, @NotNull UUID variantId, @NotBlank String type, @NotNull BigDecimal quantity,
                                   BigDecimal unitCost, UUID batchId, @Valid BatchIn newBatch, @Size(max = 300) String reason,
                                   @Size(max = 80) String idempotencyKey) {}
    public record ReverseIn(@NotBlank @Size(min = 3, max = 300) String reason, @Size(max = 80) String idempotencyKey) {}
    public record MovementOut(long id, UUID locationId, UUID variantId, String sku, String productName, UUID batchId, String batchNo,
                              String movementType, BigDecimal quantityDelta, BigDecimal unitCost, String reason, String referenceType,
                              String referenceId, Long reversesId, boolean reversed, String postedBy, Instant postedAt) {}
    public record PostResult(long ledgerId, BigDecimal onHand, BigDecimal avgCost, boolean duplicate) {}
    public record StockRow(UUID locationId, String locationCode, UUID variantId, String sku, String productName, UUID batchId, String batchNo,
                           LocalDate expiryDate, BigDecimal onHand, BigDecimal reserved, BigDecimal available, BigDecimal avgCost,
                           BigDecimal valueAvg, BigDecimal valueFifo) {}
    public record Page<T>(List<T> items, long total, int limit, int offset) {}
    public record ReserveIn(@NotNull UUID locationId, @NotNull UUID variantId, UUID batchId, @NotNull BigDecimal quantity,
                            String referenceType, String referenceId, Integer ttlMinutes) {}
    public record ReservationOut(UUID id, UUID locationId, UUID variantId, UUID batchId, BigDecimal quantity, String status, Instant expiresAt) {}
}
