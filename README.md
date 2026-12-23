# Packvium for Java

Deterministic 3D cartonization and container packing in Java, with exact integer geometry
and no runtime dependencies.

Packvium decides which boxes, cartons, pallets or trailers a set of items goes into, and
where each item sits inside them. You describe the items (size, weight, how they may be
turned, what may sit on them) and the containers (inner size, payload, cost), and it
returns placements, the items it could not place and why, and a score you can compare.
Around that core sit the pieces a warehouse or shipping system needs: shipping quotes and
eligibility policy, execution plans an operator can follow, a portable work-order document
with CSV and printable exports, operator locks, and tools to
prove that a change to your carton set is an improvement before you publish it.

This is the Java port of Packvium. It reads the same JSON requests as every Packvium engine.
Python, PHP, Java, .NET and Go return identical results at the same version; Rust and
JavaScript return a valid answer at or above the objective floor. The reference engine is the
Python package `packvium`; "the Python engine" in this README and in the API documentation means
that package.

> **Version 1.14.1.** This release corresponds to Packvium 1.14.1 in the other languages.
> Field names, status codes and the objective vector stay the same for all of 1.x. A release
> can still change what an answer reports -- 1.13.0 refuses a fractional number in a commerce
> policy value or request context, and an execution plan whose ticks or scores are not exact
> integers -- so read the [changelog](CHANGELOG.md) before you upgrade.

## Contents

- [Install](#install)
- [Quick start](#quick-start)
- [Packing with domain objects](#packing-with-domain-objects)
- [The JSON request API](#the-json-request-api)
- [Errors](#errors)
- [Limits on money and measures](#limits-on-money-and-measures)
- [Validating a result](#validating-a-result)
- [The lower bound and the gap](#the-lower-bound-and-the-gap)
- [Constraints and objectives](#constraints-and-objectives)
- [Boxes cut to measure, flat bags and stacking groups](#boxes-cut-to-measure-flat-bags-and-stacking-groups)
- [Pallets with an overhanging load](#pallets-with-an-overhanging-load)
- [Nested packing](#nested-packing)
- [Placement ids](#placement-ids)
- [Weight rebalancing](#weight-rebalancing)
- [Solver profiles](#solver-profiles)
- [Commerce: quotes, policy and catalogs](#commerce-quotes-policy-and-catalogs)
- [Execution plans](#execution-plans)
- [Operational artifacts](#operational-artifacts)
- [Fixed placements and plan revisions](#fixed-placements-and-plan-revisions)
- [Operator locks](#operator-locks)
- [Scenario comparison, recommendations and holdout replay](#scenario-comparison-recommendations-and-holdout-replay)
- [Examples](#examples)
- [Command line](#command-line)
- [Compatibility](#compatibility)
- [Determinism](#determinism)
- [Differences from the other engines](#differences-from-the-other-engines)
- [Versioning](#versioning)
- [The Packvium family](#the-packvium-family)

## Install

Maven:

```xml
<dependency>
    <groupId>com.packvium</groupId>
    <artifactId>packvium</artifactId>
    <version>1.14.1</version>
</dependency>
```

Gradle (Kotlin DSL):

```kotlin
implementation("com.packvium:packvium:1.14.1")
```

Gradle (Groovy DSL):

```groovy
implementation 'com.packvium:packvium:1.14.1'
```

The jar has no dependencies of its own.

## Quick start

```java
import com.packvium.Packer;
import com.packvium.config.PackingConfig;
import com.packvium.domain.Container;
import com.packvium.domain.Dimensions;
import com.packvium.domain.Item;
import com.packvium.domain.PackedContainer;
import com.packvium.domain.Placement;
import com.packvium.result.PackingResult;
import java.util.List;

PackingResult result = new Packer(PackingConfig.balanced()).pack(
        List.of(Item.builder("book", Dimensions.mm("210", "140", "30")).quantity(4).build()),
        List.of(Container.builder("box", Dimensions.mm("400", "300", "250")).build()));

System.out.println(result.status().wireName());   // feasible
for (PackedContainer container : result.containers()) {
    for (Placement placement : container.placements()) {
        // book#1 Point[x=0, y=0, z=0] HWL -- coordinates are exact ticks (1/16000 mm)
        System.out.println(placement.instance().id() + " " + placement.position() + " " + placement.rotation());
    }
}
```

## Packing with domain objects

Items and containers are immutable records built with a builder. Lengths and weights are
parsed from strings, so `"12 3/8"` inches or `"450 g"` are stored exactly, without
rounding to millimetres:

```java
import com.packvium.Packer;
import com.packvium.config.PackingConfig;
import com.packvium.domain.Container;
import com.packvium.domain.Dimensions;
import com.packvium.domain.Item;
import com.packvium.domain.UnpackedItem;
import com.packvium.explain.Explain;
import com.packvium.result.PackingResult;
import com.packvium.unit.Weight;
import java.util.List;

List<Item> items = List.of(
        Item.builder("book", Dimensions.mm("210", "140", "30"))
                .weight(Weight.parse("450 g")).quantity(4).build(),
        Item.builder("mug", Dimensions.inches("4", "4", "5"))
                .weight(Weight.parse("12 oz")).quantity(2).keepUpright(true).build());
List<Container> containers = List.of(
        Container.builder("box-m", Dimensions.mm("400", "300", "250"))
                .maxPayload(Weight.parse("20 kg")).costMinor(180).build(),
        Container.builder("box-l", Dimensions.mm("500", "400", "350"))
                .maxPayload(Weight.parse("30 kg")).costMinor(250).build());

// The argument is a time limit in milliseconds. Treat it as a safety fuse, not a target.
PackingResult result = new Packer(PackingConfig.balanced(60_000)).pack(items, containers);

System.out.println(result.packedItemCount() + " packed, score " + result.score());
for (UnpackedItem unpacked : result.unpacked()) {
    // Every item left behind carries a reason code; Explain turns it into a sentence.
    System.out.println(unpacked.instance().item().id() + ": " + Explain.unpackedItem(unpacked));
}
```

A value the request format refuses is refused here as it is in a JSON request: `pack` throws
`InvalidRequestException` with the same reason and the same JSON Pointer, so a quantity past
2^53 - 1 is `above_maximum` at `/items/0/quantity`. A builder that refuses a value on its own,
before the object is part of a request, throws `ObjectRefusal`, an `InvalidRequestException`
with the reason and an empty field: `Item.builder(...).quantity(0).build()` is `below_minimum`.

Every engine admits the same range, and refuses past it at the value's pointer:

- A length is at most 2^53 - 1 ticks, and a box encloses at most 10^30 cubic ticks; past either
  is `above_maximum`. A length written as a JSON number past 2^53 - 1 is past the ceiling in
  every unit.
- A weight is at most 2^63 - 1 ticks (`above_maximum`), and so is every item's weight times its
  quantity plus the heaviest tare, refused at `/items`. A weight past 2^53 - 1 is written as a
  string, because JavaScript rounds a JSON number that large before anyone reads it.
- A side that reads as zero ticks is `invalid_value` / `must be positive`; a made-to-measure
  `minimum` and `increment` state their own rule for zero.
- An obstacle box, and each of its `additional_boxes`, lies inside the container's
  `inner_dimensions`, or is `invalid_value` / `lies outside inner_dimensions` at that box. An
  absent or null `origin`, or coordinate, is 0.

Every result has passed an independent validator that rechecks the placements against
every rule. `result.score()` is a vector of exact integers compared lexicographically,
lower is better; its first entry is the number of items left unplaced, except under
`maximum_volume`, where it is the share of the requested volume left behind.

## The JSON request API

The request and result formats are the ones every Packvium engine uses, so a request
written for Python or PHP works here unchanged. `JsonReader` and `JsonWriter` are the
port's own dependency-free JSON codec:

```java
import com.packvium.serialization.JsonReader;
import com.packvium.serialization.JsonWriter;
import com.packvium.serialization.RequestPacker;
import java.util.Map;

Object request = JsonReader.parse("""
        {"configuration": {"solver_profile": "balanced", "time_limit_ms": 60000},
         "items": [{"id": "box", "quantity": 8,
                    "dimensions": {"length": "50", "width": "50", "height": "50"}}],
         "containers": [{"id": "carton",
                         "inner_dimensions": {"length": "100", "width": "100", "height": "100"}}]}
        """);
Map<String, Object> result = RequestPacker.pack(request);
System.out.println(result.get("status"));         // optimal -- eight cubes fill the carton exactly
System.out.println(JsonWriter.write(result));      // the full result document
```

A request that breaks one of the rules below is refused before anything is solved;
[Errors](#errors) shows what you catch and how to read it.

Every schema minimum is enforced, and so is the physics: no length or weight is negative.
`configuration` and its `effort_budget` are closed objects, as the schema declares them: a
misspelt key such as `profile` for `solver_profile` or `top_k` for `alternatives` is refused
with reason `not_allowed` and the key's own pointer, rather than leaving the request to run on
defaults, and so is `parallel`, which no request may set. An unknown `objective` or access
direction is `not_allowed` at its pointer too, as is any other value outside a closed list: a
rotation code, a `shape_type`, a `ground_contact_rule`, a `solvers` entry, and an output or
dimensional-weight unit (the output units are `mm`, `cm`, `m`, `in`, `ft` and `mg`, `g`, `kg`,
`oz`, `lb`). A `nesting_height` not below the item's own height is `invalid_value` at its
pointer. A fractional float or a boolean is never a measure, bare or as an object's `value`:
send `"160.5"` as a string. A boolean field (`keep_upright`, `stackable`, `must_be_on_floor`,
`configuration.require_placement_coordinates`) takes only `true`, `false` or `null`: `"no"`, `0`
or `1` is `wrong_type` at its pointer, `must be a boolean`, never read as yes or no. A `null`
`units.length`, `output.length_unit` or `output.weight_unit` means its default; `units` that is
not an object is `wrong_type`, and a `units.length` outside the length units is `invalid_unit`.
`units` takes no key but `length`: a bare weight is always grams, so `{"length": "cm", "weight":
"kg"}` is refused at `/units/weight` with reason `not_allowed` rather than read as grams. Without
an `output` block the result is written in the request's own `units.length`, spelt as its output
code, so `"Inches"` writes `in`.

`currency` is an optional ISO 4217 code, three capital letters, on the request and on each
container's `rate_table`. It is echoed on the result and on every alternative and never scored;
no engine converts between currencies. A rate table may only repeat the request's code: one that
names another is `not_allowed`, and one that names a code when the request states none is
`missing_field` at `/currency`.

```java
import com.packvium.serialization.InvalidRequestException;
import com.packvium.serialization.JsonReader;
import com.packvium.serialization.RequestPacker;

try {
    RequestPacker.pack(JsonReader.parse("""
            {"units": {"length": "cm", "weight": "kg"},
             "items": [{"id": "box", "weight": "2", "dimensions": {"length": "5", "width": "5", "height": "5"}}],
             "containers": [{"id": "carton",
                             "inner_dimensions": {"length": "10", "width": "10", "height": "10"}}]}
            """));
} catch (InvalidRequestException refused) {
    System.out.println(refused.getMessage());      // invalid_request: /units/weight: is not a known field
    System.out.println(refused.reason());          // not_allowed
}
```

```java
import com.packvium.serialization.InvalidRequestException;
import com.packvium.serialization.JsonReader;
import com.packvium.serialization.RequestPacker;

try {
    RequestPacker.pack(JsonReader.parse("""
            {"configuration": {"profile": "quality"},
             "items": [{"id": "box", "dimensions": {"length": "50", "width": "50", "height": "50"}}],
             "containers": [{"id": "carton",
                             "inner_dimensions": {"length": "100", "width": "100", "height": "100"}}]}
            """));
} catch (InvalidRequestException refused) {
    System.out.println(refused.getMessage());      // invalid_request: /configuration/profile: is not a known field
    System.out.println(refused.reason());          // not_allowed
}
```

To get the JSON form of a result you built with domain objects, use
`new ResultEncoder("mm", "g").encode(result)`.

## Errors

A request that no engine may answer throws `InvalidRequestException`
(`com.packvium.serialization`), an `IllegalArgumentException`, before anything is solved. It
names the problem instead of describing it:

```java
import com.packvium.serialization.InvalidRequestException;
import com.packvium.serialization.JsonReader;
import com.packvium.serialization.RequestPacker;

try {
    RequestPacker.pack(JsonReader.parse("""
            {"items": [{"id": "box", "quantity": 0,
                        "dimensions": {"length": "50", "width": "50", "height": "50"}}],
             "containers": [{"id": "carton",
                             "inner_dimensions": {"length": "100", "width": "100", "height": "100"}}]}
            """));
} catch (InvalidRequestException refused) {
    System.out.println(refused.errorCode());       // invalid_request
    System.out.println(refused.reason());          // below_minimum
    System.out.println(refused.field());           // /items/0/quantity -- a JSON Pointer into your request
    System.out.println(refused.getMessage());      // invalid_request: /items/0/quantity: must be at least 1
}
```

`reason()` is one of `missing_field`, `wrong_type`, `below_minimum`, `above_maximum`,
`negative_measure`, `invalid_unit`, `duplicate_id`, `not_allowed` or `invalid_value`.
`field()` is an RFC 6901 JSON Pointer: `~1` stands for `/` and `~0` for `~` inside a key, and
`""` means the request as a whole, whose message is then `invalid_request: <detail>`. A value
the rules do not name but the model cannot be built from is `invalid_value` with field `""`.
The message is the same in every Packvium engine. Branch on `reason()` and `field()`, and show
the message to a person.

`FixedPlacementException` (`com.packvium.validation`) is a subclass, so one `catch` covers both.
Its `errorCode()` is `invalid_fixed_placement` and its message `invalid_fixed_placement:
<detail>`, without the field. The reason is `malformed` (`field()` points at the bad value),
`invalid_value` (a `placement_id` that is not the one the entry's own fields spell, or a
signed orientation on an item that is not a `convex_hull`) or `cannot_hold` (the fixed items
are not a valid packing on their own, and `field()` is `/fixed_placements`).

A request that breaks several rules reports the first one, in a fixed order that does not
depend on how the request was written: an unsupported field, then `units`, `output`,
`currency`, `configuration`, each item, the item ids, each container, the container ids and
the fixed placements. A field or combination this engine does not implement throws
`UnsupportedFeatureException` (`com.packvium.serialization`) before any request error. It is an
`IllegalArgumentException` but not an `InvalidRequestException`, and has no reason or field:
its message starts `unsupported_feature:` and names what is refused. Every field the schema
names is implemented, so only combinations no engine answers reach it, such as a
`pallet_overhang_limit` beside axles (`container.pallet_overhang_limit+axles`) or a
made-to-measure container with obstacles.

An unknown `objective`, access direction or `solvers` entry in a JSON request is refused with
reason `not_allowed` and the JSON Pointer of the bad value. Built in Java, the same mistakes
keep their own `IllegalArgumentException`s: `UnknownObjectiveException` (an objective the
engine does not know, or one the request cannot price) and `UnknownSolverException`. An unknown
direction on `Container.builder(...).accessDirections(...)` is a plain
`IllegalArgumentException` (`unknown movement direction <name>`), where Python raises
`InvalidDirectionError`; this port throws `InvalidDirectionError` only from
`com.packvium.sequence`. `PolicyException` is a policy the engine cannot honour exactly as
written. A builder's own refusal is an `ObjectRefusal`, as
[Packing with domain objects](#packing-with-domain-objects) shows.

The commerce API throws `CommerceInputException` (`com.packvium.commerce`), an
`IllegalArgumentException`, for a tariff document or quote request that is not well formed;
see [Commerce](#commerce-quotes-policy-and-catalogs).
[docs/ERRORS.md](https://github.com/packvium/packvium-python/blob/v1.13.0/docs/ERRORS.md)
lists every reason, the order and how to handle each case.

A request that is valid but does not fit completely is not an error: the result lists what
was left out, and why, in `unpacked_items`. [`examples/Errors.java`](examples/Errors.java)
turns all of these into HTTP answers.

## Limits on money and measures

Every amount of money is held to one ceiling, 2^53 - 1 minor units, the largest integer every
engine and every JSON reader holds exactly. A `rate_table` whose top bracket, fuel surcharge
included, prices above it is `above_maximum` at `/containers/<n>/rate_table`, on the JSON path
and when a `Container` is built with such a `RateTable`. A quote refuses the first amount above
it, in the order the quote reports its amounts, and a plan revision refuses a box cut to measure
whose recorded price passes it.

```java
import com.packvium.serialization.InvalidRequestException;
import com.packvium.serialization.JsonReader;
import com.packvium.serialization.RequestPacker;

try {
    RequestPacker.pack(JsonReader.parse("""
            {"items": [{"id": "cube", "dimensions": {"length": "50", "width": "50", "height": "50"}}],
             "containers": [{"id": "box", "inner_dimensions": {"length": "100", "width": "100", "height": "100"},
                             "rate_table": {"weight_brackets_g": [1000], "prices_minor": [9007199254740000],
                                            "fuel_surcharge_permille": 120}}]}
            """));
} catch (InvalidRequestException refused) {
    System.out.println(refused.getMessage());
    // invalid_request: /containers/0/rate_table: must price its top bracket at most
    // 9007199254740991 minor units with the fuel surcharge
    System.out.println(refused.reason());          // above_maximum
}
```

The ceiling also holds for sums. Take the dearest containers the request can open, as many as
it has items and no more of a type than its `quantity`: their `cost_minor` (or the price of a
box cut to measure) must come to at most 2^53 - 1 in all, and so must the top brackets of their
rate tables. Otherwise the request is `above_maximum` at `/containers`, on the JSON path and the
object path alike.

```java
import com.packvium.serialization.InvalidRequestException;
import com.packvium.serialization.JsonReader;
import com.packvium.serialization.RequestPacker;

try {
    RequestPacker.pack(JsonReader.parse("""
            {"items": [{"id": "cube", "quantity": 2,
                        "dimensions": {"length": "50", "width": "50", "height": "50"}}],
             "containers": [{"id": "box", "cost_minor": 5000000000000000,
                             "inner_dimensions": {"length": "100", "width": "100", "height": "100"}}]}
            """));
} catch (InvalidRequestException refused) {
    System.out.println(refused.getMessage());
    // invalid_request: /containers: must cost at most 9007199254740991 minor units in all
    // across the containers the items can open
}
```

A measure is spelt one way in every engine: an integer, an object of `value` and `unit`, or a
string of ASCII digits with an optional decimal part (`"100.25"`), a fraction (`"5/2"`) or a mixed
number (`"2 1/2"`), optionally followed by a unit code (`"2 1/2 in"`; for a length `mm`, `cm`,
`m`, `in`, `inch`, `inches`, `ft` or `ticks`). Anything else is `wrong_type`, `must be a
measure`: an exponent (`"1e2"`), an underscore (`"1_00"`), a bare `".5"` or `"5."`, hexadecimal
(`"0x64"`), non-ASCII digits, and a unit word the string form does not know
(`"100 millimeters"`). A unit belongs to its kind: a weight takes `mg`, `g`, `kg`, `oz`, `lb`,
`lbs` or `ticks`, and a weight unit on a length, or a length unit on a weight, is `wrong_type`.
Only the six ASCII spaces (space, tab, line feed, vertical tab, form feed and carriage return)
are trimmed from either end of a measure, so one padded with U+00A0 or another non-ASCII space
is `wrong_type`; inside the trimmed text U+00A0 reads as a space, so `"2\u00a01/2 in"` is
2 1/2 inches. A `hull_vertices` list holds at most 32 points; a longer one is `above_maximum`
before any vertex is read.

## Validating a result

`ResultValidator.validate` judges any Packvium result against its request from the two JSON
documents alone, sharing no code with the engine that produced it. It returns every issue it
finds -- the same codes and details, in the same order, that every Packvium package returns for
the same documents -- and an empty list for a sound result:

```java
import com.packvium.serialization.RequestPacker;
import com.packvium.validation.MalformedResult;
import com.packvium.validation.ResultIssue;
import com.packvium.validation.ResultValidator;
import java.util.List;

try {
    List<ResultIssue> issues = ResultValidator.validate(request, RequestPacker.pack(request));
    System.out.println(issues);                           // [] -- the engine's own answer is sound
    // a broken one reads like [collision: box#1 with box#2 in carton#1]
} catch (MalformedResult refused) {
    System.out.println(refused.kind() + ": " + refused.getMessage());
}
```

Stacking is judged as the engines stack. An item's `max_top_load` holds the whole stack it bears,
each item above sharing its weight among its bearers by contact area (`top_load_exceeded` names
the overloaded bearer), so a deck resting on several piers is sound when each pier carries its
share. Under a support ratio above 0, an item resting on at most half its base must keep its
centroid inside the hull of its contact areas (`centre_of_gravity_unsupported`). A compressible
item bears its load on its own footprint, not on the clearance around it, and two nested
copies under a clearance overlap by the nesting height less twice the clearance.

Every placement must carry its `placement_id`, which the validator recomputes
(`placement_id_mismatch`, `duplicate_placement_id`), so a result an engine before 1.10 produced
no longer validates: pack it again. A result whose `currency` is not the request's is
`currency_mismatch`.

It also takes the two documents as JSON text. A result that breaks the contract's shape is
refused with `MalformedResult`: kind `CONTRACT` when the contract names the refusal (`result is
missing 'score'`), `SHAPE` when the documents cannot be read the way the contract reads them.

## The lower bound and the gap

Under every objective -- `default`, `lowest_cost`, `shipping_cost`, `lowest_landed_cost`,
`maximum_value`, `open_dimension_height` and `maximum_volume` -- every result, and each of its
`alternatives`, says how far its `score` can be from the best the request admits. `optimality` carries:

- `lower_bound`: a lower bound on `score`, in the result's own score order, through the first
  position the result misses -- all five positions when it misses none. Every packing the
  request admits scores at or above it, position by position.
- `gap_key`: that first missed position, absent when the result attains every position.
- `absolute_gap`: `score[gap_key] - lower_bound[gap_key]`.
- `relative_gap`: `{"numerator": absolute_gap, "denominator": lower_bound[gap_key]}`, unreduced,
  and absent when that bound is zero, where no ratio exists.

The bound is computed once per pack from the request alone -- every instance it declares, fixed
placements included -- before the first solver runs, so it never depends on which solver won,
how many starts ran or how much of the time limit was left. It relaxes the geometry away
entirely, which is what makes attaining it a proof: a complete result that meets the bound on
every position is `optimal`, with `optimality.code` `proven_optimal`, for its objective and the
rules this library models. Attainment is the only route to `optimal`; an exhaustive `exact_small`
search alone no longer claims it. Where the bound is missed, the gap is an upper limit on what a
longer search could gain, not a promise that the gain exists.

The last three objectives each rank by one key of their own -- the value left behind, the summed
height reached, the share of requested volume left unpacked -- and its bound takes that key's
place in the score order, conditional on the unplaced count like the other five.

The two billed objectives bound their own key the same way. Under `shipping_cost` no packing
bills less than the larger of each opened container's tare and its dimensional weight, nor less
than the tares plus the lightest items it must carry; under `lowest_landed_cost` no packing pays
less than the cheapest brackets those weights can fall in. The divisor comes from
`configuration.dimensional_weight_divisor`, and a container's size from its outer dimensions,
else its inner ones; a bag has no dimensional weight.

```java
import com.packvium.serialization.JsonReader;
import com.packvium.serialization.RequestPacker;
import java.util.Map;

Map<String, Object> packed = RequestPacker.pack(JsonReader.parse("""
        {"configuration": {"objective": "shipping_cost", "dimensional_weight_divisor": 5000,
                           "time_limit_ms": 60000, "effort_budget": {"max_candidates_evaluated": 200000}},
         "items": [{"id": "book", "quantity": 2, "weight": "900 g",
                    "dimensions": {"length": "220", "width": "150", "height": "30"}}],
         "containers": [{"id": "mailer", "tare_weight": "50 g",
                         "inner_dimensions": {"length": "250", "width": "180", "height": "80"}}]}
        """));
Map<?, ?> optimality = (Map<?, ?>) packed.get("optimality");
System.out.println(packed.get("score"));              // [0, 14800000000, 1, 450000, 750000] -- 1850 g billed
System.out.println(optimality.get("lower_bound"));    // [0, 14800000000, 1, 450000, 550000]
System.out.println(optimality.get("gap_key"));        // 4 -- the billed weight is the least possible
```

```java
import com.packvium.serialization.JsonReader;
import com.packvium.serialization.RequestPacker;
import java.util.Map;

Map<String, Object> packed = RequestPacker.pack(JsonReader.parse("""
        {"configuration": {"objective": "open_dimension_height", "time_limit_ms": 60000},
         "items": [{"id": "cube", "quantity": 8, "dimensions": {"length": "50", "width": "50", "height": "50"}}],
         "containers": [{"id": "carton",
                         "inner_dimensions": {"length": "100", "width": "100", "height": "100"}}]}
        """));
Map<?, ?> optimality = (Map<?, ?>) packed.get("optimality");
System.out.println(packed.get("score"));              // [0, 1600000, 1, 0, 0] -- 100 mm reached
System.out.println(optimality.get("lower_bound"));    // [0, 1600000, 1, 0, 0]
System.out.println(optimality.get("code"));           // proven_optimal
```

The fields are withheld, and the pack is answered as before, for a custom `SolutionScorer`,
a billed objective whose inventory holds fewer containers than the load must open or prices no
container that attains the count bound, a request with a `made_to_measure` container, a request whose sums pass the
declared ceiling (10^30), a bound or a gap past 2^53 - 1, and an `invalid_result`. A result without
`lower_bound` makes no statement either way. `ResultValidator` recomputes the bound with its own
copy of the formulas and reports `optimality_bound_mismatch`, `optimality_gap_mismatch`,
`score_below_bound` and `unproven_optimality_claim`.

```java
import com.packvium.serialization.JsonReader;
import com.packvium.serialization.RequestPacker;
import java.util.Map;

Map<String, Object> packed = RequestPacker.pack(JsonReader.parse("""
        {"configuration": {"solver_profile": "balanced", "time_limit_ms": 60000},
         "items": [{"id": "book", "quantity": 4,
                    "dimensions": {"length": "210", "width": "140", "height": "30"}}],
         "containers": [{"id": "box",
                         "inner_dimensions": {"length": "400", "width": "300", "height": "250"}}]}
        """));
Map<?, ?> optimality = (Map<?, ?>) packed.get("optimality");
System.out.println(packed.get("status"));             // feasible
System.out.println(packed.get("score"));              // [0, 1, 0, 882400, 840000]
System.out.println(optimality.get("lower_bound"));    // [0, 1, 0, 882400, 117600]
System.out.println(optimality.get("gap_key"));        // 4 -- the stack height is what is missed
System.out.println(optimality.get("absolute_gap"));   // 722400
```

## Constraints and objectives

Every per-item and per-container rule is a builder setter. A few of them:

```java
import com.packvium.domain.Container;
import com.packvium.domain.Dimensions;
import com.packvium.domain.Item;
import com.packvium.unit.Weight;
import java.util.List;

Item panel = Item.builder("glass-panel", Dimensions.mm("400", "300", "40"))
        .weight(Weight.parse("8 kg"))
        .mustBeOnFloor(true)                      // only on the container floor
        .maxTopLoad(Weight.parse("2 kg"))         // at most 2 kg resting directly on it
        .build();
Item cake = Item.builder("cake", Dimensions.mm("250", "250", "150")).stackable(false).build();
Item bleach = Item.builder("bleach", Dimensions.mm("120", "120", "300"))
        .tags(List.of("hazmat"))
        .incompatibleTags(List.of("food"))        // never shares a container with a food item
        .build();
Container crate = Container.builder("crate", Dimensions.mm("600", "500", "500"))
        .tareWeight(Weight.parse("3 kg"))
        .maxPayload(Weight.parse("25 kg"))
        .costMinor(400)
        .build();
```

Also available: allowed rotations, keep-upright, minimum support ratio, maximum stacked
items, clearance, obstacles, tag limits, axle loads, delivery stops (`stopIndex`) with the
doors a container is unloaded through (`accessDirections`), convex-hull shapes and
compressible items. A `convex_hull` item may list any of the 24 proper rotations of a cube in
`allowedRotations`: the six legacy codes are the axis permutations, and a signed code such as
`-L-W+H` turns the item half way round about its height. The default stays the six legacy
codes, and a signed code on anything but a hull is refused.

```java
import com.packvium.serialization.JsonReader;
import com.packvium.serialization.RequestPacker;
import java.util.List;
import java.util.Map;

Map<String, Object> result = RequestPacker.pack(JsonReader.parse("""
        {"configuration": {"time_limit_ms": 60000},
         "items": [{"id": "wedge", "shape_type": "convex_hull", "allowed_rotations": ["-L-W+H"],
                    "dimensions": {"length": "100", "width": "100", "height": "100"},
                    "hull_vertices": [{"x": "0", "y": "0", "z": "0"}, {"x": "100", "y": "0", "z": "0"},
                                      {"x": "0", "y": "100", "z": "0"}, {"x": "0", "y": "0", "z": "100"}]}],
         "containers": [{"id": "crate",
                         "inner_dimensions": {"length": "100", "width": "100", "height": "100"}}]}
        """));
Map<?, ?> crate = (Map<?, ?>) ((List<?>) result.get("containers")).get(0);
Map<?, ?> placement = (Map<?, ?>) ((List<?>) crate.get("placements")).get(0);
System.out.println(placement.get("orientation"));     // -L-W+H
```

[`examples/Constraints.java`](examples/Constraints.java) and
[`examples/Shapes.java`](examples/Shapes.java) show them at work.

The objective decides which of several valid packings wins. There are seven:
`default`, `lowest_cost`, `shipping_cost`, `lowest_landed_cost`, `open_dimension_height`,
`maximum_value` and `maximum_volume`. Choose one, and a solver profile (`FAST`, `BALANCED`, `QUALITY`,
`EXACT_SMALL`; see [Solver profiles](#solver-profiles)), on the configuration:

```java
import com.packvium.config.PackingConfig;
import com.packvium.config.SolverProfile;

PackingConfig config = PackingConfig.builder(SolverProfile.BALANCED)
        .objective("lowest_cost")
        .timeLimitMs(60_000)
        .build();
```

No objective will leave an item behind to save money: the unplaced count always comes
first, except under `maximum_volume`, which ranks the share of the requested volume left
behind ahead of the number of pieces, the way container-loading benchmarks are scored. A
complete answer still beats every incomplete one. [`examples/Objectives.java`](examples/Objectives.java) builds a load for each one
where it chooses differently.

## Boxes cut to measure, flat bags and stacking groups

A container can be cut to measure by an on-demand box machine. Its inner
dimensions are the largest box the machine cuts; `MadeToMeasure` adds the smallest size and
the cut step per axis, in ticks, and the board's price and weight per square metre. The
packed container is the box that ships: its `innerDimensions` and `outerDimensions` are the
achieved extent rounded up onto the machine grid, and its `costMinor` and `tareWeight` are the
box's own. The JSON result reports `achieved_dimensions` and
`made_to_measure.{cost_minor, tare_weight}`. A void-fill reserve is kept: when the tight cut
would leave less free volume than `voidFillReserveRatio` asks, the box is cut larger. Axles,
obstacles and fixed placements in such a container are refused; a replan keeps a box an approved
plan already cut as stock (see [plan revisions](#fixed-placements-and-plan-revisions)).

A flat bag is a poly mailer: its inner dimensions are the flat length, flat width
and largest filled thickness, and a packing is admitted only when length plus thickness and
width plus thickness of the load fit the bag. Dimensional weight is billed on the load's
`achieved_dimensions`. A gusseted bag (`"gusseted_bag"`) is a flat bag with folded sides: its
`sideGussetDepth` G widens the width rule to width plus thickness at most the flat width plus
G, so the same pouch holds a thicker load. Its `bottomGussetDepth` K, at most twice the length,
alone or beside G, lengthens the loop down the bag: twice the load's length plus thickness,
2(a + c), may reach twice the flat length plus K. `bagOrientation("standing")` packs the pouch upright, in a frame of
width by thickness by length, with both loops turned to match; `inner_dimensions` still reports
the bag as declared, and a standing bag must have a bottom gusset. In JSON these are
`deformable_boundary.bottom_gusset_depth` and `deformable_boundary.orientation` (`"flat"`, the
default, or `"standing"`). `ResultValidator` checks both loops and reports `bag_girth_exceeded`
with the sums it found. A stacking group says which classes of item may rest
directly on another; an item with no group rests on no constrained item, and `stackable(false)`
still wins.

```java
import com.packvium.domain.Container;
import com.packvium.domain.Dimensions;
import com.packvium.domain.Item;
import com.packvium.domain.MadeToMeasure;
import com.packvium.domain.Sides;
import com.packvium.unit.Length;
import java.util.List;

long mm = Length.mm(1).ticks();
Container carton = Container.builder("carton", Dimensions.mm("600", "400", "400"))
        .costMinor(35)
        .madeToMeasure(new MadeToMeasure(
                new Sides(100 * mm, 100 * mm, 50 * mm),   // smallest box
                new Sides(10 * mm, 10 * mm, 10 * mm),     // cut step per axis
                120,                                      // board price per square metre, minor units
                0,                                        // board weight per square metre, weight ticks
                new Sides(3 * mm, 3 * mm, 3 * mm)))       // outer size over inner size
        .build();
Container mailer = Container.builder("mailer", Dimensions.mm("400", "300", "60"))
        .deformableBoundary("flat_bag")
        .build();
Container pouch = Container.builder("pouch", Dimensions.mm("300", "150", "100"))
        .deformableBoundary("gusseted_bag")
        .sideGussetDepth(Length.mm("25"))                     // holds 25 mm more thickness
        .build();
Container standUpPouch = Container.builder("stand-up-pouch", Dimensions.mm("300", "150", "100"))
        .deformableBoundary("gusseted_bag")
        .bottomGussetDepth(Length.mm("60"))                   // the fold it stands on
        .bagOrientation("standing")                           // packed as 150 x 100 x 300
        .build();
Item pallet = Item.builder("pallet", Dimensions.mm("1200", "800", "150"))
        .stackingGroup("pallet")
        .acceptsStackingGroups(List.of("pallet", "carton"))   // never drums
        .build();
```

A result whose placements rest on nothing above the floor -- possible with the default
`minimumSupportRatio` of 0 -- ends its `warnings`, and each alternative's, with
`unsupported_placements: N placement(s) rest on nothing above the container floor; set
configuration.minimum_support_ratio above 0 to require support`. No answer changes.

## Pallets with an overhanging load

A pallet's `inner_dimensions` are its deck. `palletOverhangLimit` lets a load pass the deck by
at most the stated length at each end and width at each side. Only the deck bears weight: a box
on the floor rests on its overlap with the deck, which `minimumSupportRatio` and the
centre-of-gravity rule judge as they judge any support. A load the deck holds is never overhung,
and one that needs the zone is seated with the least overhang. The packed pallet reports
`achieved_dimensions`, the deck grown by the overhang actually used, and is billed and handed up
to the next nested level at the larger of its declared footprint and that size. A limit beside
access directions, axles, obstacles, a void-fill reserve, a made-to-measure cut, any
`stopIndex` or a flat bag is refused.

```java
import com.packvium.Packer;
import com.packvium.config.PackingConfig;
import com.packvium.config.SolverProfile;
import com.packvium.domain.Container;
import com.packvium.domain.Dimensions;
import com.packvium.domain.Item;
import com.packvium.domain.OverhangLimit;
import com.packvium.result.PackingResult;
import com.packvium.serialization.ResultEncoder;
import com.packvium.unit.Length;
import com.packvium.unit.Weight;
import java.util.List;
import java.util.Map;

Container euro = Container.builder("euro", Dimensions.mm("1200", "800", "1000"))
        .maxPayload(Weight.parse("1000 kg"))
        .palletOverhangLimit(new OverhangLimit(Length.mm("50"), Length.mm("50")))  // each end, each side
        .build();
Item crate = Item.builder("crate", Dimensions.mm("1250", "850", "400")).weight(Weight.parse("10 kg")).build();
PackingConfig config = PackingConfig.builder(SolverProfile.BALANCED).timeLimitMs(60_000)
        .minimumSupportRatio(0.75).build();
PackingResult result = new Packer(config).pack(List.of(crate), List.of(euro));
Map<?, ?> packed = (Map<?, ?>) ((List<?>) new ResultEncoder("mm", "g").encode(result).get("containers")).get(0);
System.out.println(packed.get("achieved_dimensions"));   // 1250 x 850 x 400 mm -- 25 mm past each edge
```

## Nested packing

Units go into cartons and cartons onto pallets, in one call. Each level is packed in turn
and its containers, at their outer dimensions, become the next level's items:

```java
import com.packvium.config.PackingConfig;
import com.packvium.domain.Container;
import com.packvium.domain.Dimensions;
import com.packvium.domain.Item;
import com.packvium.nested.NestedPacker;
import com.packvium.nested.NestedPackingResult;
import com.packvium.nested.PackingLevel;
import com.packvium.unit.Weight;
import java.util.List;
import java.util.Optional;

List<PackingLevel> levels = List.of(
        new PackingLevel("carton", List.of(
                Container.builder("box-s", Dimensions.mm("300", "300", "300"))
                        .outerDimensions(Dimensions.mm("310", "310", "310")).build()),
                Optional.of(PackingConfig.fast(60_000))),
        new PackingLevel("pallet", List.of(
                Container.builder("euro", Dimensions.mm("1200", "800", "1400"))
                        .maxPayload(Weight.parse("700 kg")).build())));
NestedPackingResult result = new NestedPacker().pack(
        List.of(Item.builder("mug", Dimensions.mm("120", "120", "100")).quantity(24).build()), levels);
// result.levels() holds one PackingResult per level, in the order given.
NestedPackingResult wider = new NestedPacker(3).pack(
        List.of(Item.builder("mug", Dimensions.mm("120", "120", "100")).quantity(24).build()), levels);
// wider keeps the three best chains between levels, as described below.
```

`new NestedPacker(levelBeamWidth)` keeps the K best chains from one level to the next instead of
only the best: each chain is extended by packing its handoff against the level's whole container
list and, when K is above 1, against each container alone, and chains rank by their outermost
level's score first, then each earlier level's outward in. Two chains that hand up the same
containers keep only the better one. K = 1, the default, is the greedy chain answer for answer;
a width below 1 is refused. At most L x K x (T + 1) level packs for L levels offering at most T
containers each.

## Placement ids

Every placement carries a `placement_id`: the RFC 8785 canonical JSON of
`[container id, x, y, z, item_type, orientation]`, the position in ticks. It is a pure function
of the placement, so every engine derives it alike and every validator recomputes it. A fixed
placement, a revision event and an operator lock may quote it; a quoted id must name the
placement it sits beside. `PlacementId.of(containerId, placement)` derives it in the typed API.

```java
import com.packvium.serialization.JsonReader;
import com.packvium.serialization.RequestPacker;
import java.util.List;
import java.util.Map;

Map<String, Object> result = RequestPacker.pack(JsonReader.parse("""
        {"currency": "EUR",
         "items": [{"id": "box", "dimensions": {"length": "50", "width": "50", "height": "50"}}],
         "containers": [{"id": "carton",
                         "inner_dimensions": {"length": "100", "width": "100", "height": "100"}}]}
        """));
Map<?, ?> carton = (Map<?, ?>) ((List<?>) result.get("containers")).get(0);
Map<?, ?> placement = (Map<?, ?>) ((List<?>) carton.get("placements")).get(0);
System.out.println(placement.get("placement_id"));   // ["carton#1",0,0,0,"box","LWH"]
System.out.println(result.get("currency"));           // EUR
```

## Weight rebalancing

The packer opens as few containers as it can and fills the first one tightly. When two pallets
of similar weight are what you want, `WeightRebalancer.rebalance` is a separate, opt-in pass
over the finished packing: each round moves one item from the heaviest container to a lighter
one, heaviest item first, and keeps the move only when the item finds a real place in its new
container, the payload spread strictly narrows and the whole packing still passes the
independent validator. It never adds a container, never drops an item and never moves a fixed
one; it stops when no single move helps, after `maxMoves` (64 by default) or at its time limit.

```java
import com.packvium.Packer;
import com.packvium.algorithm.RebalanceResult;
import com.packvium.algorithm.WeightRebalancer;
import com.packvium.config.PackingConfig;
import com.packvium.domain.Container;
import com.packvium.domain.Dimensions;
import com.packvium.domain.Item;
import com.packvium.domain.PackingRequest;
import com.packvium.result.PackingResult;
import com.packvium.unit.Weight;
import java.util.List;

List<Item> items = List.of(Item.builder("paint", Dimensions.mm("300", "300", "380"))
        .weight(Weight.parse("24 kg")).quantity(16).keepUpright(true).build());
List<Container> pallets = List.of(Container.builder("pallet", Dimensions.mm("1200", "800", "1000"))
        .maxPayload(Weight.parse("300 kg")).build());
PackingConfig config = PackingConfig.balanced(60_000);
PackingResult packed = new Packer(config).pack(items, pallets);
RebalanceResult even = WeightRebalancer.rebalance(new PackingRequest(items, pallets, List.of()),
        packed.containers(), packed.unpacked(), config);
// even.moves() lists each WeightMove; even.containers() is the rebalanced packing.
```

The pass is greedy, so the spread it reaches is better, not necessarily the smallest possible.
Under `lowest_landed_cost` it refuses what `Packer` refuses, and never makes a move that would
bill a container past its rate table. [`examples/Rebalancing.java`](examples/Rebalancing.java)
evens out two pallets of paint.

## Solver profiles

`solver_profile` in JSON, or the `SolverProfile` on a `PackingConfig`, picks how hard the
search tries:

| Profile | What it runs |
| --- | --- |
| `fast` | One ordering and one solver, plus one homogeneous-block start when the order has more than one item type. |
| `balanced` (default) | The extreme-point and layer searches over several item orderings, plus a homogeneous-block start. |
| `quality` | More orderings, more searches (homogeneous blocks, extreme points, maximal spaces, layers), a beam over container plans, and exact search for small orders. Slower. |
| `exact_small` | Bounded exact search when the order has at most `exact_item_limit` items (7, counting quantity). Above that, the `balanced` searches without its block start. |

Over JSON every profile defaults to `time_limit_ms` 1000, eight orderings (one under `fast`)
and `alternatives: 3`, the winner included. JSON `quality` also raises the candidates per item
and the beam width to 16, and the container-plan node limit to 100,000.

The factory methods set more per profile, as Python's constructors do, but their signatures
differ. `PackingConfig.fast(timeLimitMs)` has no default: you pass the time limit, and it keeps
1 ranked answer. `balanced()` uses 1000 ms and `balanced(timeLimitMs)` your own. `quality()`
uses 5000 ms, 24 orderings and 5 ranked answers, with the JSON `quality` breadth, and
`exactSmall()` uses 10000 ms; neither takes a time limit. `PackingConfig.builder(profile)`
starts from the JSON defaults without the `quality` breadth, so
`builder(SolverProfile.QUALITY).build()` searches with one candidate per item and no beam
unless you set `maxCandidatesPerItem`, `containerPlanBeamWidth` and `containerPlanNodeLimit`.
So `"solver_profile": "quality"` in JSON searches less than `PackingConfig.quality()` unless you
set `multi_start_orders`, `alternatives` and `time_limit_ms` to match.

An `effort_budget` (`builder(...).effortBudget(new EffortBudget(...))` in Java) makes any
profile reproducible; see [Determinism](#determinism). The cross-engine detail is in
[docs/GUIDE.md](https://github.com/packvium/packvium-python/blob/v1.13.0/docs/GUIDE.md#choosing-a-solver-profile).

## Commerce: quotes, policy and catalogs

`com.packvium.commerce.Api` prices a shipment against a versioned tariff, evaluates an
eligibility policy and resolves catalog versions. Each call is a deterministic function of
the document you pass in: no clock, no network, no hidden state.

```java
import com.packvium.commerce.Api;
import java.util.List;
import java.util.Map;

// `document` holds your tariffs, policy rules and catalogs; Commerce.java shows a complete one.
Map<String, Object> quote = Api.quote(document, Map.of(
        "carrier_id", "acme", "service_id", "ground",
        "tariff_version", 1L,                  // replay against exactly this version
        "zone", "zone-a", "actual_weight_g", 1200L, "volume_mm3", 6000000L,
        "requested_accessorials", List.of("liftgate")));
Map<String, Object> decision = Api.evaluatePolicy(document,
        Map.of("scope", "hazmat", "context", Map.of("un_class", "1.4"), "as_of", 0L));
String stored = Api.canonicalJson(quote);      // the byte-stable form to store and compare
```

A request the model cannot answer (an unpriced zone, say) is a result with a status and a
code from a closed set, not an exception. A malformed one throws `CommerceInputException`. An
integer in a request or a document is exact only within plus or minus 2^53 - 1, where every
engine and every JSON reader holds it, so one outside that range is refused at its path.

```java
import com.packvium.commerce.Api;
import com.packvium.commerce.CommerceInputException;
import java.util.Map;

try {
    Api.quote(document, Map.of("carrier_id", "acme", "service_id", "ground", "tariff_version", 1L,
            "zone", "zone-a", "actual_weight_g", 9_007_199_254_740_992L, "volume_mm3", 6000000L));
} catch (CommerceInputException refused) {
    System.out.println(refused.getMessage());  // request.actual_weight_g: expected an exact integer
}
```

## Execution plans

A packing result says where every box goes. An execution plan turns it into a work order:
the solver's facts kept apart from display text, every sentence citing the result fields
it was built from, and a loading order only when you supply one. The plan calls no solver
and no validator, and `Plan.canonicalJson` is byte for byte what the other engines produce
for the same result.

```java
import com.packvium.execution.Plan;
import com.packvium.serialization.RequestPacker;
import java.util.List;
import java.util.Map;

Map<String, Object> result = RequestPacker.pack(request);
Map<String, Object> plan = Plan.build(request, result);
// Without a loading order each container's steps say `order: unavailable` rather than guessing.
Map<String, Object> ordered = Plan.build(request, result, Map.of(0, List.of(4, 3, 2, 1, 0)));
String canonical = Plan.canonicalJson(plan);
```

A result the adapter cannot describe, or a loading order that is not a permutation of the
container's placements, throws `ExecutionPlanException`.

## Operational artifacts

An execution plan says what to lift first. A warehouse or transport system that has no engine
of its own needs more: how big each box is, what the load weighs, a sheet to print for the
dock, and a record of which request and solver produced it. The operational artifact is that
one document. It embeds the request, wraps the plan unchanged, and adds tick geometry, the
result's own display values and the solver's deterministic settings, and like the plan it
calls no solver, renderer or clock.

```java
import com.packvium.artifacts.ArtifactExports;
import com.packvium.artifacts.OperationalArtifact;
import com.packvium.serialization.RequestPacker;
import java.util.List;
import java.util.Map;

Map<String, Object> result = RequestPacker.pack(request);
// The loading order comes from LoadingDependencyGraph.safeLoadingOrder; without one the
// work order's steps are not numbered.
Map<String, Object> artifact = OperationalArtifact.build(request, result, Map.of(0, List.of(1, 0)));
String json = ArtifactExports.json(artifact);               // RFC 8785: the same bytes in every engine
String csv = ArtifactExports.csv(artifact);                 // a row per step, then a row per unplaced item
String workOrder = ArtifactExports.workOrderHtml(artifact); // one self-contained page, no script
Object stored = OperationalArtifact.parse(json);            // a stored artifact exports the same bytes
```

`provenance.replay.level` is `exact` only when the result records how it was solved and the
search finished inside its time limit; otherwise it is `not_guaranteed` and names the field
that decided it. `OperationalArtifact.replayLevel(result)` answers the same question without
building the artifact. Anything an artifact cannot carry the same way in every engine is refused
with an `OperationalArtifactException` whose `errorCode()` comes from a closed set:
`invalid_request`, `invalid_result`, `invalid_plan_input`, `mixed_units`,
`number_out_of_range` (a number beyond 2^53 - 1, which JavaScript cannot hold exactly),
`invalid_string`, `invalid_value`, `unknown_format` and `invalid_json`. `Plan.canonicalJson`
uses the same RFC 8785 spelling.

## Fixed placements and plan revisions

A request's `fixed_placements` names items that are already in a known place -- loaded, or
locked there by an operator -- by container type and instance (`box#1` is
`"container_type": "box", "container_instance": 1`) and by the physical origin a result
reports. They take the first instances of their type, their containers open first and are
kept, and the solve packs around them with their weight, support and top load counted. They
come back with `"fixed": true`, and the independent validator refuses an answer that drops,
moves or invents one. A fixed set that is not the schema's shape, or that cannot hold on its
own, is refused before any search with `FixedPlacementException` (`invalid_fixed_placement`,
reason `malformed`, `invalid_value` or `cannot_hold`; see [Errors](#errors)), a subclass of
`InvalidRequestException`. The typed API
takes them too: `new Packer(config).pack(items, containers, fixedPlacements)`.

A plan revision (`packvium-plan-revision/v1`) is the record of what changed after a plan was
approved: an item missing, a carton substituted, a placement locked or verified. Each
revision names its parent and the artifact it was recorded against by SHA-256 over their
RFC 8785 bytes, and carries the request its events derive. The replan is an ordinary solve
of that request; nothing here calls a solver or a clock, so every engine builds the same
bytes.

```java
import com.packvium.artifacts.OperationalArtifact;
import com.packvium.revisions.PlanRevision;
import com.packvium.revisions.RevisionIssue;
import com.packvium.serialization.RequestPacker;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

Map<String, Object> root = PlanRevision.root(request);
Map<String, Object> approved = OperationalArtifact.build(root.get("request"), RequestPacker.pack(root.get("request")));
Map<String, Object> revision = PlanRevision.derive(root, approved, List.of(
        Map.of("sequence", 1L, "type", "placement_locked", "placement", Map.of(
                "item_type", "box", "container_type", "carton",
                "position", Map.of("x", "0", "y", "0", "z", "0"), "orientation", "LWH")),
        Map.of("sequence", 2L, "type", "item_missing", "item_type", "box", "quantity", 1L)));
Map<String, Object> replanned = RequestPacker.pack(revision.get("request"));  // the lock comes back fixed
List<RevisionIssue> issues = PlanRevision.verifyChain(List.of(root, revision), Arrays.asList(null, approved));
String digest = PlanRevision.digest(revision);                                  // sha256:...
```

A lock inside a made-to-measure box cannot be cut again, so the derived request offers that box
as a stock container `<type>@<revision>#<n>` at the size, price and tare the approved artifact
records, while new boxes are still cut to measure. `PlanRevision.stockCutBoxes(request,
artifact, revision)` is that step on its own:

```java
import com.packvium.artifacts.OperationalArtifact;
import com.packvium.revisions.PlanRevision;
import com.packvium.serialization.JsonReader;
import com.packvium.serialization.RequestPacker;
import java.util.List;
import java.util.Map;

Object request = JsonReader.parse("""
        {"units": {"length": "mm"}, "configuration": {"time_limit_ms": 60000},
         "items": [{"id": "cube", "quantity": 8, "dimensions": {"length": "100", "width": "100", "height": "100"}}],
         "containers": [{"id": "machine", "inner_dimensions": {"length": "1510", "width": "1510", "height": "1510"},
                         "made_to_measure": {"minimum": {"length": "60", "width": "60", "height": "60"},
                                             "increment": {"length": "25", "width": "25", "height": "25"},
                                             "cost_per_square_metre_minor": 1000}}]}
        """);
Map<String, Object> approved = OperationalArtifact.build(request, RequestPacker.pack(request));
Map<String, Object> locked = PlanRevision.applyEvents(request, List.of(Map.of("sequence", 1L,
        "type", "placement_locked", "placement", Map.of("item_type", "cube", "container_type", "machine",
                "container_instance", 1L, "position", Map.of("x", "0", "y", "0", "z", "0"), "orientation", "LWH"))));
Map<String, Object> stocked = PlanRevision.stockCutBoxes(locked, approved, 1);
System.out.println(((List<?>) stocked.get("containers")).stream()
        .map(container -> ((Map<?, ?>) container).get("id")).toList());   // [machine, machine@1#1]
```

`verifyChain` reports every way a stored chain fails to be what its root and events derive
(`revision_number`, `parent_mismatch`, `sequence_gap`, `request_mismatch`,
`artifact_mismatch`, `artifact_required`, `invalid_revision`) without stopping at the first;
`artifact_required` is a revision that locks into a made-to-measure box checked without the
artifact it was recorded against. A revision that
cannot be built is refused with `PlanRevisionException`, whose `errorCode()` is
`invalid_revision`, `invalid_event`, `event_conflict`, `invalid_artifact` or a canonical-form
code. `RevisionOutcomes.record` appends a revision's events to an `OutcomeLedger` as
evidence for holdout replay, each named by the revision's digest.

## Operator locks

An operator standing at the dock can pin a box: *this item stays here*. A lock is read
from the plan's own placement reference and applied as an ordinary placement constraint,
so the re-solve runs through the same solvers and the same independent validator. It can
forbid alternatives to itself and nothing else; it can never produce a placement the
engine would otherwise refuse.

```java
import com.packvium.execution.Plan;
import com.packvium.locks.LockSetError;
import com.packvium.locks.LockedResolve;
import com.packvium.locks.Locks;
import com.packvium.locks.PlacementLock;
import java.util.List;
import java.util.Map;

List<PlacementLock> locks = Locks.locksFromPlan(plan, 0, List.of("printer"));
LockedResolve resolved = Locks.resolveWithLocks(request, locks);
if (resolved.preserved()) {
    // A second result beside the approved one, which is never changed.
    Map<String, Object> proposal = resolved.result();
} else {
    List<PlacementLock> notHonoured = resolved.missing();
}
```

There are two different ways for a lock to fail, and they are reported differently:

- A lock the solve cannot honour (it would float the item, overload what is under it, or
  block an earlier delivery stop) is an **answer**: `preserved()` is false, the lock is
  named in `missing()`, and the result is still a valid packing.
- A lock set that contradicts itself (two locks claiming overlapping space, the same
  placement locked twice, an item type the request does not contain) is refused with
  `LockSetError` before anything is solved.

A lock is addressed by container index, item type, exact position ticks and orientation,
never by item id. A lock read from a plan also carries the placement's `placement_id`, and is
then checked by it: the container index is a position in the result's emitted order, which the
contract does not fix. Locks have no field in the JSON request; they are a library feature.
Your own constraints still apply alongside a lock: `Locks.resolveWithLocks(request, locks,
extensions)` keeps every constraint in `extensions`, and `RequestPacker.pack(request,
extensions)` adds caller constraints to the request's own policy rules rather than
replacing them.

## Scenario comparison, recommendations and holdout replay

These answer the question that comes after "can we pack it?": *is the new carton set
actually better, and how would we know?* None of them returns a single blended number.
They work over metrics your own evaluator supplies, so they run no solver themselves.

**Compare two scenarios order by order.** Each order gets its own Pareto report: a winner
when one arm is no worse on every axis and better on one, and no winner when the trade-off
is real.

```java
import com.packvium.pareto.ProfileReport;
import com.packvium.simulation.OrderRunResult;
import com.packvium.simulation.ScenarioResult;
import com.packvium.simulation.ScenarioVersionPin;
import com.packvium.simulation.Simulation;
import java.util.List;
import java.util.Map;

// A pin names the catalog version each arm ran against, so the comparison replays exactly.
ScenarioVersionPin current = ScenarioVersionPin.ofCatalogVersion(1);
ScenarioVersionPin proposed = ScenarioVersionPin.ofCatalogVersion(2);
List<String> orders = List.of("order-1", "order-2");

// In your code each evaluator packs the order under the pinned catalog and measures it.
ScenarioResult baseline = Simulation.runScenario("current-cartons", current, orders,
        (orderId, pin) -> OrderRunResult.succeeded(orderId, Map.of("cost_minor", 1240.0, "utilisation", 0.71)));
ScenarioResult treatment = Simulation.runScenario("proposed-cartons", proposed, orders,
        (orderId, pin) -> OrderRunResult.succeeded(orderId, Map.of("cost_minor", 1120.0, "utilisation", 0.76)));

// Every axis states its direction; there is no default.
Map<String, Boolean> higherIsBetter = Map.of("cost_minor", false, "utilisation", true);
for (ProfileReport report : Simulation.compareScenarios(baseline, treatment, higherIsBetter)) {
    System.out.println(report.profile() + ": " + report.winner().orElse("no winner"));
}
```

**Turn the comparison into a proposal, or refuse to.** `Recommendations.propose` averages
only the orders both arms packed, and returns an empty `Optional` when the paired cohort is
smaller, or a smaller share of the corpus, than the thresholds you set. Publishing is a
separate, explicit call through the real append-only registry:

```java
import com.packvium.commerce.catalog.CatalogRegistry;
import com.packvium.commerce.catalog.Snapshot;
import com.packvium.recommendations.ApprovalRecord;
import com.packvium.recommendations.Recommendation;
import com.packvium.recommendations.Recommendations;
import java.util.List;
import java.util.Optional;

Optional<Recommendation> proposal = Recommendations.propose("rec-cartons-2024",
        "adopt the proposed carton set", baseline, treatment,
        List.of("no placement the validator would reject"), "republish catalog version 1",
        2,        // at least two paired orders
        0.75);    // covering at least 75% of the corpus
if (proposal.isPresent()) {
    ApprovalRecord approval = Recommendations.approveCatalog(proposal.get(),
            new CatalogRegistry("cartons"), new Snapshot(), 1_000, 2_000);
}
```

**Replay it against history it has never seen.** An `OutcomeLedger` records what really
happened to each shipment, append-only, with a closed vocabulary of fields per event type.
`Holdout.evaluateOnHistory` splits the decisions by time, refuses a recommendation that
cites a held-out decision, runs your independent validator on both arms before comparing
anything, and never credits the treatment with avoiding damage that happened under the
carton that actually shipped:

```java
import com.packvium.holdout.Holdout;
import com.packvium.holdout.HoldoutEvaluation;
import com.packvium.holdout.OrderEvaluationArtifact;
import com.packvium.holdout.ValidationVerdict;
import com.packvium.outcomes.OutcomeEvent;
import com.packvium.outcomes.OutcomeEventType;
import com.packvium.outcomes.OutcomeLedger;
import com.packvium.simulation.OrderRunResult;
import java.util.List;
import java.util.Map;

OutcomeLedger ledger = new OutcomeLedger();
ledger.record(new OutcomeEvent("e1", "shipment-101", OutcomeEventType.ACTUAL_CARTON,
        Map.of("carton_id", "box-b", "catalog_version", 1L), 900));

HoldoutEvaluation evaluation = Holdout.evaluateOnHistory(proposal.get(), ledger,
        List.of("shipment-101"), current, proposed,
        // Re-pack one historical decision under the pinned catalog; hand the validator the packing.
        (decisionId, pin) -> new OrderEvaluationArtifact(
                OrderRunResult.succeeded(decisionId, pin.equals(current)
                        ? Map.of("cost_minor", 1400.0, "utilisation", 0.66)
                        : Map.of("cost_minor", 1210.0, "utilisation", 0.73)),
                Map.of("decision_id", decisionId), Map.of("pin", pin)),
        (packedRequest, packedResult) -> ValidationVerdict.accepted(),   // your own check
        higherIsBetter,
        500);     // split_at: decisions first recorded at or after this instant are held out
// Prints "1 improved, 0 regressed": the replayed treatment is cheaper and denser.
System.out.println(evaluation.improved() + " improved, " + evaluation.regressed() + " regressed");
```

[`examples/Intelligence.java`](examples/Intelligence.java) walks through all of this on a
five-order cohort, including an order only one arm could pack, a trade-off, a placement
the validator rejects and a refused self-citation.

## Examples

The [`examples/`](examples) directory has twenty-three runnable files. Each can be read from top to
bottom and run with the JDK source launcher, with no project set up around it. The test suite
runs every example and checks its output against a recorded copy; the output uses the notation
shared by every Packvium language.

| File | What it shows |
| --- | --- |
| [`Checkout.java`](examples/Checkout.java) | A shop's checkout: a cart mapped onto a request and the parcels read back, with the cheapest cartons chosen. |
| [`Fulfilment.java`](examples/Fulfilment.java) | An order from paid to labelled: a policy rule picks the service, the order is packed under its constraints, `ResultValidator` checks the plan, and each parcel is priced from a pinned tariff. |
| [`Basic.java`](examples/Basic.java) | The smallest useful call: items go in and placements come out. |
| [`Objectives.java`](examples/Objectives.java) | All seven objectives, on loads where they choose differently, `maximum_volume` keeping one big item over two small ones. |
| [`Constraints.java`](examples/Constraints.java) | Upright-only, floor-only, top-load limits and tags, how to read why an item was refused, a pallet whose load overhangs its deck, `groundContactRule` and `maxStackDensity`. |
| [`Limits.java`](examples/Limits.java) | Fleet and vehicle limits: obstacles, `max_items`, tag limits, eligible container tags and `max_containers`. |
| [`Trucking.java`](examples/Trucking.java) | A van with axle ratings on a three-stop route: axle loads, unloading and loading order, and what the driver can reach. |
| [`FixedPlacements.java`](examples/FixedPlacements.java) | Pack a trailer that is already partly loaded, and see what is refused when the record cannot be true. |
| [`Rebalancing.java`](examples/Rebalancing.java) | Even out the weight across pallets after packing. |
| [`Policy.java`](examples/Policy.java) | Named, versioned policy rules in the request: segregation everywhere, a rated box only at one facility, and a refusal that cites the rule. |
| [`StackingGroups.java`](examples/StackingGroups.java) | Which goods may rest directly on which: `stacking_group` and `accepts_stacking_groups`, and the validator naming a drum on the glass. |
| [`Units.java`](examples/Units.java) | Why there are no floats: fractional inches, exact ticks, and a refusal caused by a single tick. |
| [`Serialization.java`](examples/Serialization.java) | The JSON contract, and which mistakes are refused and which are ignored. |
| [`Errors.java`](examples/Errors.java) | Turn a refused request into a useful answer, the way a web handler would. |
| [`Reproducibility.java`](examples/Reproducibility.java) | The same answer on every run: an effort budget instead of a clock, and how to read `termination`. |
| [`Extensions.java`](examples/Extensions.java) | Rules the request has no field for: a custom constraint, solution scorer and container selector. |
| [`Shapes.java`](examples/Shapes.java) | Items that do not fill their box: wedges sharing a crate as `convex_hull`, a hull turned by a signed rotation, a gusseted pouch, a pouch standing on its bottom gusset, and a cushion that compresses until the crush limit refuses it. |
| [`Nested.java`](examples/Nested.java) | Units go into cartons and cartons go onto a pallet, in one call, greedily and with a beam across levels. |
| [`Commerce.java`](examples/Commerce.java) | Rate a shipment, apply an eligibility rule and pin a catalog version. |
| [`Execution.java`](examples/Execution.java) | Turn a result into a work order, then let an operator pin a box and see both ways a lock can fail. |
| [`Artifacts.java`](examples/Artifacts.java) | Hand a result to a system with no engine: one document with geometry and provenance, exported as CSV, a printable work order and canonical JSON. |
| [`Revisions.java`](examples/Revisions.java) | Replan a half-loaded job: record a lock and a missing item against the approved plan, keep the loaded box in place, audit the chain, and keep a box already cut to measure as stock. |
| [`Intelligence.java`](examples/Intelligence.java) | Prove a carton change is better before publishing it: per-order Pareto comparison, a withheld proposal, holdout replay. |

Build the jar once, then run any example against it:

```bash
mvn -q package -DskipTests
java -cp target/packvium-1.14.1.jar examples/Checkout.java
```

## Command line

The jar is also a command-line program. It reads a JSON packing request on standard input
and writes the result JSON to standard output:

```bash
echo '{"items":[{"id":"box","quantity":8,"dimensions":{"length":"50","width":"50","height":"50"}}],
       "containers":[{"id":"carton","inner_dimensions":{"length":"100","width":"100","height":"100"}}]}' \
  | java -jar target/packvium-1.14.1.jar
```

When a request is refused, the program exits with status 1 and prints the reason on
standard error, worded as the other engines word it. When standard input is empty, it
exits with status 2.

## Compatibility

- **Java 17 or newer.** The jar is compiled with `--release 17`, and continuous
  integration runs the full test suite on JDK 17, 21 and 25 on Linux, macOS and Windows.
- **No runtime dependencies.** JUnit is a test-only dependency.
- **Thread safety.** Requests, configurations, results, plans and artifacts are immutable and can be
  shared between threads. A `Packer` keeps no state between calls, your own extensions
  aside. The registries
  (`CatalogRegistry`, `PolicyRegistry`, `CarrierRegistry`) and `OutcomeLedger` are
  in-memory, append-only stores and are not synchronised.

## Determinism

The same input gives the same output, every time, on every machine. The multi-start search
draws from its own generator seeded by the request's `seed`, no hash order reaches a result,
and the only effect of the clock is the time limit you set: a solve that hits it stops early and says so in its result.
Ties are broken by code-point order of ids, in every engine: two equally ranked containers open in
that order, so container ids `"10"` and `"9"` open as `"10"` first, and the reason an item was
left unpacked reads no clock. `unpacked_items` lists items in the order the request gives them,
and the instances of one item by their number, in the answer and in every alternative.
Under an `effort_budget` the clock is only the request's fuse: every start may use all of what is
left, the budget stops the search at a count of work, and `effort_limit_reached` says the budget
refused work still pending -- a start that finishes on exactly its budget is `complete`.
Give the limit generous headroom when you need an answer that does not depend on how busy
the machine is; the examples use 60 seconds for that reason. Commerce, execution plans,
operational artifacts, scenario comparison and holdout replay read no clock at all.

Lengths are counted in ticks of 1/16000 mm and weights in ticks of 1/8 µg. Coordinates
are never floating-point numbers, so rounding cannot change where an item is placed.

## Differences from the other engines

Python, PHP, Java, .NET and Go return identical results at the same version; Rust and
JavaScript return a valid answer at or above the objective floor.
The Java port differs from the others in a few places:

- Lengths and weights are stored as 64-bit ticks, as in PHP; the admission ceilings keep every
  request inside them. Areas, volumes and the ratios read from them are exact past 64 bits,
  as in every engine.
- There is no parallel portfolio: starts always run one after another, and a request cannot
  ask for parallelism in any engine.
- Operator locks, scenario comparison, recommendations, the outcome ledger and holdout
  replay follow the Python engine, as the .NET and Go ports do. Where Python returns `None`, these
  return an empty `Optional`.

## Versioning

The Java port follows the Packvium release history one version at a time, and Java 1.14.1
corresponds to Packvium 1.14.1.
Python, PHP, Java, .NET and Go return identical results at the same version; Rust and
JavaScript return a valid answer at or above the objective floor.
A version is released only once the port passes that version's shared conformance tests.
Within 1.x, the request and result formats, status codes and objective vector stay compatible; what changed in each release
is in the [changelog](CHANGELOG.md).

## The Packvium family

There are packages for Python (`pip install packvium`), PHP
(`composer require packvium/packvium`), Rust, Node.js and the browser, and ports to .NET
([github.com/packvium/packvium-dotnet](https://github.com/packvium/packvium-dotnet)) and Go
([github.com/packvium/packvium-go](https://github.com/packvium/packvium-go)). They all accept
the same requests. Documentation, the constraint reference and benchmarks are at
[packvium.com](https://packvium.com).

## License

MIT.
