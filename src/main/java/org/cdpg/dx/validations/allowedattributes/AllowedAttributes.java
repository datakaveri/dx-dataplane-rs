package org.cdpg.dx.validations.allowedattributes;

import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.cdpg.dx.common.util.RoutingContextHelper;
import org.cdpg.dx.essearch.model.SearchQuery;
import org.cdpg.dx.rs.ngsild.queryparams.NGSILDQueryParams;

/**
 * Limits a response to {@code constraints.allowedAttributes} of the consumer's policy. A missing or
 * empty list, or one containing {@code "*"}, means no limit.
 */
public final class AllowedAttributes {

  private static final Logger LOGGER = LogManager.getLogger(AllowedAttributes.class);
  private static final String CONFIG_KEY = "alwaysAllowedAttributes";

  /** observationDateTime is the default sort and time field, so requests without a sort need it. */
  private static final JsonArray DEFAULT_ALWAYS_ALLOWED = JsonArray.of("id", "observationDateTime");

  /** Allowed whatever the policy lists. Set from config at startup. */
  private static volatile List<String> alwaysAllowed = toNames(DEFAULT_ALWAYS_ALLOWED);

  private final Set<String> names = new LinkedHashSet<>();
  private final String request;

  /**
   * @param request what is being called, for the logs
   */
  AllowedAttributes(JsonArray allowedAttributes, String request) {
    this.request = request;
    if (allowedAttributes == null
        || allowedAttributes.isEmpty()
        || allowedAttributes.contains("*")) {
      return;
    }
    names.addAll(alwaysAllowed);
    names.addAll(toNames(allowedAttributes));
  }

  /** Reads {@code alwaysAllowedAttributes}; the default when the key is missing. */
  public static void configure(JsonObject config) {
    alwaysAllowed = toNames(config.getJsonArray(CONFIG_KEY, DEFAULT_ALWAYS_ALLOWED));
  }

  private static List<String> toNames(JsonArray attributes) {
    return attributes.stream().map(name -> String.valueOf(name).trim()).toList();
  }

  public static AllowedAttributes from(RoutingContext context) {
    String user = context.user() == null ? "unknown" : context.user().subject();
    return new AllowedAttributes(
        RoutingContextHelper.getAllowedAttributes(context),
        "item " + RoutingContextHelper.getId(context)
            + ", user " + user
            + ", api " + context.normalizedPath());
  }

  private boolean isUnlimited() {
    return names.isEmpty();
  }

  /** A nested field such as {@code location.coordinates} is allowed with its parent. */
  public boolean isAllowed(String field) {
    String name = field.trim();
    return isUnlimited() || names.contains(name) || names.contains(name.split("\\.", 2)[0]);
  }

  /** The requested fields that are allowed. */
  public List<String> intersect(List<String> requested) {
    return isUnlimited() || requested == null
        ? requested
        : requested.stream().filter(this::isAllowed).toList();
  }

  /** True when fields were requested but none of them is allowed: nothing to return. */
  public boolean excludesAll(List<String> requested) {
    if (requested == null || requested.isEmpty()) {
      return false;
    }
    warnIfHidden("Response fields", requested);
    return intersect(requested).isEmpty();
  }

  /**
   * True when the query filters or sorts on an attribute that is not allowed. Which records match,
   * how many, or their order would reveal its value.
   */
  public boolean isHiddenUsedIn(NGSILDQueryParams params) {
    String timeProperty =
        params.getTemporalQuery() == null ? null : params.getTemporalQuery().getTimeproperty();
    return isHiddenUsedInQ(params.getQ())
        | isHiddenUsedInSort(params.getOrderBy())
        | isHiddenUsedIn("geoproperty", params.getGeoProperty())
        | isHiddenUsedIn("timeproperty", timeProperty);
  }

  /** The same check for the latest and download POST body. */
  public boolean isHiddenUsedIn(SearchQuery query) {
    boolean hidden = false;
    if (query.getSearchCriteriaRequest() != null) {
      for (var criterion : query.getSearchCriteriaRequest().getSearchCriteria()) {
        hidden |= isHiddenUsedIn("searchCriteria", criterion.getField());
      }
    }
    if (query.getSort() != null) {
      for (var sort : query.getSort()) {
        hidden |= isHiddenUsedIn("sort", sort.getColumn());
      }
    }
    if (query.getGeoQ() != null) {
      hidden |= isHiddenUsedIn("geoproperty", query.getGeoQ().getGeoproperty());
    }
    String text = query.getTextSearchRequest() == null ? null : query.getTextSearchRequest().q();
    if (!isUnlimited() && text != null && !text.isBlank()) {
      LOGGER.warn("Free-text q searches attributes not allowed by the policy ({})", request);
      hidden = true;
    }
    return hidden;
  }

  /** Expects a validated {@code q}; terms are separated by a comma or, on the gateway, semicolon. */
  public boolean isHiddenUsedInQ(String q) {
    return q != null
        && !q.isBlank()
        && warnIfHidden(
            "q", Arrays.stream(q.split("[,;]")).map(term -> term.split("[=!<>]", 2)[0]).toList());
  }

  /** Expects {@code field:order}, several separated by a comma. */
  public boolean isHiddenUsedInSort(String sort) {
    boolean hidden = false;
    for (String item : sort == null ? new String[0] : sort.split("[,;]")) {
      hidden |= isHiddenUsedIn("sort", item.split(":", 2)[0]);
    }
    return hidden;
  }

  public boolean isHiddenUsedIn(String where, String attribute) {
    return attribute != null
        && !attribute.isBlank()
        && warnIfHidden(where, List.of(attribute));
  }

  /** Logs attribute names only, never the values they are compared with. */
  private boolean warnIfHidden(String where, List<String> attributes) {
    List<String> hidden =
        attributes.stream()
            .filter(name -> !isAllowed(name))
            .map(name -> name.replaceAll("\\p{Cntrl}", "_"))
            .toList();
    if (!hidden.isEmpty()) {
      LOGGER.warn("{} used attributes not allowed by the policy: {} ({})", where, hidden, request);
    }
    return !hidden.isEmpty();
  }

  /** Intersects {@code pick}, dropping the aggregation method paired with each removed field. */
  public void limitPick(NGSILDQueryParams params) {
    List<String> pick = params.getPick();
    List<String> methods = params.getAggrMethods();
    if (isUnlimited() || pick == null) {
      return;
    }
    if (methods != null) {
      List<String> kept = new ArrayList<>();
      for (int i = 0; i < methods.size(); i++) {
        if (i >= pick.size() || isAllowed(pick.get(i))) {
          kept.add(methods.get(i));
        }
      }
      params.setAggrMethods(kept);
    }
    params.setPick(intersect(pick));
  }

  /** As {@link #limitPick}, and picks every allowed attribute when the consumer picked none. */
  public void limitOrSetPick(NGSILDQueryParams params) {
    if (!isUnlimited() && params.getPick() == null && params.getAggrMethods() == null) {
      params.setPick(List.copyOf(names));
    }
    limitPick(params);
  }

  public List<JsonObject> filter(List<JsonObject> records) {
    return isUnlimited() || records == null ? records : records.stream().map(this::keep).toList();
  }

  public JsonArray filter(JsonArray records) {
    if (isUnlimited() || records == null) {
      return records;
    }
    JsonArray filtered = new JsonArray();
    records.stream()
        .filter(JsonObject.class::isInstance)
        .forEach(entry -> filtered.add(keep((JsonObject) entry)));
    return filtered;
  }

  private JsonObject keep(JsonObject source) {
    JsonObject kept = source.copy();
    source.fieldNames().stream().filter(name -> !isAllowed(name)).forEach(kept::remove);
    return kept;
  }
}
