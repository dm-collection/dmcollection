package net.dmcollection.server;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.function.client.WebClient;

@Configuration
public class WebClientConfig {

  private static final int MAX_IMAGE_BYTES = 10 * 1024 * 1024; // 10 MB

  private final AppProperties appProperties;

  public WebClientConfig(AppProperties appProperties) {
    this.appProperties = appProperties;
  }

  @Bean("imageServiceClient")
  @ConditionalOnBooleanProperty("dmcollection.image-service.enabled")
  public WebClient webClient(WebClient.Builder builder) {
    return builder
        .baseUrl(appProperties.imageService().baseUrl())
        .codecs(codecs -> codecs.defaultCodecs().maxInMemorySize(MAX_IMAGE_BYTES))
        .build();
  }
}
