package com.abhis.retail.core.tax;

/** Minimal intra/inter-state decision for simple goods sales. SEZ, exports, services, e-commerce rules NOT handled. */
public final class PlaceOfSupply {
    private PlaceOfSupply() {}
    public static boolean isIntraState(String supplierStateCode, String placeOfSupplyStateCode) {
        return normalise(supplierStateCode).equals(normalise(placeOfSupplyStateCode));
    }
    private static String normalise(String code) {
        if (code == null || !code.trim().matches("\\d{2}")) throw new IllegalArgumentException("GST state code must be two digits, got: " + code);
        return code.trim();
    }
}
