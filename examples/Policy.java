import com.packvium.serialization.JsonReader;
import com.packvium.serialization.RequestPacker;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Policy rules: eligibility that carries a name, a version and a site.
 *
 * <p>Run it:
 *
 * <pre>
 *     java -cp target/packvium-1.13.0.jar examples/Policy.java
 * </pre>
 *
 * <p>Tags already say "these two never share a box" ({@code incompatible_tags}) and "this item
 * needs that kind of box" ({@code eligible_container_tags}). A compliance team needs more than the
 * rule. It needs to know which rule refused an item, which version of it, and that a rule written
 * for one warehouse does not fire in another.
 *
 * <p>The request's {@code policy} carries that. Each rule has an {@code id}, a {@code version}, an
 * {@code effective_at} and a {@code priority}, and names exactly one form. This example uses two:
 *
 * <ul>
 *   <li>{@code separate_tags}: no container may hold both tags.
 *   <li>{@code require_container_tag}: an item with {@code item_tag} may only enter a container
 *       with {@code container_tag}.
 * </ul>
 *
 * <p>A rule may be scoped with {@code applies_to}, here to one {@code facility}. The request says
 * which facility it ships from in {@code policy.shipment}.
 *
 * <p>This is not the commerce {@code evaluatePolicy} that Fulfilment.java uses. That one answers a
 * question about a shipment (may this order fly?) before any packing. This one is part of the
 * packing request and constrains every placement.
 */
public final class Policy {
    // Counted work decides where the search stops, so a busy host cannot change the answer. The
    // wall clock is only a safety fuse against a genuine hang. `lowest_cost` makes the cheap
    // carton the natural choice, so any move into the dearer box is the policy's doing.
    private static final Object CONFIGURATION = JsonReader.parse("""
            {"objective": "lowest_cost", "time_limit_ms": 60000, "effort_budget": {"max_restarts": 8}}""");

    private static final Object ITEMS = JsonReader.parse("""
            [
              {"id": "power-bank", "quantity": 1, "weight": "400 g", "tags": ["lithium"],
               "dimensions": {"length": "150", "width": "80", "height": "30"}},
              {"id": "bleach", "quantity": 1, "weight": "1100 g", "tags": ["chemical"],
               "dimensions": {"length": "90", "width": "90", "height": "250"}},
              {"id": "coffee", "quantity": 2, "weight": "1 kg", "tags": ["food"],
               "dimensions": {"length": "120", "width": "80", "height": "220"}}
            ]""");

    private static final String CARTON = """
            {"id": "carton", "cost_minor": 80, "max_payload": "15 kg",
             "inner_dimensions": {"length": "400", "width": "300", "height": "300"}}""";
    private static final String DG_BOX = """
            {"id": "dg-box", "cost_minor": 450, "max_payload": "10 kg", "tags": ["dangerous_goods"],
             "inner_dimensions": {"length": "300", "width": "200", "height": "200"}}""";

    // Only the Hamburg site's carrier insists on a rated box for lithium cells.
    private static final Object RULES = JsonReader.parse("""
            [
              {"id": "chemicals-apart-from-food", "version": 1, "effective_at": 0, "priority": 10,
               "separate_tags": {"tag": "chemical", "from_tag": "food"}},
              {"id": "lithium-in-dg-box", "version": 1, "effective_at": 0, "priority": 20,
               "applies_to": {"facility": "hamburg"},
               "require_container_tag": {"item_tag": "lithium", "container_tag": "dangerous_goods"}}
            ]""");

    private static final Map<String, Object> HAMBURG = Map.of("facility", "hamburg");
    private static final Map<String, Object> MUNICH = Map.of("facility", "munich");

    public static void main(String[] arguments) {
        List<Object> bothBoxes = List.of(JsonReader.parse(CARTON), JsonReader.parse(DG_BOX));

        System.out.print("one order, packed four ways\n");
        show("  no rules at all", pack(null, bothBoxes, List.of()));
        show("  from hamburg", pack(HAMBURG, bothBoxes, RULES));
        show("  from munich", pack(MUNICH, bothBoxes, RULES));
        show("  facility not stated", pack(null, bothBoxes, RULES));

        // Without rules everything shares one carton. `separate_tags` applies everywhere, so the
        // bleach always gets a carton of its own. `require_container_tag` applies only in
        // Hamburg, where the power bank moves into the dearer rated box.
        //
        // A facility nobody stated is not a wildcard. A rule that names a facility never takes
        // part in a shipment that does not declare one, so a missing fact cannot quietly switch a
        // site's rule on everywhere.

        // When no offered container can ever satisfy a rule, the refusal is proven from the
        // request alone and cites the rule as `id@version`. Hamburg without its rated box:
        System.out.print("\nhamburg, no dangerous-goods box in stock\n");
        show("  carton only", pack(HAMBURG, List.of(JsonReader.parse(CARTON)), RULES));

        // A segregation rule never proves an item unplaceable: whether the bleach fits depends on
        // what else was packed. With one carton left in stock the bleach is left behind, and its
        // reason is the stock that ran out, inferred rather than proven. Only a rule no offered
        // container can ever satisfy is cited on the item itself.
        System.out.print("\none carton left in stock\n");
        @SuppressWarnings("unchecked") // a JSON object literal parses to an object
        Map<String, Object> lastCarton = new LinkedHashMap<>((Map<String, Object>) JsonReader.parse(CARTON));
        lastCarton.put("quantity", 1L);
        show("  from munich", pack(MUNICH, List.of(lastCarton), RULES));
    }

    /** One request for the order; a null shipment states no facility at all. */
    private static Map<String, Object> pack(Map<String, Object> shipment, List<Object> containers, Object rules) {
        // `as_of` is request data, never the host clock: reading a clock would let one request
        // pack differently on different days.
        Map<String, Object> policy = new LinkedHashMap<>();
        policy.put("as_of", 0L);
        policy.put("rules", rules);
        if (shipment != null) {
            policy.put("shipment", shipment);
        }
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("units", Map.of("length", "mm"));
        request.put("configuration", CONFIGURATION);
        request.put("items", ITEMS);
        request.put("containers", containers);
        request.put("policy", policy);
        return RequestPacker.pack(request);
    }

    private static void show(String label, Map<String, Object> result) {
        System.out.printf("%s: cost %s\n", label, ((List<?>) result.get("score")).get(1));
        for (Object raw : (List<?>) result.get("containers")) {
            Map<?, ?> container = (Map<?, ?>) raw;
            String contents = ((List<?>) container.get("placements")).stream()
                    .map(placement -> String.valueOf(((Map<?, ?>) placement).get("item_type")))
                    .sorted().collect(Collectors.joining(", "));
            System.out.printf("    %-7s %s\n", container.get("container_type"), contents);
        }
        for (Object raw : (List<?>) result.get("unpacked_items")) {
            Map<?, ?> unpacked = (Map<?, ?>) raw;
            System.out.printf("    left behind: %s (%s, %s)\n", unpacked.get("item_id"), unpacked.get("reason"),
                    ((Map<?, ?>) unpacked.get("proof")).get("level"));
            for (Object detail : (List<?>) unpacked.get("details")) {
                System.out.printf("      %s\n", detail);
            }
        }
    }
}
