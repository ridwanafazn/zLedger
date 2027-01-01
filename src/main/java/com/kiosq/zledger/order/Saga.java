package com.kiosq.zledger.order;

import java.util.List;
import java.util.UUID;

/**
 * Satu pekerjaan pesanan yang melewati beberapa service (ADR-014).
 *
 * @param attempts 0 selama masih dikerjakan permintaan yang memulainya
 */
record Saga(UUID id, UUID orderId, Kind kind, String payload, int attempts) {

    enum Kind { CREATE, PAY, RELEASE, FULFIL, REFUND }

    enum Outcome { COMPLETED, COMPENSATED }

    record Create(boolean voucher) {
    }

    record Pay(String ownerId, String storeOwner, long idr, long points) {
    }

    record Release(boolean voucher) {
    }

    record Fulfil(OrderStatus status, String actor) {
    }

    record Refund(UUID refundId, String storeOwner, String actor, String note, List<String> restock) {
    }
}
