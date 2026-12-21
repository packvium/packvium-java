package com.packvium.validation;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/**
 * One container's contents against each participating policy rule (docs/POLICY-RULES.md). A rule
 * the container breaks is one {@code policy_rule_broken} issue, in citation order.
 */
final class PolicyCheck {
    private PolicyCheck() {
    }

    /** The issues for one packed container. O(rules * placements). */
    static void check(Object packed, ContainerSpec spec, Ordered<ItemSpec> items, List<Object> rules,
            List<ResultIssue> issues) {
        if (rules.isEmpty()) {
            return;
        }
        List<Set<String>> tagSets = placementTags(packed, items);
        String containerId = PyFormat.str(Json.at(packed, "id"));
        for (Object rule : rules) {
            String why = broken(rule, tagSets, spec.tags());
            if (why != null) {
                issues.add(new ResultIssue("policy_rule_broken",
                        containerId + ": " + ruleName(rule) + ": " + why));
            }
        }
    }

    /** The tags of each placement's item; an item type the request does not declare carries none. */
    private static List<Set<String>> placementTags(Object packed, Ordered<ItemSpec> items) {
        List<Set<String>> tagSets = new ArrayList<>();
        for (Object placement : Json.items(Json.at(packed, "placements"), "placements")) {
            ItemSpec item = items.get(Json.at(placement, "item_type"));
            tagSets.add(item == null ? Set.of() : item.tags());
        }
        return tagSets;
    }

    private static String ruleName(Object rule) {
        return PyFormat.str(Json.at(rule, "id")) + "@" + PyFormat.str(Json.at(rule, "version"));
    }

    /** Why the container's tag sets break the rule, or null when they keep it. */
    private static String broken(Object rule, List<Set<String>> tagSets, Set<String> containerTags) {
        if (Json.has(rule, "require_container_tag")) {
            return brokenContainerTag(Json.at(rule, "require_container_tag"), tagSets, containerTags);
        }
        if (Json.has(rule, "separate_tags")) {
            return brokenSeparation(Json.at(rule, "separate_tags"), tagSets);
        }
        return brokenLimit(Json.at(rule, "limit_tag_per_container"), tagSets);
    }

    private static String brokenContainerTag(Object form, List<Set<String>> tagSets, Set<String> containerTags) {
        String itemTag = Json.text(Json.at(form, "item_tag"), "item_tag");
        String containerTag = Json.text(Json.at(form, "container_tag"), "container_tag");
        long holding = count(tagSets, itemTag);
        if (holding == 0 || containerTags.contains(containerTag)) {
            return null;
        }
        return holding + " item(s) tagged " + itemTag + " in a container not tagged " + containerTag;
    }

    /** Two different items, one carrying each tag. An item carrying both is not a pair with itself. */
    private static String brokenSeparation(Object form, List<Set<String>> tagSets) {
        String tag = Json.text(Json.at(form, "tag"), "tag");
        String fromTag = Json.text(Json.at(form, "from_tag"), "from_tag");
        long tagged = count(tagSets, tag);
        long fromTagged = count(tagSets, fromTag);
        long both = count(tagSets, tag, fromTag);
        return tagged * fromTagged - both > 0 ? tag + " shares a container with " + fromTag : null;
    }

    private static String brokenLimit(Object form, List<Set<String>> tagSets) {
        String tag = Json.text(Json.at(form, "tag"), "tag");
        BigInteger limit = Json.strictInt(Json.at(form, "max"));
        long count = count(tagSets, tag);
        return BigInteger.valueOf(count).compareTo(limit) > 0
                ? count + " item(s) tagged " + tag + " > max " + limit
                : null;
    }

    /** The placements whose item carries every one of the tags. */
    private static long count(List<Set<String>> tagSets, String... tags) {
        return tagSets.stream().filter(carried -> Arrays.stream(tags).allMatch(carried::contains)).count();
    }
}
