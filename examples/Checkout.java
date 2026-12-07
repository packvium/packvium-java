import com.packvium.serialization.RequestPacker;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * A shop's checkout: turn a cart into parcels.
 *
 * <p>Run it:
 *
 * <pre>
 *     java -cp target/packvium-1.11.0.jar examples/Checkout.java
 * </pre>
 *
 * <p>This is the shape most projects start from. You already have product rows and cart lines in
 * your own format; the library wants a request. So there are two small methods between them:
 * {@code toRequest} maps your records onto the request, and {@code parcels} reads the result back
 * into something your checkout page can render. Everything Packvium-specific lives in those two
 * methods, and the rest of the shop never sees a tick or a placement.
 *
 * <p>The request is a plain map, the same JSON every Packvium engine reads, so the mapping below
 * works unchanged if you later move the solve to another language or a queue worker.
 */
public final class Checkout {
    /** One row of your product table. Sizes in centimetres and weights in grams, as a shop usually has them. */
    private record Product(long[] sizeCm, long weightG, boolean thisSideUp) {
    }

    /** One carton on your packing bench, with what it costs you in cents. */
    private record Box(String id, long[] innerCm, long maxKg, long costCents) {
    }

    /** One parcel to ship: its carton, how many of each SKU, and its weight as the result renders it. */
    private record Parcel(String box, Map<String, Integer> contents, String weight) {
    }

    private static final Map<String, Product> PRODUCTS = Map.of(
            "kettle", new Product(new long[] {24, 22, 26}, 1300, true),
            "mug", new Product(new long[] {12, 9, 10}, 350, false),
            "cookbook", new Product(new long[] {28, 22, 3}, 900, false),
            "floor-lamp", new Product(new long[] {150, 30, 30}, 4200, false));

    private static final List<Box> BOXES = List.of(
            new Box("small", new long[] {30, 25, 15}, 5, 45),
            new Box("medium", new long[] {40, 30, 30}, 12, 80),
            new Box("large", new long[] {60, 40, 40}, 20, 140));

    public static void main(String[] arguments) {
        show("a small order", cart("mug", 2, "cookbook", 1));
        show("a bigger order", cart("kettle", 4, "mug", 6, "cookbook", 4));
        show("an order with something oversized", cart("floor-lamp", 1, "mug", 4));
    }

    /** Your cart ({@code sku -> quantity}) as a Packvium request. */
    private static Map<String, Object> toRequest(Map<String, Long> cart) {
        List<Object> items = new ArrayList<>();
        cart.forEach((sku, quantity) -> {
            Product product = PRODUCTS.get(sku);
            items.add(Map.of(
                    "id", sku,
                    "quantity", quantity,
                    "weight", product.weightG() + " g",
                    "keep_upright", product.thisSideUp(),
                    "dimensions", measures(product.sizeCm())));
        });
        List<Object> containers = new ArrayList<>();
        for (Box box : BOXES) {
            containers.add(Map.of(
                    "id", box.id(),
                    "max_payload", box.maxKg() + " kg",
                    "cost_minor", box.costCents(),
                    "inner_dimensions", measures(box.innerCm())));
        }
        return Map.of(
                "units", Map.of("length", "cm"),
                "configuration", Map.of(
                        // Pay as little as possible for cartons, after packing everything that fits.
                        "objective", "lowest_cost",
                        // Counted work decides where the search stops, so the same cart always gets
                        // the same parcels. The time limit is a fuse against a hang, not a search limit.
                        "effort_budget", Map.of("max_candidates_evaluated", 200_000L),
                        "time_limit_ms", 60_000L),
                "items", items,
                "containers", containers);
    }

    /** The parcels to ship, and the SKUs that fit no carton you stock. */
    private static Map.Entry<List<Parcel>, TreeSet<String>> parcels(Map<String, Long> cart) {
        Map<String, Object> result = RequestPacker.pack(toRequest(cart));
        List<Parcel> shipped = new ArrayList<>();
        for (Object entry : (List<?>) result.get("containers")) {
            Map<?, ?> container = (Map<?, ?>) entry;
            Map<String, Integer> contents = new TreeMap<>();
            for (Object placement : (List<?>) container.get("placements")) {
                contents.merge((String) ((Map<?, ?>) placement).get("item_type"), 1, Integer::sum);
            }
            // `value` is the exact weight rendered in `unit`; here that is whole grams.
            Map<?, ?> gross = (Map<?, ?>) container.get("gross_weight");
            shipped.add(new Parcel((String) container.get("container_type"), contents,
                    gross.get("value") + " " + gross.get("unit")));
        }
        // An item that fits nowhere is not an error. It comes back with a reason, and the rest
        // of the cart is still packed.
        TreeSet<String> leftOut = new TreeSet<>();
        for (Object entry : (List<?>) result.get("unpacked_items")) {
            leftOut.add((String) ((Map<?, ?>) entry).get("item_type"));
        }
        return Map.entry(shipped, leftOut);
    }

    private static void show(String title, Map<String, Long> cart) {
        Map.Entry<List<Parcel>, TreeSet<String>> answer = parcels(cart);
        System.out.print("\n" + title + "\n");
        long boxCost = 0;
        int number = 0;
        for (Parcel parcel : answer.getKey()) {
            List<String> contents = new ArrayList<>();
            parcel.contents().forEach((sku, count) -> contents.add(count + " x " + sku));
            System.out.print(String.format("  parcel %d: %-6s %7s  %s\n", ++number, parcel.box(), parcel.weight(),
                    String.join(", ", contents)));
            boxCost += BOXES.stream().filter(box -> box.id().equals(parcel.box())).mapToLong(Box::costCents).sum();
        }
        System.out.print("  cartons cost " + boxCost + " cents\n");
        for (String sku : answer.getValue()) {
            System.out.print("  " + sku + " fits none of our cartons: ship it in its own packaging\n");
        }
    }

    /** A cart in the order its lines were added, as alternating SKUs and quantities. */
    private static Map<String, Long> cart(Object... lines) {
        Map<String, Long> cart = new LinkedHashMap<>();
        for (int index = 0; index < lines.length; index += 2) {
            cart.put((String) lines[index], ((Integer) lines[index + 1]).longValue());
        }
        return cart;
    }

    private static Map<String, Object> measures(long[] edges) {
        return Map.of("length", String.valueOf(edges[0]), "width", String.valueOf(edges[1]),
                "height", String.valueOf(edges[2]));
    }
}
