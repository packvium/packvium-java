import com.packvium.serialization.InvalidRequestException;
import com.packvium.serialization.JsonReader;
import com.packvium.serialization.JsonWriter;
import com.packvium.serialization.RequestPacker;
import com.packvium.validation.ResultIssue;
import com.packvium.validation.ResultValidator;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static com.packvium.commerce.Commerce.evaluatePolicy;
import static com.packvium.commerce.Commerce.quote;

/**
 * From a paid order to labelled parcels: eligibility, packing, a second opinion, a price.
 *
 * <p>Run it:
 *
 * <pre>
 *     java -cp target/packvium-1.11.0.jar examples/Fulfilment.java
 * </pre>
 *
 * <p>Checkout.java maps a cart onto a request and reads the parcels back. A warehouse needs more
 * around that call, and this example wires the pieces in the order a fulfilment job runs them:
 *
 * <ol>
 *   <li>{@code evaluatePolicy} decides which carrier service the order may use at all.
 *   <li>{@code RequestPacker.pack} packs it, under the rules the goods come with.
 *   <li>{@code ResultValidator.validate} checks the plan against the request with code that shares
 *       nothing with the solver, so a parcel is never labelled on the solver's word alone.
 *   <li>{@code quote} prices every parcel from the tariff version you pinned.
 * </ol>
 *
 * <p>Two kinds of trouble are kept apart on purpose. A request that is wrong (a quantity of zero
 * from a bad import) throws {@code InvalidRequestException}, and the job puts the order on hold.
 * An item that fits no carton is not an error: the rest of the order ships and the item is handed
 * to freight.
 */
public final class Fulfilment {
    // Results carry exact integers: 16 000 length ticks to the millimetre, 8 000 000 weight ticks
    // to the gram. A carrier bills whole millimetres and grams, rounded up.
    private static final long TICKS_PER_MM = 16_000;
    private static final long TICKS_PER_GRAM = 8_000_000;

    // What you publish: one tariff per carrier service, and the rules that say what may ship how.
    // You would load this from your own storage; a version's number is its position in the list,
    // so `tariff_version: 1` below always means the same prices.
    private static final String COMMERCE = """
            {
              "tariffs": [
                {
                  "carrier_id": "postway", "service_id": "air",
                  "versions": [{
                    "effective_at": 0,
                    "dimensional_weight_divisor": 5000,
                    "cost_per_dimensional_kg_minor": {"domestic": 520, "eu": 890},
                    "minimum_charge_minor": 950,
                    "fuel_surcharge_permille": 140,
                    "accessorials": []
                  }]
                },
                {
                  "carrier_id": "postway", "service_id": "ground",
                  "versions": [{
                    "effective_at": 0,
                    "dimensional_weight_divisor": 6000,
                    "cost_per_dimensional_kg_minor": {"domestic": 210, "eu": 380},
                    "minimum_charge_minor": 590,
                    "fuel_surcharge_permille": 90,
                    "accessorials": []
                  }]
                }
              ],
              "policy_rules": [
                {
                  "rule_id": "lithium-stays-on-the-ground",
                  "versions": [{
                    "scope": "service", "action": "reject", "priority": 10, "effective_at": 0,
                    "reason": "lithium batteries do not fly with this carrier",
                    "predicates": [
                      {"scope": "service", "field": "service", "operator": "equals", "value": "air"},
                      {"scope": "service", "field": "battery", "operator": "equals", "value": "lithium"}
                    ]
                  }]
                }
              ],
              "catalogs": []
            }
            """;

    // Each product's size in millimetres, weight in grams, and only the rules it actually has.
    private static final Map<String, Map<String, Object>> PRODUCTS = Map.of(
            "laptop", Map.of("mm", List.of(360, 250, 30), "g", 2100, "battery", "lithium"),
            "monitor", Map.of("mm", List.of(680, 430, 140), "g", 5400, "keep_upright", true, "stackable", false),
            "bleach", Map.of("mm", List.of(90, 90, 280), "g", 1100, "keep_upright", true,
                    "tags", List.of("chemical"), "incompatible_tags", List.of("food")),
            "coffee", Map.of("mm", List.of(120, 80, 220), "g", 1000, "tags", List.of("food")),
            "desk", Map.of("mm", List.of(1600, 800, 60), "g", 28000));

    /** One carton: its size in millimetres, tare in grams, payload in kilograms and cost. */
    private record Box(String id, List<Integer> mm, long tareG, long maxKg, long costMinor) {
    }

    private static final List<Box> BOXES = List.of(
            new Box("S", List.of(300, 200, 300), 180, 8, 50),
            new Box("M", List.of(400, 300, 300), 260, 15, 85),
            new Box("L", List.of(700, 450, 450), 520, 25, 160));

    /** A paid order: where it goes, the service the customer chose, and its lines in order. */
    private record Order(String id, String zone, String service, Map<String, Long> lines) {
    }

    /** The service an order may use, and why it was moved there, empty when it was not. */
    private record Service(String name, String why) {
    }

    private static final Map<String, Object> DOCUMENT = jsonObject(COMMERCE);

    public static void main(String[] arguments) {
        fulfil(new Order("A-1001", "domestic", "air", lines("coffee", 6L, "bleach", 2L)));
        fulfil(new Order("A-1002", "eu", "air", lines("laptop", 1L, "monitor", 1L, "desk", 1L)));
        fulfil(new Order("A-1003", "domestic", "ground", lines("coffee", 0L)));
        fulfil(new Order("A-1004", "overseas", "ground", lines("coffee", 1L)));
    }

    /** The service the customer chose, or ground when a rule forbids it, and why. */
    private static Service allowedService(Order order) {
        for (String sku : order.lines().keySet()) {
            Map<?, ?> decision = (Map<?, ?>) evaluatePolicy(DOCUMENT, Map.of(
                    "scope", "service",
                    "context", Map.of("service", order.service(),
                            "battery", PRODUCTS.get(sku).getOrDefault("battery", "none")),
                    "as_of", 0L)).get("decision");
            if (!Boolean.TRUE.equals(decision.get("allowed"))) {
                return new Service("ground", sku + ": " + ((Map<?, ?>) decision.get("citation")).get("reason"));
            }
        }
        return new Service(order.service(), "");
    }

    private static Map<String, Object> packingRequest(Order order) {
        List<Object> items = new ArrayList<>();
        order.lines().forEach((sku, quantity) -> {
            Map<String, Object> product = PRODUCTS.get(sku);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", sku);
            item.put("quantity", quantity);
            item.put("weight", product.get("g") + " g");
            item.put("dimensions", measures(product.get("mm")));
            // Only the rules a product actually has are sent; an absent field means "no rule".
            for (String rule : List.of("keep_upright", "stackable", "tags", "incompatible_tags")) {
                if (product.containsKey(rule)) {
                    item.put(rule, product.get(rule));
                }
            }
            items.add(item);
        });
        List<Object> containers = new ArrayList<>();
        for (Box box : BOXES) {
            containers.add(Map.of("id", box.id(), "inner_dimensions", measures(box.mm()),
                    "cost_minor", box.costMinor(), "tare_weight", box.tareG() + " g",
                    "max_payload", box.maxKg() + " kg"));
        }
        return Map.of(
                "units", Map.of("length", "mm"),
                "configuration", Map.of(
                        "objective", "lowest_cost",
                        // Nothing may hang in the air: three quarters of every base must rest on something.
                        "minimum_support_ratio", 0.75,
                        "effort_budget", Map.of("max_candidates_evaluated", 200_000L),
                        "time_limit_ms", 60_000L),
                "items", items,
                "containers", containers);
    }

    /**
     * One parcel through the pinned tariff. Whole grams and millimetres, rounded up.
     *
     * <p>The answer is either a quote or a rejection with a code: a zone the tariff does not price
     * is never a zero.
     */
    private static Map<String, Object> price(Map<?, ?> container, String service, String zone) {
        long grams = roundedUp(ticks(container.get("gross_weight")), TICKS_PER_GRAM);
        long volume = 1;
        Map<?, ?> outer = (Map<?, ?>) container.get("outer_dimensions");
        for (String edge : List.of("length", "width", "height")) {
            volume *= roundedUp(ticks(outer.get(edge)), TICKS_PER_MM);
        }
        return quote(DOCUMENT, Map.of(
                "carrier_id", "postway", "service_id", service, "tariff_version", 1L,
                "zone", zone, "actual_weight_g", grams, "volume_mm3", volume));
    }

    private static void fulfil(Order order) {
        System.out.print("\norder " + order.id() + " to zone " + order.zone() + ", customer chose "
                + order.service() + "\n");
        Service service = allowedService(order);
        if (!service.why().isEmpty()) {
            System.out.print("  moved to " + service.name() + ": " + service.why() + "\n");
        }

        Map<String, Object> request = packingRequest(order);
        Map<String, Object> result;
        try {
            result = RequestPacker.pack(request);
        } catch (InvalidRequestException error) {
            // `field` is a JSON Pointer into the request, `reason` one of a closed set.
            System.out.print("  on hold: " + error.reason() + " at " + error.field() + " (" + error.detail() + ")\n");
            return;
        }

        // The check reads both documents as JSON text, the form a job stores and hands on.
        List<ResultIssue> issues = ResultValidator.validate(JsonWriter.write(request), JsonWriter.write(result));
        if (!issues.isEmpty()) {
            List<String> listed = issues.stream().map(issue -> issue.code() + ": " + issue.detail()).toList();
            System.out.print("  on hold: the plan failed its check: " + String.join("; ", listed) + "\n");
            return;
        }
        List<?> containers = (List<?>) result.get("containers");
        System.out.print("  plan checked: " + containers.size() + " parcel(s), no issues\n");

        List<Map<String, Object>> answers = new ArrayList<>();
        for (Object container : containers) {
            answers.add(price((Map<?, ?>) container, service.name(), order.zone()));
        }
        for (Map<String, Object> answer : answers) {
            if (!"ok".equals(answer.get("status"))) {
                System.out.print("  on hold: no " + service.name() + " price for zone " + order.zone() + " ("
                        + ((Map<?, ?>) answer.get("error")).get("code") + ")\n");
                return;
            }
        }

        long total = 0;
        for (int index = 0; index < containers.size(); index++) {
            Map<?, ?> container = (Map<?, ?>) containers.get(index);
            Map<String, Integer> contents = new TreeMap<>();
            for (Object placement : (List<?>) container.get("placements")) {
                contents.merge((String) ((Map<?, ?>) placement).get("item_type"), 1, Integer::sum);
            }
            Map<?, ?> quoted = (Map<?, ?>) answers.get(index).get("quote");
            total += (Long) quoted.get("total_minor");
            List<String> listing = new ArrayList<>();
            contents.forEach((sku, count) -> listing.add(count + " x " + sku));
            System.out.print(String.format("  %-4s %s\n", container.get("id"), String.join(", ", listing)));
            System.out.print("       " + quoted.get("actual_weight_g") + " g on the scale, billed as "
                    + quoted.get("billed_weight_g") + " g, " + quoted.get("total_minor") + " minor units\n");
        }
        System.out.print("  shipping by " + service.name() + ": " + total + " minor units\n");

        for (Object entry : (List<?>) result.get("unpacked_items")) {
            Map<?, ?> unpacked = (Map<?, ?>) entry;
            System.out.print("  " + unpacked.get("item_id") + " goes to freight: " + unpacked.get("reason") + "\n");
        }
    }

    /** Whole units, rounded up: the ticks past the last whole unit still bill one more. */
    private static long roundedUp(long ticks, long perUnit) {
        return -Math.floorDiv(-ticks, perUnit);
    }

    private static long ticks(Object measure) {
        return ((Number) ((Map<?, ?>) measure).get("ticks")).longValue();
    }

    private static Map<String, Object> measures(Object edges) {
        List<?> sides = (List<?>) edges;
        return Map.of("length", String.valueOf(sides.get(0)), "width", String.valueOf(sides.get(1)),
                "height", String.valueOf(sides.get(2)));
    }

    /** An order's lines in the order they were entered, as alternating SKUs and quantities. */
    private static Map<String, Long> lines(Object... skusAndQuantities) {
        Map<String, Long> lines = new LinkedHashMap<>();
        for (int index = 0; index < skusAndQuantities.length; index += 2) {
            lines.put((String) skusAndQuantities[index], (Long) skusAndQuantities[index + 1]);
        }
        return lines;
    }

    /** The document as the commerce functions take it: a JSON object keyed by member name. */
    private static Map<String, Object> jsonObject(String json) {
        Map<String, Object> members = new LinkedHashMap<>();
        ((Map<?, ?>) JsonReader.parse(json)).forEach((name, value) -> members.put(name.toString(), value));
        return members;
    }
}
