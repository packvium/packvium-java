package com.packvium.serialization;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.packvium.Packer;
import com.packvium.config.PackingConfig;
import com.packvium.domain.Container;
import com.packvium.domain.Dimensions;
import com.packvium.domain.Item;
import com.packvium.support.RequestObjects;
import com.packvium.support.RequestRules;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The 1,000,000-unit ceiling, checked at admission and never by expanding units. Nothing
 * here packs a million units: admitting tests stop at {@code RequestRules.check} and
 * {@code RequestObjects.check}, and refusing tests run the whole entry point and bound what the
 * thread allocated, which a million instances would exceed many times over.
 */
class UnitsCeilingBoundaryTest {
    private static final long CEILING = 1_000_000L;
    private static final List<String> REFUSED = List.of("above_maximum", "/items",
            "must hold at most 1000000 units in all");
    private static final long EXPANSION_FLOOR_BYTES = 64L * 1024 * 1024;

    @Test
    void aTotalAtOrBelowTheCeilingIsAdmittedOnBothPaths() {
        for (long total : new long[] {CEILING - 1, CEILING}) {
            for (int lines = 1; lines <= 3; lines++) {
                long[] quantities = split(total, lines);
                assertDoesNotThrow(() -> RequestRules.check(JsonReader.parse(json(quantities))), total + "/" + lines);
                assertDoesNotThrow(() -> RequestObjects.check(items(quantities),
                        List.of(Container.builder("box", Dimensions.mm(200, 200, 200)).build()),
                        PackingConfig.fast(60_000), List.of(), null), total + "/" + lines);
            }
        }
    }

    @Test
    void aTotalOnePastTheCeilingIsRefusedOnBothPathsBeforeExpansion() {
        com.sun.management.ThreadMXBean threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long thread = Thread.currentThread().getId();
        for (int lines = 1; lines <= 3; lines++) {
            long[] quantities = split(CEILING + 1, lines);
            long before = threads.getThreadAllocatedBytes(thread);
            InvalidRequestException json = assertThrows(InvalidRequestException.class,
                    () -> RequestPacker.pack(JsonReader.parse(json(quantities))));
            InvalidRequestException object = assertThrows(InvalidRequestException.class,
                    () -> new Packer(PackingConfig.fast(60_000)).pack(items(quantities),
                            List.of(Container.builder("box", Dimensions.mm(200, 200, 200)).build())));
            for (InvalidRequestException error : List.of(json, object)) {
                assertEquals("invalid_request", error.errorCode());
                assertEquals(REFUSED, List.of(error.reason(), error.field(), error.detail()));
            }
            assertTrue(threads.getThreadAllocatedBytes(thread) - before < EXPANSION_FLOOR_BYTES, lines + " lines");
        }
    }

    @Test
    void theV1130PairThatWasAdmittedIsRefusedAtItems() {
        InvalidRequestException error = assertThrows(InvalidRequestException.class,
                () -> RequestRules.check(JsonReader.parse(json(new long[] {600_000, 400_001}))));
        assertEquals(REFUSED, List.of(error.reason(), error.field(), error.detail()));
    }

    @Test
    void theScanStopsAtTheFirstRowThatPassesTheCeiling() {
        // A null after the tipping row would fail an unboxing: the scan never reads it.
        List<Long> rows = new ArrayList<>(List.of(600_000L, 400_001L));
        rows.add(null);
        InvalidRequestException error = assertThrows(InvalidRequestException.class,
                () -> RequestRules.totalItemUnits(rows));
        assertEquals(REFUSED, List.of(error.reason(), error.field(), error.detail()));
        assertDoesNotThrow(() -> RequestRules.totalItemUnits(List.of(CEILING)));
    }

    @Test
    void theUnitsCeilingFollowsTheTotalWeightAndPrecedesTheBilledWeight() {
        String heavy = json(new long[] {600_000, 400_001}).replace("\"weight\": \"1000\"",
                "\"weight\": {\"value\": \"4611686018427387904\", \"unit\": \"ticks\"}");
        InvalidRequestException weight = assertThrows(InvalidRequestException.class,
                () -> RequestRules.check(JsonReader.parse(heavy)));
        assertEquals(List.of("above_maximum", "/items",
                "must weigh at most 9223372036854775807 ticks in all, with the heaviest tare"),
                List.of(weight.reason(), weight.field(), weight.detail()));
        String billed = json(new long[] {600_000, 400_001})
                .replace("\"configuration\": {\"solver_profile\": \"fast\"}",
                        "\"configuration\": {\"solver_profile\": \"fast\", \"objective\": \"shipping_cost\", "
                                + "\"dimensional_weight_divisor\": 1, \"dimensional_weight_length_unit\": \"mm\", "
                                + "\"dimensional_weight_weight_unit\": \"lb\"}")
                .replace("\"inner_dimensions\": {\"length\": \"200\", \"width\": \"200\", \"height\": \"200\"}",
                        "\"quantity\": 1, \"inner_dimensions\": {\"length\": \"2000\", \"width\": \"2000\", "
                                + "\"height\": \"2000\"}");
        InvalidRequestException units = assertThrows(InvalidRequestException.class,
                () -> RequestRules.check(JsonReader.parse(billed)));
        assertEquals(REFUSED, List.of(units.reason(), units.field(), units.detail()));
    }

    private static long[] split(long total, int lines) {
        long[] quantities = new long[lines];
        for (int line = 0; line < lines; line++) {
            quantities[line] = total / lines + (line < total % lines ? 1 : 0);
        }
        return quantities;
    }

    private static List<Item> items(long[] quantities) {
        List<Item> items = new ArrayList<>();
        for (int index = 0; index < quantities.length; index++) {
            items.add(Item.builder("cube-" + index, Dimensions.mm(100, 100, 100)).quantity(quantities[index]).build());
        }
        return items;
    }

    private static String json(long[] quantities) {
        List<String> items = new ArrayList<>();
        for (int index = 0; index < quantities.length; index++) {
            items.add("{\"id\": \"cube-%d\", \"quantity\": %d, \"weight\": \"1000\", \"dimensions\": "
                    .formatted(index, quantities[index])
                    + "{\"length\": \"100\", \"width\": \"100\", \"height\": \"100\"}}");
        }
        return "{\"items\": [" + String.join(", ", items) + "], \"containers\": [{\"id\": \"box\", "
                + "\"inner_dimensions\": {\"length\": \"200\", \"width\": \"200\", \"height\": \"200\"}}], "
                + "\"configuration\": {\"solver_profile\": \"fast\"}}";
    }
}
