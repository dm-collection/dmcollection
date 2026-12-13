package net.dmcollection.server.carddata;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * A redirect of a referenceable id ({@code card} or {@code printing}) that no longer exists to its
 * successor. Every dataset version also contains all redirects of previous versions.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record Redirect(
    @JsonProperty("table") String table,
    @JsonProperty("from_id") int fromId,
    @JsonProperty("to_id") int toId,
    @JsonProperty("since") String since) {}
