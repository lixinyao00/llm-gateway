package dev.llmgateway.gateway;

import dev.llmgateway.config.ApiException;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.Collectors;

public final class ModelNames {
    private ModelNames() {}

    public static String normalize(String input) {
        if (input.length() > 1024) {
            throw ApiException.invalid("Model list is too long");
        }
        var models = parse(input.replace('，', ',').replace('、', ','));
        models.forEach(ModelNames::validate);
        return String.join(",", models);
    }

    public static Set<String> parse(String input) {
        return Arrays.stream(input.split(",")).map(String::strip).filter(model -> !model.isEmpty())
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    public static String validate(String model) {
        if (model.isEmpty() || model.length() > 128
                || model.chars().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c) || c == ',')) {
            throw ApiException.invalid("Invalid model name");
        }
        return model;
    }
}
