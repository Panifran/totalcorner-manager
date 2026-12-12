package com.footiqo.manager;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Regla estable de nombres comerciales B5/B7.
 * Conserva los ocho productos historicos de WooCommerce sin renombrarlos.
 * Todas las ligas nuevas usan el ID Footiqo para evitar colisiones de slugs
 * (ej.: Italia LS3 serie_a frente a Brasil LS8 serie_a).
 * Mantener sincronizada con HistoricalOddsPackager.commercialStem.
 */
public final class CommercialPackageNames {
    private static final Set<Integer> LEGACY_PUBLISHED_IDS = Collections.unmodifiableSet(
            new HashSet<Integer>(Arrays.asList(1, 2, 3, 4, 5, 6, 18, 28)));

    private CommercialPackageNames() { }

    public static String stem(int lsId, String exporterSlug) {
        if (lsId <= 0) throw new IllegalArgumentException("LS ID invalido: " + lsId);
        if (exporterSlug == null || !exporterSlug.matches("[A-Za-z0-9_-]+"))
            throw new IllegalArgumentException("Slug Exporter invalido: " + exporterSlug);
        return LEGACY_PUBLISHED_IDS.contains(lsId) ? exporterSlug : "ls" + lsId + "_" + exporterSlug;
    }

    public static String zip(int lsId, String exporterSlug, String type) {
        if (!"Current".equals(type) && !"Historical".equals(type))
            throw new IllegalArgumentException("Tipo de paquete invalido: " + type);
        return "Footiqo_Historical_Odds_" + stem(lsId, exporterSlug) + "_" + type + ".zip";
    }
}
