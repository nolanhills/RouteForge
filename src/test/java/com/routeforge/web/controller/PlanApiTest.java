package com.routeforge.web.controller;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.UUID;

import static org.hamcrest.Matchers.hasItem;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:routeforge-api",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@AutoConfigureMockMvc
class PlanApiTest {
    private static final String CREATE = """
            {
              "name": "Morning route",
              "depot": {"address": "1 Depot Road"},
              "drivers": [{"name": "Lee"}, {"name": "Lee"}],
              "stops": [
                {"location": {"address": "7 Main Street"}, "label": "First"},
                {"location": {"address": "9 Elm Street"}, "label": "Second"}
              ]
            }
            """;
    private static final String ROOT = "/api/plans";
    @Autowired
    private MockMvc mvc;

    @Test
    void createsListsRetrievesAndDeletesAPlan() throws Exception {
        String body = create();
        String id = JsonPath.read(body, "$.id");
        mvc.perform(get(ROOT)).andExpect(status().isOk()).andExpect(jsonPath("$[*].id", hasItem(id)));
        mvc.perform(get(ROOT + "/{id}", id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.depot.address").value("1 Depot Road"))
                .andExpect(jsonPath("$.drivers[1].name").value("Lee"))
                .andExpect(jsonPath("$.stops[0].location.address").value("7 Main Street"));
        mvc.perform(delete(ROOT + "/{id}", id)).andExpect(status().isNoContent());
        mvc.perform(get(ROOT + "/{id}", id)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("plan_not_found"));
    }

    @Test
    void replacesOrderedCollectionsWhileKeepingRetainedIds() throws Exception {
        String body = create();
        String plan = JsonPath.read(body, "$.id");
        String driver = JsonPath.read(body, "$.drivers[1].id");
        String stop = JsonPath.read(body, "$.stops[1].id");
        String update = """
                {
                  "name": "Later route",
                  "depot": {"address": "2 Depot Road"},
                  "drivers": [{"id":"%s","name":"Lee updated"}, {"name":"Pat"}],
                  "stops": [{"id":"%s","location":{"address":"11 Elm Street"}},
                            {"location":{"address":"18 Park Road"}}]
                }
                """.formatted(driver, stop);
        putPlan(plan, update).andExpect(status().isOk())
                .andExpect(jsonPath("$.routingRevision").value(1));
        mvc.perform(get(ROOT + "/{id}", plan)).andExpect(status().isOk())
                .andExpect(jsonPath("$.depot.address").value("2 Depot Road"))
                .andExpect(jsonPath("$.drivers[0].id").value(driver))
                .andExpect(jsonPath("$.drivers[0].name").value("Lee updated"))
                .andExpect(jsonPath("$.drivers[1].name").value("Pat"))
                .andExpect(jsonPath("$.stops[0].id").value(stop))
                .andExpect(jsonPath("$.stops[0].location.address").value("11 Elm Street"))
                .andExpect(jsonPath("$.stops[1].location.address").value("18 Park Road"));
    }

    @Test
    void savesAnEstimatePreservesItOnRenameAndInvalidatesItOnReorder() throws Exception {
        String body = create();
        String id = JsonPath.read(body, "$.id");
        String matrix = matrixFor(body);
        optimize(id, matrix).andExpect(status().isOk())
                .andExpect(jsonPath("$.optimization.matrixSource").value("test matrix"))
                .andExpect(jsonPath("$.optimization.proposed.makespanMillis").value(360000))
                .andExpect(jsonPath("$.optimization.proposed.routes[0].stopIds[0]")
                        .value((String) JsonPath.read(body, "$.stops[0].id")));
        optimize(id, matrix.replace("test matrix", "replacement matrix")).andExpect(status().isOk())
                .andExpect(jsonPath("$.optimization.matrixSource").value("replacement matrix"));

        putPlan(id, editFrom(body, false)).andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Renamed"))
                .andExpect(jsonPath("$.routingRevision").value(0))
                .andExpect(jsonPath("$.optimization.matrixSource").value("replacement matrix"));
        putPlan(id, editFrom(body, true)).andExpect(status().isOk())
                .andExpect(jsonPath("$.routingRevision").value(1))
                .andExpect(jsonPath("$.optimization").doesNotExist());
        mvc.perform(get(ROOT + "/{id}", id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.optimization").doesNotExist())
                .andExpect(jsonPath("$.stops[0].id").value((String) JsonPath.read(body, "$.stops[1].id")));
        optimize(id, matrix).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("stale_matrix"));
    }

    @Test
    void rejectsMalformedFieldsAndDuplicateDestinations() throws Exception {
        mvc.perform(post(ROOT).contentType(MediaType.APPLICATION_JSON).content("{"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("malformed_json"));
        mvc.perform(post(ROOT).contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE.replace("[{\"name\": \"Lee\"}, {\"name\": \"Lee\"}]", "[]")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].field").value("drivers"));
        mvc.perform(post(ROOT).contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE.replace("9 Elm Street", " 7  MAIN STREET ")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value("Duplicate delivery destination: 7  MAIN STREET"));
        mvc.perform(post(ROOT).contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE.replace("\"1 Depot Road\"", "\"1 Depot Road\", \"latitude\": 42")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_input"));
    }

    @Test
    void rejectsInvalidMatricesWithoutReplacingTheSavedEstimate() throws Exception {
        String body = create();
        String id = JsonPath.read(body, "$.id");
        String matrix = matrixFor(body);
        optimize(id, matrix).andExpect(status().isOk());

        optimize(id, matrix.replace("60000", "60000.5"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_input"));
        optimize(id, matrix.replace("\"routingRevision\":0", "\"routingRevision\":0.5"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("malformed_json"));
        optimize(id, matrix.replace("\"" + JsonPath.read(body, "$.stops[1].id") + "\"", "\"" + UUID.randomUUID() + "\""))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_input"));
        optimize(id, matrix.replace(leg(120000), "null"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_fields"));
        mvc.perform(get(ROOT + "/{id}", id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.optimization.proposed.makespanMillis").value(360000));
    }

    @Test
    void rejectsAnEntryIdFromAnotherPlanAndRollsBackTheEdit() throws Exception {
        String original = create();
        String other = create();
        String id = JsonPath.read(original, "$.id");
        String update = editFrom(original, false).replace((String) JsonPath.read(original, "$.stops[1].id"),
                (String) JsonPath.read(other, "$.stops[1].id"));
        putPlan(id, update).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_input"));
        mvc.perform(get(ROOT + "/{id}", id)).andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Morning route"))
                .andExpect(jsonPath("$.routingRevision").value(0));
        mvc.perform(delete(ROOT + "/{id}", UUID.randomUUID())).andExpect(status().isNotFound());
        mvc.perform(get(ROOT + "/not-a-uuid")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_id"));
    }

    private String create() throws Exception {
        var response = mvc.perform(post(ROOT).contentType(MediaType.APPLICATION_JSON).content(CREATE))
                .andExpect(status().isCreated()).andReturn().getResponse();
        String body = response.getContentAsString();
        assertEquals(ROOT + "/" + JsonPath.read(body, "$.id"), response.getHeader("Location"));
        return body;
    }

    private ResultActions putPlan(String id, String body) throws Exception {
        return mvc.perform(put(ROOT + "/{id}", id).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions optimize(String id, String matrix) throws Exception {
        return mvc.perform(post(ROOT + "/{id}/optimization", id).contentType(MediaType.APPLICATION_JSON).content(matrix));
    }

    private String editFrom(String body, boolean reorder) {
        String first = stopEdit(JsonPath.read(body, "$.stops[0].id"), "7 Main Street");
        String second = stopEdit(JsonPath.read(body, "$.stops[1].id"), "9 Elm Street");
        return """
                {"name":"Renamed","depot":{"address":"1 Depot Road"},
                 "drivers":[{"id":"%s","name":"Lee A"},{"id":"%s","name":"Lee B"}],"stops":[%s,%s]}
                """.formatted(JsonPath.read(body, "$.drivers[0].id"), JsonPath.read(body, "$.drivers[1].id"),
                reorder ? second : first, reorder ? first : second);
    }

    private String stopEdit(String id, String address) {
        return """
                {"id":"%s","location":{"address":"%s"}}
                """.formatted(id, address);
    }

    private String matrixFor(String body) {
        return """
                {"routingRevision":0, "matrixSource":"test matrix",
                 "locationIds":["%s","%s","%s"],
                 "costs":[[%s,%s,%s],[%s,%s,%s],[%s,%s,%s]]}
                """.formatted(JsonPath.read(body, "$.depotId"), JsonPath.read(body, "$.stops[0].id"),
                JsonPath.read(body, "$.stops[1].id"), leg(0), leg(60000), leg(60000),
                leg(120000), leg(0), leg(60000), leg(120000), leg(60000), leg(0));
    }

    private String leg(long millis) {
        return "{\"driveMillis\":" + millis + ",\"distanceMeters\":" + (millis / 100) + "}";
    }
}
