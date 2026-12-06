package io.leo.idpconnector;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * List prices per model in USD per 1M tokens, input and output, to turn token counts into cost.
 * Set with env {@code LEO_IDP_PRICES} as {@code model=input/output,...}. The defaults are OpenAI's list prices as we
 * last checked them (TODO: re-check against the OpenAI pricing page; a wrong price makes every cost panel wrong).
 */
public final class Pricing {
  public static final String DEFAULT = "gpt-4.1=2.00/8.00,gpt-4.1-mini=0.40/1.60,gpt-4o=2.50/10.00,gpt-4o-mini=0.15/0.60";

  public record Price(BigDecimal inputPerMillion, BigDecimal outputPerMillion) {}

  private final Map<String, Price> prices;

  public Pricing(Map<String, Price> prices) {
    this.prices = Map.copyOf(prices);
  }

  public static Pricing fromEnv() {
    return parse(System.getenv().getOrDefault("LEO_IDP_PRICES", DEFAULT));
  }

  public static Pricing parse(String spec) {
    Map<String, Price> m = new LinkedHashMap<>();
    for (String entry : spec.split(",")) {
      String e = entry.trim();
      if (e.isEmpty()) continue;
      String[] kv = e.split("=", 2);
      String[] io = kv[1].split("/", 2);
      if (kv.length != 2 || io.length != 2) throw new IllegalArgumentException("LEO_IDP_PRICES entry must be model=input/output: " + e);
      m.put(kv[0].trim(), new Price(new BigDecimal(io[0].trim()), new BigDecimal(io[1].trim())));
    }
    return new Pricing(m);
  }

  public boolean knows(String model) {
    return prices.containsKey(model);
  }

  /** Cost of one call, rounded to a millionth of a dollar; null for a model without a price. */
  public Double cost(String model, long inputTokens, long outputTokens) {
    Price p = prices.get(model);
    if (p == null) return null;
    BigDecimal usd = p.inputPerMillion().multiply(BigDecimal.valueOf(inputTokens))
        .add(p.outputPerMillion().multiply(BigDecimal.valueOf(outputTokens)))
        .divide(BigDecimal.valueOf(1_000_000), 6, RoundingMode.HALF_UP);
    return usd.doubleValue();
  }
}
