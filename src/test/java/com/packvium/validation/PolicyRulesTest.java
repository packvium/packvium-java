package com.packvium.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.packvium.serialization.JsonReader;
import java.util.List;
import org.junit.jupiter.api.Test;

class PolicyRulesTest {
    private static final String REQUEST = """
            {"policy":{"as_of":10,"shipment":{"customer":"acme"},"rules":[
              {"id":"b","version":1,"effective_at":0,"priority":1,"require_container_tag":{"item_tag":"x","container_tag":"cold"}},
              {"id":"a","version":1,"effective_at":0,"priority":1,"require_container_tag":{"item_tag":"x","container_tag":"cold"}},
              {"id":"c","version":1,"effective_at":0,"priority":5,"applies_to":"acme","limit_tag_per_container":{"tag":"x","max":1}},
              {"id":"d","version":true,"effective_at":0,"priority":9,"limit_tag_per_container":{"tag":"x","max":1}},
              {"id":"e","version":1,"effective_at":0,"priority":9,"applies_to":{"customer":"acme"},"limit_tag_per_container":{"tag":"x","max":1}},
              {"id":"f","version":1,"effective_at":0,"priority":0,"applies_to":{"customer":"other"},"limit_tag_per_container":{"tag":"x","max":1}}
            ]}}
            """;

    @Test
    void skipsUnreadableAndInapplicableRulesThenOrdersByPriorityAndCodePoint() {
        assertEquals(List.of("e", "a", "b"), ids(PolicyRules.resolve(JsonReader.parse(REQUEST))));
    }

    @Test
    void participatesNoRuleWithoutReadableAsOf() {
        String request = REQUEST.replace("\"as_of\":10", "\"as_of\":\"10\"");
        assertEquals(List.of(), PolicyRules.resolve(JsonReader.parse(request)));
    }

    private static List<String> ids(List<Object> rules) {
        return rules.stream().map(rule -> Json.text(Json.get(rule, "id"), "id")).toList();
    }
}
