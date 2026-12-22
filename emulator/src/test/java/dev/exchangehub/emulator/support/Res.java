package dev.exchangehub.emulator.support;

import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.MissingNode;

/** HTTP response with parsed JSON body (MissingNode when the body is empty or not JSON). */
public record Res(int status, String body, JsonNode json, Map<String, String> headers) {

    public JsonNode at(String pointer) {
        return json == null ? MissingNode.getInstance() : json.at(pointer);
    }

    public String header(String name) {
        return headers.get(name.toLowerCase());
    }

    @Override
    public String toString() {
        return status + " " + body;
    }
}
