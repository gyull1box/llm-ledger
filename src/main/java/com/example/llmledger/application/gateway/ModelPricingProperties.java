package com.example.llmledger.application.gateway;

import com.example.llmledger.domain.pricing.ModelTariff;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("gateway.model-pricing")
public record ModelPricingProperties(String version, List<ModelTariff> models) {
    public ModelPricingProperties {
        if (version == null || version.isBlank() || models == null || models.isEmpty()) {
            throw new IllegalArgumentException("Model pricing requires a version and a model catalog");
        }
        models = List.copyOf(models);
    }
}

