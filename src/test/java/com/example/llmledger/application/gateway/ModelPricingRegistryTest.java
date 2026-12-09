package com.example.llmledger.application.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.llmledger.domain.pricing.LlmProvider;
import com.example.llmledger.domain.pricing.ModelTariff;
import com.example.llmledger.domain.settlement.CreditAmount;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

class ModelPricingRegistryTest {
    @Test
    void loadsTheSixProviderModelsFromApplicationYaml() throws IOException {
        var environment = new StandardEnvironment();
        for (var source : new YamlPropertySourceLoader().load("test-pricing", new ClassPathResource("application.yml"))) {
            environment.getPropertySources().addFirst(source);
        }
        var properties = Binder.get(environment)
            .bind("gateway.model-pricing", Bindable.of(ModelPricingProperties.class)).get();
        var registry = new ModelPricingRegistry(properties);

        assertEquals("local-fixture-v1", registry.version());
        assertEquals(6, properties.models().size());
        assertEquals(LlmProvider.OPENAI, registry.require("gpt-4o").provider());
        assertEquals(LlmProvider.OPENAI, registry.require("gpt-4o-mini").provider());
        assertEquals(LlmProvider.ANTHROPIC, registry.require("claude-3-7-sonnet").provider());
        assertEquals(LlmProvider.ANTHROPIC, registry.require("claude-3-5-haiku").provider());
        assertEquals(LlmProvider.GEMINI, registry.require("gemini-2.5-pro").provider());
        assertEquals(LlmProvider.GEMINI, registry.require("gemini-2.5-flash").provider());
        assertThrows(IllegalArgumentException.class, () -> registry.require("unknown-model"));
    }

    @Test
    void holdsAtUndiscountedInputRateAndAppliesTheDiscountOnlyToCachedTokens() {
        var tariff = new ModelTariff("fixture", LlmProvider.ANTHROPIC, 3000, 15000, 300);

        assertEquals(450_000L, tariff.estimateHold(100, 10));
        assertEquals(246_000L, tariff.cost(100, 20, 0));
        assertEquals(396_000L, tariff.cost(100, 20, 10));
        assertEquals(0L, tariff.cost(0, 0, 0));
    }

    @Test
    void rejectsInvalidUsageRatesDuplicatesAndInexactRedisAmounts() {
        var tariff = new ModelTariff("fixture", LlmProvider.GEMINI, 1, 2, 0);
        assertEquals(CreditAmount.MAX, tariff.estimateHold(CreditAmount.MAX, 0));
        assertThrows(IllegalArgumentException.class, () -> tariff.estimateHold(CreditAmount.MAX, 1));
        assertThrows(ArithmeticException.class, () -> tariff.cost(0, 0, Long.MAX_VALUE));
        assertThrows(IllegalArgumentException.class, () -> tariff.cost(1, 2, 0));
        assertThrows(IllegalArgumentException.class, () -> new ModelTariff("wrong", LlmProvider.OPENAI, 4, 6, 5));
        assertThrows(IllegalStateException.class, () -> new ModelPricingRegistry(
            new ModelPricingProperties("test", List.of(tariff, tariff))));
    }
}
