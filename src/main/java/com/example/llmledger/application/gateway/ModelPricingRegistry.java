package com.example.llmledger.application.gateway;

import com.example.llmledger.domain.pricing.ModelTariff;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
public final class ModelPricingRegistry {
    private final String version;
    private final Map<String, ModelTariff> catalog;

    public ModelPricingRegistry(ModelPricingProperties properties) {
        version = properties.version();
        catalog = properties.models().stream()
            .collect(Collectors.toUnmodifiableMap(ModelTariff::model, Function.identity()));
    }

    public String version() {
        return version;
    }

    public java.util.Optional<ModelTariff> find(String model) {
        return java.util.Optional.ofNullable(catalog.get(model));
    }

    public ModelTariff require(String model) {
        var tariff = catalog.get(model);
        if (tariff == null) {
            throw new IllegalArgumentException("Unknown metered model: " + model);
        }
        return tariff;
    }
}

