package com.abhis.retail.stockops;

import com.abhis.retail.inventory.InventoryDtos.BatchIn;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class StockOpsDtos {
    private StockOpsDtos() {}
    public record Page<T>(List<T> items, long total, int limit, int offset) {}

    public record TransferLineIn(@NotNull UUID variantId, UUID batchId, @NotNull BigDecimal quantity) {}
    public record TransferIn(@NotNull UUID fromLocationId, @NotNull UUID toLocationId, String notes, @NotEmpty @Valid List<TransferLineIn> lines) {}
    public record TransferLineOut(UUID id, UUID variantId, String sku, String name, UUID batchId, BigDecimal qtySent, BigDecimal qtyReceived, BigDecimal unitCost, String shortReason) {}
    public record TransferOut(UUID id, String number, String status, UUID fromLocationId, UUID toLocationId, String notes, Instant sentAt, Instant receivedAt, List<TransferLineOut> lines, int version) {}
    public record ReceiveLineIn(@NotNull UUID lineId, @NotNull BigDecimal quantityReceived, String shortReason) {}
    public record ReceiveIn(@NotEmpty @Valid List<ReceiveLineIn> lines) {}

    public record CountStartIn(@NotNull UUID locationId, String note) {}
    public record CountEntryIn(@NotNull UUID variantId, UUID batchId, @NotNull BigDecimal countedQty) {}
    public record CountEntriesIn(@NotEmpty @Valid List<CountEntryIn> entries) {}
    public record CountSubmitIn(Boolean zeroUncounted) {}
    public record CountLineOut(UUID id, UUID variantId, String sku, String name, UUID batchId, String batchNo, BigDecimal systemQty, BigDecimal countedQty, BigDecimal adjustment) {}
    public record CountOut(UUID id, String number, String status, UUID locationId, String note, Instant startedAt, List<CountLineOut> lines) {}

    public record SerialReceiveIn(@NotNull UUID locationId, @NotNull UUID variantId, @NotEmpty List<@NotBlank String> serials, @NotNull BigDecimal unitCost) {}
    public record SerialOut(UUID id, String serial, UUID variantId, String sku, String productName, String status, UUID locationId, BigDecimal cost, String invoiceNo, Instant soldAt, LocalDate warrantyUntil, String warrantyState) {}

    public record ConvOutLineIn(@NotNull UUID variantId, @NotNull BigDecimal quantity, @NotNull BigDecimal basisQty, UUID batchId, @Valid BatchIn newBatch, Boolean inheritBatch) {}
    public record RepackIn(@NotNull UUID locationId, @NotNull UUID inputVariantId, UUID inputBatchId, @NotNull BigDecimal inputQty, @NotEmpty @Valid List<ConvOutLineIn> outputs,
                           String wastageReason, @Size(max = 300) String note) {}
    public record BomLineIn(@NotNull UUID variantId, @NotNull BigDecimal quantity) {}
    public record BomIn(@NotBlank @Size(max = 120) String name, @NotNull UUID outputVariantId, @NotNull BigDecimal outputQty, @NotEmpty @Valid List<BomLineIn> components) {}
    public record BomOut(UUID id, String name, UUID outputVariantId, String outputSku, BigDecimal outputQty, boolean active, List<BomLineIn> components) {}
    public record AssembleIn(@NotNull UUID locationId, @NotNull UUID bomId, @NotNull BigDecimal batches, String note) {}
    public record ConversionOut(UUID id, String number, String kind, BigDecimal wastageQty, BigDecimal totalCost, List<ConvLineOut> lines) {}
    public record ConvLineOut(String direction, UUID variantId, String sku, BigDecimal quantity, BigDecimal unitCost) {}
}
