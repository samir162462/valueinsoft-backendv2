package com.example.valueinsoftbackend.ai.sql;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.springframework.stereotype.Service;
import java.util.Set;

@Service
public class AiSqlValidator {
    public AiSqlPlan validate(String json) {
        if (json == null || json.length() > 512) {
            throw new AiSqlValidationException("A compact structured report plan is required.");
        }
        try {
            JsonObject object = JsonParser.parseString(json).getAsJsonObject();
            if (!object.keySet().equals(Set.of("report", "limit"))
                    || !object.get("report").isJsonPrimitive()
                    || !object.getAsJsonPrimitive("report").isString()
                    || !object.get("limit").isJsonPrimitive()
                    || !object.getAsJsonPrimitive("limit").isNumber()
                    || !object.get("limit").getAsString().matches("[1-9][0-9]?")) {
                throw new IllegalArgumentException();
            }
            return new AiSqlPlan(AiSqlPlan.Report.valueOf(object.get("report").getAsString()),
                    object.get("limit").getAsInt());
        } catch (RuntimeException exception) {
            throw new AiSqlValidationException("Only an approved report ID and a numeric limit from 1 to 50 are accepted. Raw SQL is unsupported.");
        }
    }
}
