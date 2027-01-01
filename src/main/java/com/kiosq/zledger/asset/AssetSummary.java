package com.kiosq.zledger.asset;

/** Jumlah tabung per jenis dan status di satu lokasi. */
public record AssetSummary(AssetResponse.Kind kind, AssetResponse.Status status, long count) {
}
