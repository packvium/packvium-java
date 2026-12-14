import com.packvium.serialization.RequestPacker;
import com.packvium.validation.ResultIssue;
import com.packvium.validation.ResultValidator;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Stacking groups: which goods may rest directly on which.
 *
 * <p>Run it:
 *
 * <pre>
 *     java -cp target/packvium-1.13.0.jar examples/StackingGroups.java
 * </pre>
 *
 * <p>A warehouse rule often reads "glass carries only glass or cartons, never drums". The older
 * fields cannot say it. {@code stackable: false} forbids everything on top.
 * {@code incompatible_tags} keeps two items out of the same container, which is far stronger than
 * "not on top of".
 *
 * <p>Two item fields say it exactly. {@code stacking_group} names an item's class.
 * {@code accepts_stacking_groups} lists the classes an item may carry directly on its top face. An
 * empty list means anything may rest on it. A non-empty list is closed: an item with no class is in
 * no list, so it is refused too.
 *
 * <p>The scene is one loading bay with room for one crate on the floor and one on top. The same
 * goods are packed without the rule and with it.
 */
public final class StackingGroups {
    // Counted work decides where the search stops, so a busy host cannot change the answer. The
    // wall clock is only a safety fuse against a genuine hang.
    private static final Map<String, Object> CONFIGURATION = Map.of("time_limit_ms", 60_000L,
            "effort_budget", Map.of("max_restarts", 8L));

    // The glass crate must stand on the floor. Without that the solver would simply put the drum
    // underneath it: the rule judges only what rests on glass, and glass on a drum is allowed.
    // Pinning the glass down makes "drum on glass" the only way to fit both.
    private static final Map<String, Object> GLASS_FREE = crate("glass", "A", List.of(), true);
    private static final Map<String, Object> GLASS_RULED = crate("glass", "A", List.of("A", "B"), true);
    private static final Map<String, Object> DRUM = crate("drum", "C", List.of(), false);

    public static void main(String[] arguments) {
        System.out.print("one bay, glass on the floor, a drum to load\n");
        Map<String, Object> free = show("  without the rule", request(List.of(GLASS_FREE, DRUM)));
        show("  with the rule   ", request(List.of(GLASS_RULED, DRUM)));

        // The drum is left behind, but its reason is not `stacking_group_incompatible`. The floor
        // is always a legal place as far as this rule goes, so the rule alone never proves an item
        // unplaceable. What left the drum out is that the one bay's floor was taken.
        //
        // The rule's own code appears where a plan is checked. Validate the first answer against
        // the request that carries the rule, and the drum resting on the glass is named.
        System.out.print("\nthe first plan, checked against the rule\n");
        for (ResultIssue issue : ResultValidator.validate(request(List.of(GLASS_RULED, DRUM)), free)) {
            System.out.printf("  %s: %s\n", issue.code(), issue.detail());
        }

        // With bays to spare the rule costs a bay instead of an item.
        System.out.print("\nthe same rule, three other scenes\n");
        show("  unlimited bays, with the rule", request(List.of(GLASS_RULED, DRUM), Optional.empty(), "1000"));

        // A non-empty list is closed. A pallet nobody classified has no group, so it is in no list
        // and the glass refuses it as it refused the drum. A forgotten classification fails
        // closed, never open. The two crates cannot share the bay, and either one fills it alone,
        // so one of them is left behind.
        show("  glass and an unclassified pallet",
                request(List.of(GLASS_RULED, crate("pallet", null, List.of(), false))));

        // The rule is direct, not transitive. A carton (group B) may rest on the glass, and the
        // carton has no list of its own, so the drum may rest on the carton. The glass's list says
        // nothing about what sits two levels up: the weight of the whole column is the job of
        // `max_top_load`, `max_stacked_items` and `max_stack_density`.
        show("  a taller bay with a carton between",
                request(List.of(GLASS_RULED, crate("carton", "B", List.of(), false), DRUM), Optional.of(1L), "1500"));
    }

    /**
     * One 1200 x 800 x 500 mm crate: exactly the bay's floor, so a second one must stack. A null
     * group leaves the crate unclassified; an empty list accepts anything on top.
     */
    private static Map<String, Object> crate(String id, String group, List<String> accepts, boolean onFloor) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", id);
        item.put("quantity", 1L);
        item.put("weight", "200 kg");
        item.put("dimensions", Map.of("length", "1200", "width", "800", "height", "500"));
        if (group != null) {
            item.put("stacking_group", group);
        }
        if (!accepts.isEmpty()) {
            item.put("accepts_stacking_groups", accepts);
        }
        if (onFloor) {
            item.put("must_be_on_floor", true);
        }
        return item;
    }

    private static Map<String, Object> request(List<Map<String, Object>> items) {
        return request(items, Optional.of(1L), "1000");
    }

    /** An empty {@code bays} offers as many bays as the load needs. */
    private static Map<String, Object> request(List<Map<String, Object>> items, Optional<Long> bays, String height) {
        Map<String, Object> bay = new LinkedHashMap<>();
        bay.put("id", "bay");
        bay.put("max_payload", "2000 kg");
        bay.put("inner_dimensions", Map.of("length", "1200", "width", "800", "height", height));
        bays.ifPresent(quantity -> bay.put("quantity", quantity));
        return Map.of("units", Map.of("length", "mm"), "configuration", CONFIGURATION,
                "items", items, "containers", List.of(bay));
    }

    /** Print each bay's stack from the floor up, then what was left behind and why. */
    private static Map<String, Object> show(String label, Map<String, Object> request) {
        Map<String, Object> result = RequestPacker.pack(request);
        List<?> bays = (List<?>) result.get("containers");
        System.out.printf("%s: %d bay(s)\n", label, bays.size());
        for (int number = 0; number < bays.size(); number++) {
            List<?> placements = (List<?>) ((Map<?, ?>) bays.get(number)).get("placements");
            String stack = placements.stream().map(placement -> (Map<?, ?>) placement)
                    .sorted(Comparator.comparingLong(StackingGroups::height))
                    .map(placement -> String.valueOf(placement.get("item_type")))
                    .collect(Collectors.joining(", "));
            System.out.printf("    bay %d, floor up: %s\n", number + 1, stack);
        }
        for (Object raw : (List<?>) result.get("unpacked_items")) {
            Map<?, ?> unpacked = (Map<?, ?>) raw;
            System.out.printf("    left behind: %s (%s)\n", unpacked.get("item_id"), unpacked.get("reason"));
        }
        return result;
    }

    /** A placement's height above the floor, in exact ticks. */
    private static long height(Map<?, ?> placement) {
        return ((Number) ((Map<?, ?>) ((Map<?, ?>) placement.get("position")).get("z")).get("ticks")).longValue();
    }
}
