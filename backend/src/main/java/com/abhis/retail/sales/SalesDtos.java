package com.abhis.retail.sales;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class SalesDtos {
    private SalesDtos() {}
    public record Page<T>(List<T> items, long total, int limit, int offset) {}

    public record CustomerIn(@NotBlank @Size(max = 200) String name, @Pattern(regexp = "[0-9+][0-9 -]{5,18}") String phone, @Email String email,
                             @Pattern(regexp = "[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]") String gstin, @Pattern(regexp = "[0-9]{2}") String stateCode,
                             String address, BigDecimal creditLimit, Boolean marketingConsent, Integer version) {}
    public record CustomerOut(UUID id, String name, String phone, String email, String gstin, String stateCode, String address, BigDecimal creditLimit,
                              boolean marketingConsent, boolean active, BigDecimal dues, BigDecimal storeCredit, int version) {}

    public record TillIn(@NotNull UUID locationId, @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{1,20}") String code, @NotBlank String name) {}
    public record TillOut(UUID id, UUID locationId, String code, String name, UUID openShiftId) {}
    public record OpenShiftIn(@NotNull UUID tillId, @NotNull BigDecimal openingFloat) {}
    public record CloseShiftIn(@NotNull BigDecimal countedCash, String note) {}
    public record CashMoveIn(@NotBlank String kind, @NotNull BigDecimal amount, @NotBlank @Size(min = 3, max = 200) String reason) {}
    public record ShiftOut(UUID id, UUID tillId, String tillCode, UUID locationId, String status, Instant openedAt, BigDecimal openingFloat, BigDecimal cashSales,
                           BigDecimal cashRefunds, BigDecimal receipts, BigDecimal payIn, BigDecimal payOut, BigDecimal expectedCash, BigDecimal countedCash, BigDecimal variance) {}

    public record SaleLineIn(@NotNull UUID variantId, @NotNull BigDecimal quantity, BigDecimal unitPrice, BigDecimal discountAmount, BigDecimal discountPct, java.util.List<String> serials, UUID promotionId) {}
    public record PaymentIn(@NotBlank String method, @NotNull BigDecimal amount, String reference) {}
    public record SaleIn(@NotNull UUID shiftId, UUID customerId, @NotEmpty @Valid List<SaleLineIn> lines, @NotEmpty @Valid List<PaymentIn> payments,
                         @Size(max = 80) String idempotencyKey, String notes) {}
    public record SaleLineOut(UUID id, int lineNo, UUID variantId, String sku, String name, UUID batchId, String batchNo, BigDecimal quantity, BigDecimal unitMrp, BigDecimal unitPrice,
                              BigDecimal discount, BigDecimal lineTotal, BigDecimal gstRatePct, BigDecimal taxable, BigDecimal returnedQty, String hsnSac) {}
    /** Who is selling, as recorded in the entity and location settings. Printed on the invoice; blank fields mean the owner has not filled them in. */
    public record Seller(String legalName, String gstin, String address, String stateCode, String locationName) {}
    public record SalePaymentOut(String method, BigDecimal amount, String reference, String verification) {}
    public record SaleOut(UUID id, String invoiceNo, Instant soldAt, UUID locationId, UUID customerId, String customerName, boolean intraState, BigDecimal taxable,
                          BigDecimal cgst, BigDecimal sgst, BigDecimal igst, BigDecimal cess, BigDecimal discountTotal, BigDecimal roundOff, BigDecimal total,
                          BigDecimal tendered, BigDecimal changeGiven, String cashier, List<SaleLineOut> lines, List<SalePaymentOut> payments, boolean duplicate, Seller seller, String customerGstin) {}
    public record SaleSummary(UUID id, String invoiceNo, Instant soldAt, String customerName, BigDecimal total, String cashier,
                              String locationName, String customerPhone, BigDecimal returned, BigDecimal onCredit, String status) {}
    /** Who the invoice is addressed to (Rule 46 recipient particulars): only what is recorded on the customer. */
    public record Recipient(String name, String phone, String gstin, String stateCode, String address) {}
    /** One credit note against an invoice. Taxable value and tax are the invoice lines' own, in proportion to what was returned. */
    public record CreditNoteLine(String sku, String name, String hsnSac, BigDecimal gstRatePct, BigDecimal quantity, BigDecimal taxable, BigDecimal tax, BigDecimal total) {}
    public record CreditNoteOut(UUID id, String creditNoteNo, Instant issuedAt, String reason, String refundMethod, BigDecimal taxable, BigDecimal tax, BigDecimal total, java.util.List<CreditNoteLine> lines) {}
    /** Everything the invoice screen prints: the sale, who it is for, what was returned, and how much was left on credit. */
    public record InvoiceDocument(SaleOut sale, Recipient recipient, java.util.List<CreditNoteOut> creditNotes, BigDecimal onCredit, BigDecimal returned, String status) {}

    public record ReturnLineIn(@NotNull UUID saleLineId, @NotNull BigDecimal quantity, @NotBlank String disposition, java.util.List<String> serials) {}
    public record ReturnIn(@NotNull UUID saleId, UUID shiftId, @NotBlank @Size(min = 3, max = 300) String reason, @NotBlank String refundMethod, String refundReference,
                           @NotEmpty @Valid List<ReturnLineIn> lines) {}
    public record ReturnOut(UUID id, String creditNoteNo, BigDecimal total, String refundMethod) {}
    public record ReceiptIn(@NotNull UUID customerId, @NotNull UUID locationId, UUID shiftId, @NotNull BigDecimal amount, @NotBlank String method, String reference) {}
    public record ReceiptOut(UUID id, String receiptNo, BigDecimal amount) {}
    public record UpiPayload(String payload, String warning) {}
}
