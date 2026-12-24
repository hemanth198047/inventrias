package com.abhis.retail.purchasing;

import com.abhis.retail.inventory.InventoryDtos.BatchIn;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class PurchasingDtos {
    private PurchasingDtos() {}
    public record Page<T>(List<T> items, long total, int limit, int offset) {}

    public record SupplierIn(@NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{1,20}") String code, @NotBlank @Size(max = 200) String name,
                             @Pattern(regexp = "[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]") String gstin,
                             @NotBlank @Pattern(regexp = "[0-9]{2}") String stateCode, String contactName, String phone, @Email String email,
                             String address, @Min(0) @Max(365) Integer paymentTermsDays, Integer version) {}
    public record SupplierOut(UUID id, String code, String name, String gstin, String stateCode, String contactName, String phone, String email,
                              String address, int paymentTermsDays, boolean active, int version) {}

    public record PoLineIn(@NotNull UUID variantId, @NotNull BigDecimal quantity, @NotNull BigDecimal unitCost) {}
    public record PoIn(@NotNull UUID locationId, @NotNull UUID supplierId, LocalDate orderDate, LocalDate expectedDate, String notes,
                       @NotEmpty @Valid List<PoLineIn> lines) {}
    public record PoLineOut(UUID id, int lineNo, UUID variantId, String sku, String name, BigDecimal orderedQty, BigDecimal receivedQty,
                            BigDecimal unitCost, BigDecimal gstRatePct, BigDecimal cessRatePct, BigDecimal taxable, BigDecimal taxAmount,
                            String trackingMode, boolean expiryTracked) {}
    public record PoOut(UUID id, String poNumber, String status, UUID locationId, UUID supplierId, String supplierName, LocalDate orderDate,
                        LocalDate expectedDate, String notes, BigDecimal taxableTotal, BigDecimal taxTotal, BigDecimal grandTotal,
                        List<PoLineOut> lines, int version) {}
    public record PoSummary(UUID id, String poNumber, String status, String supplierName, LocalDate orderDate, BigDecimal grandTotal) {}

    public record GrnLineIn(UUID poLineId, @NotNull UUID variantId, @NotNull BigDecimal quantity, BigDecimal unitCost, UUID batchId, @Valid BatchIn newBatch, List<String> serials) {}
    public record ChargeIn(@NotBlank String kind, @NotNull BigDecimal amount, String description) {}
    public record GrnIn(@NotNull UUID locationId, @NotNull UUID supplierId, UUID poId, String supplierRef, LocalDate receivedDate, String notes,
                        @NotEmpty @Valid List<GrnLineIn> lines, @Valid List<ChargeIn> charges, @Size(max = 80) String idempotencyKey) {}
    public record GrnLineOut(UUID id, UUID variantId, String sku, String name, UUID batchId, BigDecimal quantity, BigDecimal unitCost, BigDecimal landedUnitCost) {}
    public record GrnOut(UUID id, String grnNumber, String status, UUID locationId, UUID supplierId, String supplierName, UUID poId, String supplierRef,
                         LocalDate receivedDate, BigDecimal chargesTotal, List<GrnLineOut> lines) {}
    public record ReverseGrnIn(@NotBlank @Size(min = 3, max = 300) String reason) {}

    public record BillLineIn(UUID grnLineId, UUID variantId, @NotNull BigDecimal quantity, @NotNull BigDecimal unitPrice) {}
    public record BillIn(@NotNull UUID supplierId, @NotNull UUID locationId, UUID grnId, @NotBlank @Size(max = 60) String supplierBillNo,
                         @NotNull LocalDate billDate, LocalDate dueDate, BigDecimal otherCharges, BigDecimal roundOff, String notes,
                         @NotEmpty @Valid List<BillLineIn> lines) {}
    public record BillLineOut(UUID id, UUID variantId, String sku, BigDecimal quantity, BigDecimal unitPrice, BigDecimal gstRatePct,
                              BigDecimal taxable, BigDecimal cgst, BigDecimal sgst, BigDecimal igst, BigDecimal cess, String varianceNote) {}
    public record BillOut(UUID id, String billNumber, String supplierBillNo, UUID supplierId, String supplierName, LocalDate billDate, LocalDate dueDate,
                          String status, String matchStatus, BigDecimal taxable, BigDecimal taxTotal, BigDecimal otherCharges, BigDecimal roundOff,
                          BigDecimal total, BigDecimal paid, BigDecimal outstanding, List<BillLineOut> lines, int version) {}

    public record AllocationIn(@NotNull UUID billId, @NotNull BigDecimal amount) {}
    public record PaymentIn(@NotNull UUID supplierId, @NotNull BigDecimal amount, @NotBlank String method, String reference, LocalDate paidOn,
                            String note, @NotEmpty @Valid List<AllocationIn> allocations, @Size(max = 80) String idempotencyKey) {}
    public record PaymentOut(UUID id, String payNumber, BigDecimal amount, String method, boolean duplicate) {}

    public record ReturnLineIn(@NotNull UUID variantId, UUID batchId, @NotNull BigDecimal quantity, @NotNull BigDecimal unitCost) {}
    public record ReturnIn(@NotNull UUID locationId, @NotNull UUID supplierId, @NotBlank @Size(min = 3, max = 300) String reason, @NotEmpty @Valid List<ReturnLineIn> lines) {}
    public record ReturnOut(UUID id, String returnNumber, BigDecimal creditAmount) {}

    public record PayableRow(UUID supplierId, String supplierName, BigDecimal billed, BigDecimal paid, BigDecimal outstanding, BigDecimal overdue, BigDecimal returnCredits, BigDecimal netPayable) {}
}
