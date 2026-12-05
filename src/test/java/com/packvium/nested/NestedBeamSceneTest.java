package com.packvium.nested;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.packvium.domain.Item;
import com.packvium.result.PackingResult;
import com.packvium.serialization.DecodedRequest;
import com.packvium.serialization.JsonReader;
import com.packvium.serialization.RequestDecoder;
import com.packvium.serialization.ResultEncoder;
import com.packvium.serialization.UnsupportedFields;
import com.packvium.support.CanonicalJson;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class NestedBeamSceneTest {
    @Test
    void refusesABeamWidthBelowOne() {
        IllegalArgumentException refusal = assertThrows(IllegalArgumentException.class, () -> new NestedPacker(0));
        assertEquals("level_beam_width must be a positive integer", refusal.getMessage());
        assertEquals(1, new NestedPacker().levelBeamWidth());
    }

    /**
     * The nested-beam scene Python wrote at the tag: what the beam decides on each level. Runs
     * when {@code PACKVIUM_TAG_ROOT} names a checkout of the Packvium suite repository at v1.10.0
     * or later. Its fixed-placement cases are for engines whose levels are whole requests.
     */
    @Test
    void matchesTheSharedScene() throws IOException {
        String root = System.getenv("PACKVIUM_TAG_ROOT");
        assumeTrue(root != null, "PACKVIUM_TAG_ROOT not set");
        Path scene = Path.of(root, "conformance", "scene", "nested-beam.json");
        assumeTrue(Files.exists(scene), "no nested-beam scene at the tag");
        Map<?, ?> document = (Map<?, ?>) JsonReader.parse(Files.readString(scene, StandardCharsets.UTF_8));
        int checked = 0;
        for (Object raw : (List<?>) document.get("cases")) {
            Map<?, ?> scenario = (Map<?, ?>) raw;
            String name = String.valueOf(scenario.get("name"));
            assertEquals(projections((List<?>) scenario.get("expected")), packed(scenario), name);
            checked++;
        }
        assertTrue(checked > 0);
    }

    private static List<String> packed(Map<?, ?> scenario) {
        List<?> levels = (List<?>) scenario.get("levels");
        int width = ((Long) scenario.get("level_beam_width")).intValue();
        if (levels.isEmpty()) {
            return projections(List.of());
        }
        Map<?, ?> first = (Map<?, ?>) ((Map<?, ?>) levels.get(0)).get("request");
        List<Item> items = decode(first, first).items();
        List<PackingLevel> packingLevels = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (Object entry : levels) {
            Map<?, ?> level = (Map<?, ?>) entry;
            DecodedRequest decoded = decode((Map<?, ?>) level.get("request"), first);
            names.add(String.valueOf(level.get("name")));
            packingLevels.add(new PackingLevel(names.get(names.size() - 1), decoded.containers(),
                    Optional.of(decoded.config())));
        }
        List<PackingResult> results = new NestedPacker(width).pack(items, packingLevels).levels();
        ResultEncoder encoder = new ResultEncoder("mm", "g");
        List<String> projected = new ArrayList<>();
        for (int index = 0; index < results.size(); index++) {
            projected.add(projection(names.get(index), encoder.encode(results.get(index))));
        }
        return projected;
    }

    /**
     * A later level lists no items, which a request cannot; only its containers and
     * configuration are read, so it borrows the first level's items to decode.
     */
    private static DecodedRequest decode(Map<?, ?> request, Map<?, ?> first) {
        Map<Object, Object> complete = new LinkedHashMap<>(request);
        complete.put("items", first.get("items"));
        return new RequestDecoder(UnsupportedFields.CURRENT).decode(complete);
    }

    /** The scene's own projection: containers and placements as multisets, instance numbers dropped. */
    private static String projection(String name, Map<String, Object> result) {
        List<String> containers = new ArrayList<>();
        for (Object raw : (List<?>) result.get("containers")) {
            Map<?, ?> container = (Map<?, ?>) raw;
            List<String> placements = new ArrayList<>();
            for (Object entry : (List<?>) container.get("placements")) {
                Map<?, ?> placement = (Map<?, ?>) entry;
                Map<?, ?> position = (Map<?, ?>) placement.get("position");
                placements.add(CanonicalJson.encode(List.of(kind(placement.get("item_type")),
                        ticks(position, "x"), ticks(position, "y"), ticks(position, "z"),
                        placement.get("orientation"))));
            }
            placements.sort(Comparator.naturalOrder());
            containers.add(CanonicalJson.encode(List.of(container.get("container_type"), placements)));
        }
        List<String> unpacked = new ArrayList<>();
        for (Object entry : (List<?>) result.get("unpacked_items")) {
            unpacked.add(kind(((Map<?, ?>) entry).get("item_type")));
        }
        return describe(name, result.get("complete"), result.get("score"), containers, unpacked);
    }

    private static List<String> projections(List<?> expected) {
        List<String> projected = new ArrayList<>();
        for (Object raw : expected) {
            Map<?, ?> level = (Map<?, ?>) raw;
            List<String> containers = new ArrayList<>();
            for (Object entry : (List<?>) level.get("containers")) {
                Map<?, ?> container = (Map<?, ?>) entry;
                List<String> placements = new ArrayList<>();
                for (Object placement : (List<?>) container.get("placements")) {
                    placements.add(CanonicalJson.encode(placement));
                }
                placements.sort(Comparator.naturalOrder());
                containers.add(CanonicalJson.encode(List.of(container.get("container_type"), placements)));
            }
            List<String> unpacked = new ArrayList<>();
            ((List<?>) level.get("unpacked")).forEach(item -> unpacked.add(String.valueOf(item)));
            projected.add(describe(String.valueOf(level.get("name")), level.get("complete"), level.get("score"),
                    containers, unpacked));
        }
        return projected;
    }

    private static String describe(String name, Object complete, Object score, List<String> containers,
            List<String> unpacked) {
        containers.sort(Comparator.naturalOrder());
        unpacked.sort(Comparator.naturalOrder());
        return name + " complete=" + complete + " score=" + score + " containers=" + containers
                + " unpacked=" + unpacked;
    }

    private static Object ticks(Map<?, ?> position, String axis) {
        return ((Map<?, ?>) position.get(axis)).get("ticks");
    }

    /** A handed-up item is named after its packed container; its instance number is not compared. */
    private static String kind(Object itemType) {
        String text = String.valueOf(itemType);
        int mark = text.indexOf('#');
        return mark < 0 ? text : text.substring(0, mark);
    }
}
