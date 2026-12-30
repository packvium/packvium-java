# Changelog

What changed in `com.packvium:packvium` on Maven Central, release by release. The format
follows [Keep a Changelog](https://keepachangelog.com/1.1.0/) and this project adheres to
[Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [1.15.0]

Answers every request the way Packvium 1.15.0 does in the other languages. No API change.

- **Fixed:** an order whose `effort_budget` ran out is finished by one bounded step instead of left with units
  behind.
- **Fixed:** a fraction with more than 64 digits on a side is read as its value.
- **Fixed:** commerce prices zones and accessorials whose names are numbers, and accepts a context field
  named `"0"`.
- **Changed:** commerce tells `{}` from `[]` and refuses one in place of the other. A policy predicate no longer
  takes an object keyed `"0"` to `"n-1"` for a list.
- **Changed:** commerce writes U+2028 and U+2029 literally in the canonical output, so a stored result that
  holds one gets other bytes.
- **Changed:** an execution plan reads `12.0` as 12.
- **Changed:** the board of a made-to-measure box counts in the weight ceiling of 2^63 − 1 ticks. A
  request past it is refused by name.

## [1.14.1]

Answers every request the way Packvium 1.14.1 does in the other languages. No API change.

- **Fixed:** loads of one item type use fewer or cheaper boxes where a regular lattice leaves
  room.
- **Fixed:** an item turned no taller than its `nesting_height` no longer crashes the solver.
- **Fixed:** a `lowest_cost` plan cut by a limit is reported as cut.
- **Fixed:** `dimensional_weight_divisor` without an `objective` raised a
  `NullPointerException`.
- **The result validator also reports** `gross_weight_mismatch` and `duplicate_container_id`, and
  axles that are not one front and one rear axle inside the container are refused.

## [1.14.0]

Answers every request the way Packvium 1.14.0 does in the other languages, checked against the
1.14.0 conformance corpus.

Check these before upgrading:

- **Refused before any solve:** a seed outside plus or minus 2^53 − 1, more than 1,000,000
  units in all, and a billing objective whose boxes could bill past 2^63 − 1 ticks. The
  upgrade guide says what to send instead.
- **`lowest_cost` keeps the cheaper of two greedy plans,** so two cheap boxes can replace one
  dear one.
- **The result validator reports `policy_rule_broken`** for a result that breaks the request's
  policy.
- **Fixed:** `ResultValidator.validate(Object, Object)` reads `Integer`, `Short`, `Byte`,
  `Double` and `Float`, and a stock past a 64-bit total is capped instead of packing nothing.

## [1.13.0]

Corresponds to Packvium 1.13.0, and from this release on the Java port ships with the other
languages at the same version, checked against the corpus of the release it ships in. Python,
PHP, Java, .NET and Go return identical results at the same version; Rust and JavaScript return
a valid answer at or above the objective floor. No schema change. Check the two behaviour
changes under *Changed*.

### Added

- **Two new examples,** `examples/Policy.java` (versioned policy rules in a packing request,
  scoped to one facility) and `examples/StackingGroups.java` (which goods may rest directly on
  which). `Constraints.java` adds `ground_contact_rule` and `max_stack_density`,
  `Objectives.java` adds `maximum_volume`, and `Shapes.java` adds a pouch standing on its bottom
  gusset.

### Changed

- **`Recommendations.approve`, `approveCatalog` and `approvePolicy` refuse a negative time
  before they publish.** They used to append to the registry, or call the publisher, and then
  throw `approved_at cannot be negative`.
- **Commerce refuses fractional numbers.** A number with a fractional part in a policy
  predicate `value` or anywhere in `request.context`, lists and nested objects included, is
  refused with `expected an exact integer` at its path, such as `request.context['max_c']`. The
  keys of an object are checked in code-point order, so the first refusal is the same in every
  engine. A whole number written as a float reads as that integer everywhere in a commerce
  document or request: `2.0` in a predicate now equals `2` in the context, where 1.12.0 never
  matched them.
- **An execution plan refuses a value that is not an exact integer.** A coordinate in ticks or a
  score entry (the winner's or an alternative's) that is a fraction, a string, a boolean or null
  throws `ExecutionPlanException` with `<what> must be an exact integer, got <value>`. 1.12.0
  truncated `12.7` to 12, parsed `" 7 "` and read `true` as 1. Only a malformed result reaches
  this path.
- **Building an execution plan from a malformed result names what is wrong:** a missing `position`, axis, `ticks`, `item_type` or `orientation` by its path (such
  as `'position.y'`), and a `score` that is not a list as `score must be a list of exact
  integers`. The port used to read `0`, `""`, `false` and `{}` as an
  empty score.

## [1.12.0]

Corresponds to Packvium 1.12.0. Python, PHP, Java, .NET and Go return identical results at the
same version; Rust and JavaScript return a valid answer at or above the objective floor. A
consistency release with no schema change: the money ceiling covers sums, commerce integers are
held to the same exact range, the measure grammar is finished, and `unpacked_items` reads in one
order. Every 1.11.0 request whose containers do not cost past the ceiling in all and whose
measures are not padded with a non-ASCII space is still valid, and the 1.11.0 API compiles
unchanged. Check the behaviour changes under *Changed*.

### Changed

- **The money ceiling covers sums.** Take the dearest containers a request can open, as many as
  it has items and no more of a type than its `quantity`: their cost (`cost_minor`, or the price
  of a box cut to measure) must come to at most 9007199254740991 minor units in all, and the top
  brackets of their rate tables must bill at most that in all. Otherwise the request is
  `invalid_request` / `above_maximum` at `/containers`, on the JSON path and when it is built
  from domain objects.
- **Commerce integers are held to plus or minus 2^53 - 1.** An integer outside that range in a
  quote, policy or catalog request or document is refused at its path with
  `expected an exact integer`. A tariff zone in that path is quoted, as in
  `cost_per_dimensional_kg_minor['zone-a']`.
- **The measure grammar is finished.** Only the six ASCII spaces (space, tab, line feed,
  vertical tab, form feed and carriage return) are trimmed from a measure: one padded with
  U+00A0 or another non-ASCII space is `wrong_type`, a form feed is now trimmed, and a NUL is no
  longer trimmed. Inside the trimmed text U+00A0 still reads as a space. A unit code reads the
  Kelvin sign as `k`, so `"1 \u212Ag"` is one kilogram, as in the other engines. A negative
  measure whose ticks round to zero is zero, and one that rounds below zero is
  `negative_measure`; a fraction too long for a `long` is read exactly against the whole unit.
- **`unpacked_items` follows request order,** then the instance number within an item, in the
  answer and in every alternative, where 1.11.0 listed them in the order the search gave up on
  them.

### Performance

- **The safe removal order and the route removal check run in O(n^2 * d)** for n placements
  and d exit directions, where they rescanned every remaining placement after each removal in
  O(n^3 * d). The orders and verdicts are unchanged.

## [1.11.0]

Corresponds to Packvium 1.11.0. Python, PHP, Java, .NET and Go return identical results at the
same version; Rust and JavaScript return a valid answer at or above the objective floor. Gusseted
bags may have a bottom gusset and stand up as pouches, and `shipping_cost` and
`lowest_landed_cost` state a certified bound. Money is held to one ceiling, measures to one
grammar and a convex hull to 32 vertices, and every ordering is the same in every language.
Every 1.10.0 request that uses neither an amount past the ceiling nor a spelling only one engine
read is still valid, and the 1.10.0 API compiles unchanged. Check the behaviour changes under
*Changed*.

### Added

- **Bottom gussets and standing pouches.** A gusseted bag may declare `bottomGussetDepth` K
  (`deformable_boundary.bottom_gusset_depth`), at most twice its length, alone or beside
  `sideGussetDepth`, and then admits a load whose length plus thickness, doubled, is at most
  twice the flat length plus K. `bagOrientation("standing")` (`orientation: "standing"`) packs the
  bag upright in a width by thickness by length frame and needs a bottom gusset;
  `inner_dimensions` still reports the bag as declared. `ResultValidator` checks both loops.
- **Certified bounds for `shipping_cost` and `lowest_landed_cost`.** Each states
  `optimality.lower_bound` and the gap: the billed weight from each opened container's tare and
  dimensional weight and the lightest items it must carry, and the landed charge from the
  cheapest brackets those weights can fall in. `ResultValidator` recomputes both.
- **`examples/Checkout.java` and `examples/Fulfilment.java`:** a cart mapped onto a request and
  read back as parcels, and an order taken from a policy decision through packing and
  validation to a priced parcel.
- `Length.exactTicks`, the tick count of a length past a `long`, and `PythonRepr.str`, the text the
  reference engine prints for a value it could not read.

### Changed

- **One money ceiling, 2^53 - 1 minor units.** A `rate_table` whose top bracket, fuel surcharge
  included, prices above it is `invalid_request` / `above_maximum` at
  `/containers/<n>/rate_table`, and a `Container` built with such a `RateTable` is refused alike.
  A quote refuses the first amount above it, in the order the quote reports its amounts, and a
  plan revision refuses a box cut to measure priced above it.
- **One measure grammar.** An exponent (`1e2`), an underscore (`1_00`), non-ASCII digits, a bare
  `.5` or `5.`, hexadecimal (`0x64`) and a unit word the string form does not know
  (`100 millimeters`) are refused as `wrong_type`. A run of more than 64 significant digits reads
  as 10^64, as in every engine, so a long measure written as a string is refused at once instead
  of in quadratic time.
- **`hull_vertices` holds at most 32 points;** a longer list is `above_maximum`, before any vertex
  is read. A malformed vertex is refused with the same text in every engine, and a hull wider
  than its dimensions names both extents.
- **Orderings no longer depend on the language.** Equally ranked containers open in code-point
  order of their ids, so ids such as `"10"` and `"9"` open `"10"` first. Tied policy rules,
  the unknown keys and forms a policy error lists, the ids `ResultValidator` lists and tariff
  zones follow code-point order too, where 1.10.0 read a numeric-looking id as a number.
- **The reason an item was left unpacked reads no clock,** so it no longer changes with host
  load. Its support check is made once per item type, or once per item when a custom constraint
  or candidate scorer is registered.
- **New refusals.** `invalid_request` for a `bottom_gusset_depth` or `orientation` outside a
  gusseted bag, a standing bag without a bottom gusset, an `orientation` other than `flat` or
  `standing`, and a bottom gusset past twice the length.

## [1.10.0]

Corresponds to Packvium 1.10.0. Python, PHP, Java, .NET and Go return identical results at the
same version; Rust and JavaScript return a valid answer at or above the objective floor. Pallets
may carry an overhanging load, made-to-measure boxes keep a void-fill reserve and survive
replanning, nested packing carries a beam across levels, and three more objectives state a
certified bound. The request gains `currency`, gusseted bags and signed rotations for convex
hulls, and every placement gains `placement_id`. Every earlier answer keeps its placements and
score; a few now report `optimal` / `proven_optimal` where 1.9.0 said `feasible` / `not_proven`,
because their new bound proves them. Check the behaviour changes under *Changed*.

### Added

- **`palletOverhangLimit` (`container.pallet_overhang_limit`).** A load may pass the deck, the
  container's inner dimensions, by the stated length at each end and width at each side. Only
  the deck bears weight: a box on the floor rests on its overlap with the deck, which
  `minimumSupportRatio` and the centre-of-gravity rule judge. A load the deck holds is never
  overhung. The packed pallet reports `achieved_dimensions` and is billed and handed up at the
  larger of its declared footprint and that size. `ResultValidator` checks the deck support and
  the achieved footprint.
- **Made-to-measure boxes keep a void-fill reserve,** cut larger when the tight cut would break
  it. A plan revision that locks into a box the approved plan already cut offers that box as a
  stock container `<type>@<revision>#<n>` at its recorded size, price and tare
  (`PlanRevision.stockCutBoxes`), and `verifyChain` reports `artifact_required` when such a
  revision is checked without its artifact.
- **`new NestedPacker(levelBeamWidth)`** keeps the K best chains from one level to the next;
  K = 1, the default, is the greedy chain answer for answer.
- **Certified bounds for `maximum_value`, `open_dimension_height` and `maximum_volume`.** Each
  states `optimality.lower_bound` and the gap, with its own key in its own score position, and
  `ResultValidator` recomputes it. A bound past 2^53 - 1 is withheld.
- **`currency`:** an optional ISO 4217 code on the request and on each `rate_table`, echoed on
  the result and every alternative and never scored. `ResultValidator` reports
  `currency_mismatch` for a result in another currency.
- **Gusseted bags:** `deformableBoundary("gusseted_bag")` with `sideGussetDepth` G admits a load
  whose width plus thickness is at most the flat width plus G.
- **`placement_id` on every placement:** the RFC 8785 canonical JSON of
  `[container id, x, y, z, item_type, orientation]`, derived alike in every engine
  (`PlacementId.of`). Fixed placements, revision events, execution plans and operator locks may
  quote it; `ResultValidator` recomputes it.
- **The 24 proper rotations for convex hulls:** signed codes such as `-L-W+H` in
  `allowedRotations`, results, fixed placements and revision events. The default stays the six
  legacy codes.

### Changed

- **`units` refuses every key but `length`.** `{"length": "cm", "weight": "kg"}` used to read
  bare weights as grams; it is now `invalid_request` / `not_allowed` at `/units/weight`.
- **A result without `placement_id` no longer validates.** Every placement must carry it, so
  `ResultValidator` reports `placement_id_mismatch` on a result an engine before 1.10.0
  produced. Pack it again, or validate it with the 1.9.0 validator.
- **Operator locks resolve by `placement_id`.** A lock read from a plan carries the placement's
  id and is checked by it, no longer by `container_index`, the container's position in a
  result's emitted order, which the contract does not fix.
- **Artifact exports refuse an integer past 2^53 - 1** with `number_out_of_range` instead of
  writing its exact decimal, which an engine that parsed the artifact in JavaScript cannot
  reproduce.
- **New refusals.** `invalid_request` for: a `rate_table` currency other than the request's, or
  one stated when the request states none; a signed rotation on an item that is not a convex
  hull; an `allowed_rotations` list that `keep_upright` leaves empty, at
  `/items/N/allowed_rotations`; a `side_gusset_depth` without a gusseted bag; and a pallet
  overhang beside a flat bag. `invalid_fixed_placement` for a fixed placement whose
  `placement_id` names another placement. `unsupported_feature` for a pallet overhang beside access directions, axles, obstacles, a
  void-fill reserve, a made-to-measure cut or any `stop_index`. A nested beam width below 1 is
  an `IllegalArgumentException`.

## [1.9.0]

Corresponds to Packvium 1.9.0. Python, PHP, Java, .NET and Go return identical results at the
same version; Rust and JavaScript return a valid answer at or above the objective floor. No
request or result field changes. The request is held to one admission ceiling with a pointer for
every refusal, and `ResultValidator` judges stacking as the engines stack; check the behaviour
changes under *Changed*.

### Changed

- **One admission ceiling.** A length past 2^53 - 1 ticks, or a box whose sides enclose more
  than 10^30 cubic ticks, is `invalid_request` / `above_maximum` at its pointer. A weight is at
  most 2^63 - 1 ticks, and so is every item's weight times its quantity plus the heaviest tare,
  refused at `/items`; a weight written as a JSON number past 2^53 - 1 is `invalid_value` (write
  it as a string). The same rules hold for a request built from objects.
- **A side that reads as zero ticks is `invalid_value` / `must be positive`** at that side's
  pointer, where 1.8.0 refused it with an empty field; a made-to-measure `minimum` and
  `increment` keep their own rule for zero.
- **An obstacle box outside its container `lies outside inner_dimensions`** at that box's
  pointer, and each of its `additional_boxes` is checked like every other measure. An absent or
  null `origin` or coordinate is 0; 1.8.0 refused a null coordinate.
- **`ResultValidator` checks the whole stack's load and the centroid.** `max_top_load` is held
  against everything an item bears, an item on several bearers sharing its weight by contact
  area, and `top_load_exceeded` names the overloaded bearer; the rule that held that item's whole
  weight against every bearer is gone, so a deck on piers every engine returns is now valid.
  Under a support ratio above 0, an item resting on at most half its base with its centroid
  outside the contact hull is `centre_of_gravity_unsupported`.
- **A compressible item bears its load on its own footprint.** Under a clearance the crush check
  and the occupied volume take the item's own footprint and height, not its envelope's, in the
  engine and in `ResultValidator`.
- **Nesting under a clearance shares the items' own overlap, and a deep column nests in pairs.**
  Two nested copies overlap by the nesting height less twice the clearance, over their own
  footprint; a column whose nesting is more than half its height stacks in pairs.
- **A plan beam compares every container type:** a `container_plan_beam_width` above 1 runs at
  least width times the number of types trials, whatever `container_plan_node_limit` says.
- **The late-type neighbourhood starts share one start's slice of the clock.** With T of them,
  each weighs 1 and every other start T, so many item types no longer shrink every other start's
  share of `time_limit_ms` when it binds. An effort budget is unaffected.
- **Requests at kilometre scale are answered exactly.** Areas, volumes and capacities past 64
  bits no longer overflow, and `support_ratio` and `volume_utilization` are the correctly rounded
  quotient of the exact integers.
- **Policies compare JSON objects by content.** `equals` ignores an object's key order, and `in`
  and `not_in` over an object ask whether the text names one of its keys. A negative
  `resolved_at` in a catalog-version request is refused, `cannot be negative`.

### Fixed

- A measure whose digits pass 64 bits but whose tick count does not, such as a vast fraction
  naming a short length, is read exactly instead of refused.
- Tariff and carrier histories are keyed so that no two `(carrier, service)` pairs can collide,
  whatever characters their ids hold.

## [1.8.0]

Corresponds to Packvium 1.8.0. Python, PHP, Java, .NET and Go return identical results at the
same version; Rust and JavaScript return a valid answer at or above the objective floor. The
result gains `optimality.lower_bound` and the gap; no request field changes. Check the behaviour
changes under *Changed*.

### Added

- **The optimality lower bound and the gap.** Under the `default` and `lowest_cost` objectives,
  each result and each entry in `alternatives` carries `optimality.lower_bound`, in the result's
  own score order, through the first position the result misses, and on that position
  `gap_key`, `absolute_gap` and an unreduced `relative_gap` (absent where that bound is zero). A
  bound without a gap proves that no packing obeying the request's rules scores better on that
  objective. The bound is computed once per pack from the request alone, over every instance,
  fixed placements included, before the first solver runs, in O(n log n + c log c) for n
  instances and c container types. It is withheld, and the pack still answers, for any other
  objective, a custom `SolutionScorer`, a `made_to_measure` container, or a request whose sums
  pass the declared ceiling. In the typed API the fields are the attributes of
  `PackingResult.optimality()`.
- **`ResultValidator` checks the bound.** It recomputes the lower bound from the request with
  its own copy of the formulas and reports `optimality_bound_mismatch`,
  `optimality_gap_mismatch`, `score_below_bound` and `unproven_optimality_claim`. A result
  without `lower_bound` stays valid.

### Changed

- **`optimal` comes only from attaining the bound.** A complete result whose score attains its
  `lower_bound` now reports `status: optimal` and `optimality.code: proven_optimal` where 1.7.0
  reported `feasible` / `not_proven`; an exhaustive `exact_small` search alone no longer makes a
  result `optimal`, and `RawSolution.exhaustive` is only a hint for custom scorers. **A consumer
  that treats only `feasible` as success must also accept `optimal`.** `ResultValidator` accepts
  `status: optimal` only for a complete result that attains the recomputed bound.
- **An effort budget names a stop and no longer slices the clock.** `effort_limit_reached`, the
  `effort_limit` termination code and a start's `truncated` now mean the budget refused work the
  search still had: a start that finishes on exactly its budget is `complete`, and no
  `algorithm.metrics` counter ends above its limit. Under an `effort_budget` every start may use
  all of what is left of `time_limit_ms`, which is only the request's fuse: when it fires it
  sets `time_limit_reached` for the whole portfolio. Read `termination.any_start_truncated` when
  an answer must not depend on the budget.
- **A boolean request field takes only `true`, `false` or `null`.** `keep_upright`, `stackable`,
  `must_be_on_floor` and `configuration.require_placement_coordinates` with any other value are
  refused as `invalid_request` / `wrong_type`, `must be a boolean`, at their JSON Pointer.
  `ResultValidator` refuses such a request as `MalformedResult` (`CONTRACT`) naming the field,
  and reads `null` as the default.
- **Null units are the default.** `units.length: null` is millimetres (1.7.0 refused it), and
  `output.length_unit: null` and `output.weight_unit: null` are the defaults. A non-object
  `units` is `wrong_type` and a `units.length` outside its list is `invalid_unit`, also in
  `Locks.resolveWithLocks`, before any item is read. `ResultValidator` reads `units: null` and
  `units.length: null` as millimetres, and refuses a non-object `units` or an unknown
  `units.length` as `CONTRACT`. A null unit given to `Length` or `Weight` is refused as
  `invalid_unit` rather than failing.
- The two-axle check sums the placed load once per search state and adds each candidate with
  constant exact arithmetic, instead of rebuilding and re-summing the load per candidate.
  Answers and counters are unchanged.

### Fixed

- **`solvers: ["homogeneous_blocks"]` packs under `fast` and `balanced`.** The named solver read
  those profiles' node limit of one and stopped before its first block, placing nothing; it now
  carries the 100 000-node bound the added block start already had. A
  `container_plan_node_limit` stop is no longer reported as `time_limit`: only the deadline or
  the effort budget marks a block answer as stopped.

## [1.7.0]

Corresponds to Packvium 1.7.0. Python, PHP, Java, .NET and Go return identical results at the
same version; Rust and JavaScript return a valid answer at or above the objective floor. No
request or result field changes; check the behaviour changes under *Changed*.

### Added

- The reference result validator: `com.packvium.validation.ResultValidator.validate(request,
  result)` judges any Packvium result against its request from the two JSON documents alone
  (decoded, or as text) and returns `ResultIssue`s with the same codes and details, in the same
  order, that every Packvium package returns. A result whose shape breaks the contract is refused
  with `MalformedResult`, of kind `CONTRACT` or `SHAPE`. It shares no code with the engine; the
  engine's own post-solve check is unchanged.
- `com.packvium.support.ObjectRefusal`, the `InvalidRequestException` a model throws when it
  refuses a value on its own: it carries the request format's reason (`below_minimum`,
  `invalid_value`, `not_allowed`, ...) and an empty field.

### Changed

- `quality` looks ahead in the homogeneous-block solver: each round completes its 4 leading
  blocks greedily on a copy and commits the one whose completion ranks best, within a budget of
  64 times `container_plan_node_limit` lattice nodes. The answer is never worse than the greedy
  pass, and **a `quality` answer can differ from Java 1.6.0**; `fast` and `balanced` are
  unchanged. Under a tight effort budget the block solver can now report `truncated` /
  `effort_limit` where 1.6.0 reported it complete.
- `Packer.pack` checks a request built from objects with the JSON request rules first, so it is
  refused with the reason and JSON Pointer the same request as JSON gets: a quantity past
  2^53 - 1 is `above_maximum` at `/items/0/quantity`. A `FixedPlacement` with a
  `containerInstance` below 1 is now refused by `pack` as `invalid_fixed_placement`, not by its
  constructor. Model constructors throw `ObjectRefusal` (still an `IllegalArgumentException`) with
  the text they threw before.
- Every value outside a closed list -- `allowed_rotations`, `shape_type`, `ground_contact_rule`,
  `configuration.solvers`, and the output and dimensional-weight units -- is refused as
  `invalid_request` / `not_allowed` at its JSON Pointer. **`ticks` is no longer accepted as an
  output unit**, and a `solvers` value that is not a list is `wrong_type`.
- A `nesting_height` not below the item's own height is refused as `invalid_value` at its
  pointer. Without an `output` block the result is written in the request's `units.length`
  spelt as its output code (`"Inches"` writes `in`, `tick` writes `mm`).
- A boolean is never a measure, also as a measure object's `value`: it is `wrong_type`.
- A `covered` ground-contact rule counts only supporters that share area with the item's base;
  a neighbour touching a corner along an edge no longer covers it.
- A route-order refusal names the first violator in index order, and an axle container no longer
  scans the same candidate point twice, so effort counters on axle requests can be lower than in
  1.6.0.
- A negative `seed` shuffles the multi-start orders as the other engines do.
- Refusal texts now read as the other engines': `placement.orientation must be one of [...]`
  for a plan revision or a fixed placement, `the front axle must be strictly nearer ...`, and
  `invalid decimal or fraction: ...`.

### Fixed

- The support walk over a tall stack and the cycle check of a loading-dependency graph are
  iterative, so neither depth depends on the stack's height.
- The homogeneous-block solver breaks a tie between two equal packings by comparing their
  placements field by field, as the other engines do, not by a joined string.

## [1.6.0]

Corresponds to Packvium 1.6.0. Python, PHP, Java, .NET and Go return identical results at the
same version; Rust and JavaScript return a valid answer at or above the objective floor. A
request that uses none of the new fields keeps its meaning; `fast` and `balanced` may now answer
better (see *Changed*).

### Added

- Made-to-measure containers: `Container.Builder.madeToMeasure(new MadeToMeasure(minimum,
  increment, costPerSquareMetreMinor, tarePerSquareMetre, outerAllowance))`, and
  `container.made_to_measure` in JSON. The declared inner dimensions are the largest box the
  machine cuts. Each trial packs into up to four envelopes derived from the items, smallest
  first, and the packed container is the box that ships, its size rounded up onto the machine
  grid and priced and weighed by its board. The result reports `achieved_dimensions` and
  `made_to_measure.{cost_minor, tare_weight}`. Axles, obstacles, a void-fill reserve and fixed
  placements in such a container are refused as `unsupported_feature`.
- Flat bags: `Container.Builder.deformableBoundary("flat_bag")`, and
  `container.deformable_boundary: {"kind": "flat_bag"}`. A packing is admitted only when length
  plus thickness and width plus thickness of the load fit the bag; dimensional weight is billed
  from the load's `achieved_dimensions`.
- Stacking groups: `Item.Builder.stackingGroup(...)` and `acceptsStackingGroups(...)`, and
  `item.stacking_group` and `item.accepts_stacking_groups`. An item may rest directly on another
  only when the lower one accepts its group; an item with no group rests on no constrained one,
  and `stackable(false)` still wins. A refusal is `stacking_group_incompatible`.
- The `maximum_volume` objective (`MaximumVolumeSolutionScorer`): the share of the requested
  volume left behind ranks ahead of the number of pieces. The beam, block, exact and plan
  searches rank their partial states the same way.
- A result whose placements rest on nothing above the floor ends its `warnings`, and each
  alternative's, with `unsupported_placements: N placement(s) rest on nothing above the
  container floor; set configuration.minimum_support_ratio above 0 to require support`. No
  answer changes.

### Changed

- `fast` and `balanced` try the homogeneous-block solver as one more start on multi-type loads,
  capped at 100 000 lattice nodes, and keep its answer only when it is strictly better than
  every start of their own by the request's objective. Answers can therefore change, never for
  the worse.
- An unpacked item that a fresh container would take, but none is left, reports
  `container_inventory_exhausted`; one that overloads an axle wherever it stands alone reports
  `axle_overloaded`. Both used to fall back to `no_feasible_placement`.
- `quality` tries, for each item type, the best order with that type packed last, and then
  refines the best order with the beam. When one of those type-last orders wins, the refinement
  now keeps up to 4 candidates per item and up to 4 container plans, instead of the single
  candidate it used in 1.5.0, which only repeated the order it was given.
- In `quality`, the beam's bound on what still fits and the estimate of how many containers a
  plan still needs count a `convex_hull` item by the volume of its own solid, not by its box, so
  two wedges that share a crate are no longer assumed to need room for two boxes.
- Because of both changes, **a `quality` answer can differ from Java 1.5.0**.

## [1.5.0]

Answers every request the way Packvium 1.5.0 does in the other languages, checked byte for
byte against the 1.5.0 conformance corpus.

### Added

- Weight rebalancing: `WeightRebalancer.rebalance(request, containers, unpacked, config)` is
  an opt-in pass over a finished packing. It moves one item at a time from the heaviest
  container to a lighter one, and keeps a move only when the item finds a real place, the
  payload spread strictly narrows and the whole packing still passes the independent
  validator. It never adds a container, drops an item or moves a fixed one, and under
  `lowest_landed_cost` it refuses what `Packer` refuses.
- `OperationalArtifact.replayLevel(result)`: the replay promise an artifact of a result would
  make, `exact` or `not_guaranteed`, without building the artifact.
- Examples: `Errors.java`, `Extensions.java`, `FixedPlacements.java`, `Limits.java`,
  `Rebalancing.java`, `Reproducibility.java` and `Trucking.java`.

### Changed

- A misspelt `configuration` or `effort_budget` key, such as `profile` for `solver_profile`, is
  refused with reason `not_allowed` and the key's pointer (`/configuration/profile`) instead of
  being ignored, and so is `parallel`. An unknown `objective` or access direction is
  `not_allowed` at its pointer.
- A fractional float as a measure object's `value` is refused, as a bare one already was.
- A refused fixed placement or placement point with an extra field says `cannot carry`.
- The `Serialization` and `Execution` examples send `solver_profile` and `alternatives`, the
  field names the schema declares.

### Fixed

- The `quality` portfolio runs the starts the canonical Python engine runs: every start
  greedy, then for each item type the best greedy order with that type packed last, then one
  beam refinement of the best order. Java 1.4.0 ran PHP's portfolio, which refined the first
  two orders instead, so **`quality` answers can differ from published 1.4.0**, in the chosen
  start, `termination.starts` and sometimes the packing itself; they now equal Python's.
- The homogeneous-block solver no longer reports full support for a block set on a smaller
  one: each member of a block's bottom layer reports the share of its base that rests on
  something. It now leaves a request that sets `minimum_support_ratio`, and compressible or
  convex-hull items, to the per-item search.
- A `null` access direction is refused as `not_allowed` instead of failing with an internal
  error.
- `configuration.seed` is read as the other engines read it: `true` and `false` are 1 and 0, a
  float truncates, and a numeric string such as `"-1"` is parsed; anything else is refused with
  the reference's message. `configuration.solvers` given as an object reads its keys, and a
  number or boolean is refused as not iterable. An unknown solver name is refused with the
  reference's message.
- Scaling the most negative 64-bit tick count is refused as out of range instead of failing
  with an `ArithmeticException`.

### Performance

- The collision index keeps up to 64 query answers between insertions, the beam skips
  candidates that cannot beat the incumbent and reads its future bound from prefix sums, and
  the maximal-space containment check stops at the first space that starts higher. Results
  are unchanged on every fixture.

## [1.4.0]

Answers every request the way Packvium 1.4.0 does in the other languages, checked byte for
byte against the 1.4.0 conformance corpus.

### Added

- Fixed placements: a request's `fixed_placements` (and `Packer.pack(items, containers,
  fixedPlacements)`) names items already in a known place by container type, instance and
  origin. They take the first instances of their type, their containers open first and are
  kept, and the solve packs around them with their weight, support and top load counted.
  They come back with `"fixed": true`, and the independent validator refuses an answer that
  drops, moves or invents one. A set that is not the schema's shape or cannot hold on its own
  is refused before any search with `FixedPlacementException` (`invalid_fixed_placement`).
- Structured request errors: `InvalidRequestException`, an `IllegalArgumentException` with
  `errorCode()` `invalid_request`, a `reason()` from a closed set and the RFC 6901 `field()`
  of the bad value, and the message every engine prints, such as
  `invalid_request: /items/0/quantity: must be at least 1`.
- Plan revisions: `com.packvium.revisions.PlanRevision` builds `packvium-plan-revision/v1`
  documents (`root`, `derive`, `applyEvents`), audits a chain (`verifyChain`) and names a
  document by `digest`, the SHA-256 of its RFC 8785 bytes. The bytes are the same in every
  engine. `RevisionOutcomes` records a revision's events in an `OutcomeLedger`, with the new
  `item_missing` and `placement_verified` event types.
- An `examples/Revisions.java` example.

### Changed

- Every schema minimum is enforced: a quantity or limit below its floor, a negative length or
  weight, `max_containers` below 1 and an effort limit below 1 are refused instead of
  answered. `PackingConfig`, `EffortBudget` and `Container` refuse the same values when built
  in code.
- An integral float, such as `100.0` for a length or `2.0` for a quantity, is read as the
  integer it is, as JavaScript cannot send anything else.
- Containers are numbered per type from 1 on the container-plan beam (`quality`), as on every
  other path and in every engine.
- A refusal that quotes an out-of-range float spells it as the reference does (`1e+300`).
- A request the model cannot be built from is refused with the reference's own text, the one
  spelling every engine prints: domain, unit and configuration messages are lower-case as in
  Python (`item id is required`, `all dimensions must be positive`), an obstacle without an
  `id` or a rate table without one of its lists names the missing key (`'id'`), a list or
  object in a tag set is `unhashable type`, and a `null` obstacle coordinate or length unit is
  refused instead of read as the default.
- A negative length or weight is refused as negative however large it is, instead of as an
  unreadable measure once past the 64-bit tick range.
- An artifact whose position tick is past 64 bits is refused as `number_out_of_range`, as in
  the other engines, instead of `invalid_plan_input`.
- The beam search sorts the remaining items' volumes and weights once per batch instead of
  once per node. Results are unchanged.

## [1.3.0]

Answers every request the way Packvium 1.3.0 does in the other languages, checked byte for
byte against the 1.3.0 conformance corpus.

### Added

- Operational artifacts: `com.packvium.artifacts.OperationalArtifact.build(request, result,
  loadingOrders)` wraps the execution plan unchanged in one document a warehouse or
  transport system can act on without an engine: the request itself, the catalog versions
  and the solver's deterministic settings, tick geometry for every placement, and a work
  order that copies the result's own display values. `provenance.replay` says `exact` only
  when the search finished inside its time limit. `fromJson` and `parse` read JSON text.
- Exports: `ArtifactExports.json` (the canonical form), `csv` (RFC 4180, a row per step and
  per unplaced item) and `workOrderHtml` (one self-contained page to print, no script or
  external resource). The bytes are the same in every engine. A document the builder or an
  exporter cannot carry the same way everywhere throws `OperationalArtifactException`, whose
  `errorCode()` comes from a closed set.
- `com.packvium.support.CanonicalJson`, the RFC 8785 writer behind both, and an
  `examples/Artifacts.java` example.

### Changed

- `Plan.canonicalJson` is RFC 8785, shared with the artifact. Every plan the 1.2.0 corpus
  produces keeps its bytes; a plan holding a float or a key outside the Basic Multilingual
  Plane now matches the other engines, and a number beyond 2^53 - 1 is refused.
- Floats are written with their shortest round-trip digits on every supported JDK. The
  1.2.0 spelling could write 17 digits where 16 suffice, for a few doubles just above a power
  of two.
- The execution plan carries a score as the result holds it, as the Python adapter does,
  instead of casting each entry to an integer. A fractional score is no longer truncated: the
  work order refuses it as `invalid_value`, and comparing it with an alternative's score is
  refused. A position tick is read as Python's `int()` reads it, so `true` is 1 and `" 7 "` is
  7. Every plan the corpus produces keeps its bytes.
- A pinned catalog version and a pinned tariff version are found by position instead of by
  scanning the history, and a two-axis Pareto report sorts once instead of comparing every
  pair of candidates. Results are unchanged.

## [1.2.0]

Answers every request the way Packvium 1.2.0 does in the other languages, checked byte for
byte against the 1.2.0 conformance corpus.

### Added

- Execution plans: `com.packvium.execution.Plan.build(request, result)` turns a validated
  result into a plan an operator can follow. Solver facts are kept apart from display text,
  every sentence names the result fields it cites, a loading order appears only when you
  pass one in, and a runner-up is described by the first score axis where it differs.
  `Plan.canonicalJson` is the byte-stable form, identical to the other engines' for the same
  result. The plan calls no solver and no validator. A result it cannot describe throws
  `ExecutionPlanException`.
- Operator locks: `com.packvium.locks.Locks.locksFromPlan` reads a lock straight from a
  plan's placement reference, and `Locks.resolveWithLocks(request, locks)` re-solves with it
  applied as an ordinary placement constraint, beside the approved result rather than over
  it. A lock can only forbid alternatives to itself, so it never yields a placement the
  engine would otherwise refuse. A lock the solve cannot honour comes back in
  `LockedResolve.missing()` with a valid result; a lock set that contradicts itself
  (overlapping locks, a placement locked twice, an item type the request lacks) throws
  `LockSetError` before anything is solved.
- `RequestPacker.pack(request, extensions)`: caller extensions are added to the
  constraints the request's own policy compiles into, never substituted for them.
- Scenario comparison: `com.packvium.simulation.Simulation` runs an order corpus under a
  `ScenarioVersionPin` through your own evaluator and compares two scenarios order by order,
  as a Pareto report per order (`com.packvium.pareto.Pareto`) rather than one blended number.
- Recommendations: `com.packvium.recommendations.Recommendations.propose` builds a proposal
  from paired evidence only, and returns an empty `Optional` when the cohort is below the
  thresholds you set. `approve`, `approveCatalog` and `approvePolicy` are the only routes to
  a published change.
- Outcome ledger: `com.packvium.outcomes.OutcomeLedger` records what happened to each
  shipment, append-only, with idempotent duplicate delivery, corrections that supersede
  rather than overwrite, a closed field vocabulary per event type, and `viewAsOf` for what
  was known at a past instant.
- Holdout replay: `com.packvium.holdout.Holdout.evaluateOnHistory` scores a recommendation
  on decisions it was not derived from, split by time. It refuses a recommendation that
  cites a held-out decision, runs your independent validator on both arms before comparing
  anything, and reports realised damage, returns, repacks and overrides against the carton
  that actually shipped.
- `PackingConfig.balanced(long timeLimitMs)`.
- Two examples: `examples/Execution.java`, which ends with an operator pinning a box, and
  `examples/Intelligence.java`, which proves a carton change before it is published.

### Changed

- The examples pass a 60-second `time_limit_ms` as a safety fuse, so a busy machine cannot
  change their answers.
- The README is now a user guide, with a section and a short snippet for every
  capability. The test suite compiles every snippet, so the guide cannot drift from the API.
- Candidate selection keeps only the best few candidates while it searches, top-load checks
  reuse the stacking order of the placements already made, and the grid solver checks
  whether items are alike once per distinct item rather than once per unit. Results are
  unchanged.

## [1.1.0]

Answers every request the way Packvium 1.1.0 does in the other languages, checked byte for
byte against the 1.1.0 conformance corpus.

### Added

- Container doors: `container.access_directions` (and `Container.Builder.accessDirections`)
  names the walls a container is unloaded through, out of `+x -x +y -y +z -z`. With delivery
  stops, an item due earlier is never walled away from every door by one due later. Without
  the field nothing changes.

### Changed

- `container.pallet_overhang_limit` is reserved and refused with `unsupported_feature` until
  an engine implements it.
- Candidate search skips rules that cannot apply to the item being placed, and the spatial
  index answers wall and floor projections from its grid. Results are unchanged.

## [1.0.0]

First release of Packvium for Java. It is a full Java reimplementation that answers every
request the way Packvium 1.0.0 does in the other languages, checked byte for byte against
the 1.0.0 conformance corpus: 396 packing fixtures, the refusal cases and 55 commerce cases.

### Added

- `Packer` with the fast, balanced, quality and exact-small profiles, all six objectives,
  multi-container and nested packing, and an independent validator for every result.
- Exact lengths and weights (`Length`, `Weight`, `Dimensions.mm`, `Dimensions.inches`) with
  no floating point in geometry.
- The JSON request and result contract (`RequestPacker`, `ResultEncoder`) and a command-line
  entry point: `java -jar packvium-1.0.0.jar < request.json`.
- `com.packvium.commerce.Api`: quotes, eligibility policy and catalog versions.
- Eight runnable examples under `examples/`, each checked by the test suite.

Requires Java 17 or newer. No runtime dependencies.
