package com.kiosq.zledger.remote;

import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * Bagian aplikasi yang dijalankan satu proses, dipilih lewat profil Spring dengan nama yang sama (ADR-013). Tanpa salah
 * satunya, semua modul berjalan dalam satu proses.
 */
enum ServiceRole {

    /** Uang, voucher, lokasi, akun, dan waralaba. */
    LEDGER(List.of("controller", "service", "repository", "franchise", "infrastructure.storage", "infrastructure.job",
            "infrastructure.metrics.SystemMetricsReader", "infrastructure.kafka.LoyaltyPointsConsumer",
            "infrastructure.kafka.DeadLetterService", "infrastructure.config.RegistrationConfig",
            "infrastructure.config.SettlementConfig", "infrastructure.security.DatabaseUserDetailsService",
            "infrastructure.security.UserBootstrap", "infrastructure.security.RefreshTokenService",
            "infrastructure.security.LoginAttemptService"), List.of()),

    /** Katalog, rak belanja, pesanan, dan pengembalian. */
    ORDER(List.of("catalog", "storefront", "order"), List.of("products", "product_components", "orders", "order_items",
            "order_status_history", "order_refunds", "order_refund_items", "order_sagas")),

    /** Stok, pembelian, pengiriman, dan tabung. */
    INVENTORY(List.of("inventory", "procurement", "asset"), List.of("stock_balances", "stock_movements", "stock_lots",
            "lot_balances", "stock_movement_lots", "stock_reservations", "stock_operations", "suppliers",
            "purchase_orders", "purchase_order_items", "goods_receipts", "goods_receipt_items", "stock_transfers",
            "stock_transfer_items", "stock_transfer_lots", "reorder_rules", "replenishment_suggestions", "stock_counts",
            "stock_count_items", "quarantined_stock", "recalls", "serialized_assets", "asset_events", "asset_swaps"));

    private static final String ROOT = "com.kiosq.zledger.";

    private final List<String> modules;
    /** Tabel yang disalin dari database asal, menurut urutan foreign key. */
    private final List<String> tables;

    ServiceRole(List<String> modules, List<String> tables) {
        this.modules = modules;
        this.tables = tables;
    }

    static Optional<ServiceRole> active(Environment environment) {
        List<ServiceRole> roles = Arrays.stream(values())
                .filter(role -> environment.acceptsProfiles(Profiles.of(role.profile()))).toList();
        if (roles.size() > 1) {
            throw new IllegalStateException("Pilih satu peran saja, bukan " + roles);
        }
        return roles.stream().findFirst();
    }

    String profile() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }

    List<String> tables() {
        return tables;
    }

    /** Class yang tidak dimiliki peran mana pun dipakai bersama. */
    boolean runs(String className) {
        return Arrays.stream(values()).filter(role -> role.owns(className)).findFirst().orElse(this) == this;
    }

    private boolean owns(String className) {
        return modules.stream().map(ROOT::concat).anyMatch(module -> className.equals(module)
                || className.startsWith(module + ".") || className.startsWith(module + "$"));
    }
}
