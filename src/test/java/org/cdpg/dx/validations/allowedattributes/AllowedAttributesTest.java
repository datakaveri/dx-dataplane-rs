package org.cdpg.dx.validations.allowedattributes;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.vertx.core.Future;
import io.vertx.core.MultiMap;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.ext.web.RoutingContext;
import java.util.List;
import java.util.Set;
import org.cdpg.dx.database.elastic.model.ElasticsearchResponse;
import org.cdpg.dx.database.elastic.model.QueryModel;
import org.cdpg.dx.database.elastic.model.ScrollResult;
import org.cdpg.dx.database.elastic.service.ElasticsearchService;
import org.cdpg.dx.common.request.PostSearchRequestBuilder;
import org.cdpg.dx.essearch.model.QueryDecoderNew;
import org.cdpg.dx.rs.download.util.CsvScrollStreamHelper;
import org.cdpg.dx.rs.ngsild.queryparams.NGSILDQueryParams;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
@Disabled
class AllowedAttributesTest {

  private static final JsonObject RECORD =
      new JsonObject().put("id", "item").put("temperature", 30).put("ownerPhone", "123");

  private static AllowedAttributes allowed(String... names) {
    return new AllowedAttributes(new JsonArray(List.of(names)), "test");
  }

  private static NGSILDQueryParams query(String... pairs) {
    MultiMap params = MultiMap.caseInsensitiveMultiMap().add("id", "item");
    for (int i = 0; i < pairs.length; i += 2) {
      params.add(pairs[i], pairs[i + 1]);
    }
    return new NGSILDQueryParams(params);
  }

  @Test
  void missingEmptyOrStarChangesNothing() {
    for (AllowedAttributes all :
        List.of(new AllowedAttributes(null, "test"), allowed(), allowed("*"), allowed("temperature", "*"))) {
      assertEquals(List.of(RECORD), all.filter(List.of(RECORD)));
      assertFalse(all.excludesAll(List.of("ownerPhone")));
      assertNull(all.intersect(null));
      assertFalse(all.isHiddenUsedInQ("ownerPhone==123"));
      NGSILDQueryParams noPick = query();
      all.limitOrSetPick(noPick);
      assertNull(noPick.getPick());
    }
  }

  @Test
  void pickIsIntersected() {
    NGSILDQueryParams params = query("pick", "temperature,ownerPhone,location.coordinates");
    allowed("temperature", "location").limitOrSetPick(params);
    assertEquals(List.of("temperature", "location.coordinates"), params.getPick());
    assertEquals(
        List.of("temperature", "location.coordinates"),
        new QueryDecoderNew("a,b,10").buildEntitiesAttributeDataQuery(params).getIncludeFields());
  }

  @Test
  void noPickBecomesAllAllowed() {
    NGSILDQueryParams params = query();
    allowed("temperature").limitOrSetPick(params);
    assertEquals(
        Set.of("id", "observationDateTime", "temperature"),
        Set.copyOf(params.getPick()));
    NGSILDQueryParams gateway = query();
    allowed("temperature").limitPick(gateway);
    assertNull(gateway.getPick());
  }

  @Test
  void alwaysAllowedAttributesComeFromConfig() {
    try {
      AllowedAttributes.configure(
          new JsonObject().put("alwaysAllowedAttributes", JsonArray.of("id", "type")));
      assertTrue(allowed("temperature").isAllowed("type"));
    } finally {
      AllowedAttributes.configure(new JsonObject());
    }
    assertTrue(allowed("temperature").isAllowed("id"));
    assertTrue(allowed("temperature").isAllowed("observationDateTime"));
    assertFalse(allowed("temperature").isAllowed("type"));
  }

  @Test
  void omitIsAppliedOnTopOfTheAllowedFields() {
    NGSILDQueryParams params = query("omit", "temperature");
    allowed("temperature", "humidity").limitOrSetPick(params);
    QueryModel model = new QueryDecoderNew("a,b,10").buildEntitiesAttributeDataQuery(params);
    assertEquals(Set.of("id", "observationDateTime", "temperature", "humidity"), Set.copyOf(model.getIncludeFields()));
    assertEquals(List.of("temperature"), model.getExcludeFields());
  }

  @Test
  void emptyIntersectionIsReportedOnlyWhenFieldsWereRequested() {
    assertTrue(allowed("temperature").excludesAll(List.of("ownerPhone")));
    assertFalse(allowed("temperature").excludesAll(List.of("ownerPhone", "temperature")));
    assertFalse(allowed("temperature").excludesAll(List.of()));
    assertFalse(allowed("temperature").excludesAll(null));
  }

  @Test
  void aggregationMethodsStayPairedWithTheirField() {
    NGSILDQueryParams params = query("pick", "ownerPhone,temperature", "aggrMethods", "max,avg");
    allowed("temperature").limitOrSetPick(params);
    assertEquals(List.of("temperature"), params.getPick());
    assertEquals(List.of("avg"), params.getAggrMethods());
  }

  @Test
  void hiddenAttributeInQIsDetected() {
    AllowedAttributes some = allowed("temperature", "location");
    for (String op : List.of("==", "!=", ">", "<", ">=", "<=")) {
      assertTrue(some.isHiddenUsedInQ("ownerPhone" + op + "5"), op);
      assertFalse(some.isHiddenUsedInQ("temperature" + op + "5"), op);
    }
    assertTrue(some.isHiddenUsedInQ("temperature>5,ownerPhone==1"));
    assertTrue(some.isHiddenUsedInQ("temperature>5;ownerPhone==1"));
    assertTrue(some.isHiddenUsedInQ("ownerPhone.keyword==1"));
    assertFalse(some.isHiddenUsedInQ("id==item,temperature==ownerPhone,location.city==x"));
    assertFalse(some.isHiddenUsedInQ("temperature==aGk+/w=="));
    assertFalse(some.isHiddenUsedInQ(null));
    assertFalse(some.isHiddenUsedInQ(" "));
  }

  @Test
  void hiddenSortGeoAndTimeFieldsAreDetected() {
    AllowedAttributes some = allowed("temperature", "location");
    assertTrue(some.isHiddenUsedIn(query("orderBy", "temperature:asc,ownerPhone:desc")));
    assertTrue(some.isHiddenUsedIn(query("geoproperty", "homeLocation")));
    assertTrue(some.isHiddenUsedIn(query("timeproperty", "dateOfBirth")));
    assertFalse(some.isHiddenUsedIn(query()));
    assertFalse(
        some.isHiddenUsedIn(
            query(
                "orderBy", "temperature:asc,observationDateTime:desc",
                "geoproperty", "location",
                "timeproperty", "observationDateTime")));
    assertTrue(some.isHiddenUsedInSort("ownerPhone"));
    assertFalse(some.isHiddenUsedInSort("observationDateTime"));
    assertFalse(allowed("*").isHiddenUsedIn(query("orderBy", "ownerPhone")));
  }

  private static boolean hiddenInPost(AllowedAttributes attributes, String sort, String body) {
    MultiMap params = MultiMap.caseInsensitiveMultiMap();
    if (sort != null) {
      params.add("sort", sort);
    }
    HttpServerRequest request = mock(HttpServerRequest.class);
    when(request.params(true)).thenReturn(params);
    RoutingContext context = mock(RoutingContext.class);
    when(context.request()).thenReturn(request);
    when(context.queryParams()).thenReturn(params);
    when(context.getBodyAsJson()).thenReturn(new JsonObject(body));
    return attributes.isHiddenUsedIn(
        PostSearchRequestBuilder.fromRoutingContext(context).build());
  }

  @Test
  void hiddenAttributesInPostSearchAreDetected() {
    AllowedAttributes some = allowed("temperature");
    String criteria = "{\"searchCriteria\":[{\"field\":\"%s\",\"values\":[\"1\"]}]}";
    String visible = criteria.formatted("temperature");
    assertFalse(hiddenInPost(some, null, visible));
    assertFalse(hiddenInPost(some, "temperature:asc", visible));
    assertFalse(hiddenInPost(some, null, criteria.formatted("observationDateTime")));
    assertTrue(hiddenInPost(some, null, criteria.formatted("ownerPhone")));
    assertTrue(hiddenInPost(some, "ownerPhone:asc", visible));
    assertTrue(hiddenInPost(some, null, "{\"q\":\"123\"}"));
    assertFalse(hiddenInPost(allowed("*"), "ownerPhone:asc", "{\"q\":\"123\"}"));
  }

  @Test
  void recordsAreFilteredWithoutChangingTheSource() {
    JsonArray result = allowed("temperature").filter(new JsonArray().add(RECORD));
    assertEquals(Set.of("id", "temperature"), result.getJsonObject(0).fieldNames());
    assertEquals(3, RECORD.size());
  }

  @Test
  void csvContainsOnlyAllowedAndRequestedColumns() {
    assertEquals("id,temperature\nitem,30\n", csv(allowed("temperature"), null));
    assertEquals("temperature\n30\n", csv(allowed("temperature"), List.of("temperature")));
    assertEquals(
        "temperature\n30\n", csv(allowed("temperature"), List.of("temperature", "ownerPhone")));
    assertEquals("ownerPhone\n123\n", csv(allowed("*"), List.of("ownerPhone")));
  }

  private static String csv(AllowedAttributes attributes, List<String> filter) {
    QueryModel query = new QueryModel();
    query.setIncludeFields(filter);
    ElasticsearchResponse hit = mock(ElasticsearchResponse.class);
    when(hit.getSource()).thenReturn(RECORD);
    ScrollResult scroll = mock(ScrollResult.class);
    when(scroll.getResults()).thenReturn(List.of(hit));
    ElasticsearchService elastic = mock(ElasticsearchService.class);
    when(elastic.scrollSearch(anyString(), any(), anyString(), anyString()))
        .thenReturn(Future.succeededFuture(scroll));
    StringBuilder csv = new StringBuilder();
    CsvScrollStreamHelper.streamCsvScroll(
            elastic, "index", query, attributes)
        .result()
        .handler(buffer -> csv.append(buffer.toString()));
    return csv.toString();
  }
}
