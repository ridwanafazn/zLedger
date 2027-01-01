package com.kiosq.zledger.procurement;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Pesanan pembelian ke supplier untuk satu pusat distribusi.
 *
 * @param total    {@code null} untuk petugas DC, yang tidak perlu tahu harga beli
 * @param receipts kosong di daftar
 */
public record PurchaseOrderResponse(UUID id, String poNumber, Status status, UUID supplierId, String supplierName,
                                    UUID dcId, String dcName, LocalDate expectedOn, String note, Long total,
                                    String createdBy, Instant orderedAt, Instant createdAt, List<Item> items,
                                    List<Receipt> receipts) {

    public enum Status { DRAFT, ORDERED, PARTIALLY_RECEIVED, RECEIVED, CLOSED, CANCELLED }

    public record Item(String sku, String name, int quantity, Long unitCost, int received) {
    }

    public record Receipt(UUID id, String receiptNumber, String deliveryNote, String receivedBy, Instant createdAt,
                          List<ReceiptLine> lines) {
    }

    public record ReceiptLine(String sku, String lotCode, LocalDate expiresOn, int accepted, int rejected,
                              String rejectReason) {
    }

    PurchaseOrderResponse withoutCosts() {
        return new PurchaseOrderResponse(id, poNumber, status, supplierId, supplierName, dcId, dcName, expectedOn, note,
                null, createdBy, orderedAt, createdAt,
                items.stream().map(i -> new Item(i.sku(), i.name(), i.quantity(), null, i.received())).toList(),
                receipts);
    }
}
