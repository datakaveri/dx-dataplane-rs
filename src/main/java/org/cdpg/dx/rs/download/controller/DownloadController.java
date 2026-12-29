package org.cdpg.dx.rs.download.controller;

import static org.cdpg.dx.apiserver.config.ApiConstants.DOWNLOAD_ID_ENTITY_DATA;
import static org.cdpg.dx.apiserver.config.ApiConstants.DOWNLOAD_PUT_SEARCH_DATA;
import static org.cdpg.dx.database.elastic.util.Constants.PAGE_KEY;
import static org.cdpg.dx.database.elastic.util.Constants.SIZE_KEY;
import static org.cdpg.dx.rs.audit.util.Constants.*;
import static org.cdpg.dx.rs.download.util.Constants.ID;

import io.vertx.core.MultiMap;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.core.json.JsonArray;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.openapi.RouterBuilder;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.cdpg.dx.apiserver.ApiController;
import org.cdpg.dx.auditing.handler.AuditingHandler;
import org.cdpg.dx.auditing.model.AuditLog;
import org.cdpg.dx.auth.authorization.handler.AuthorizationHandler;
import org.cdpg.dx.auth.model.Scopes;
import org.cdpg.dx.common.URNGenerator;
import org.cdpg.dx.common.request.PostSearchRequestBuilder;
import org.cdpg.dx.common.util.RoutingContextHelper;
import org.cdpg.dx.essearch.model.SearchQuery;
import org.cdpg.dx.rs.audit.util.DataplaneAuditHelper;
import org.cdpg.dx.rs.download.model.GetRequestModel;
import org.cdpg.dx.rs.download.service.DownloadService;
import org.cdpg.dx.auth.appid.AppIdItemAccessHandler;
import org.cdpg.dx.common.validations.idhandler.GetIdFromPathHandler;
import org.cdpg.dx.validations.allowedattributes.AllowedAttributes;
import org.cdpg.dx.validations.idvalidation.IdValidation;
import org.cdpg.dx.validations.itemandfiltercheck.ItemAccessApplicableFilterHandlerNgsild;

public class DownloadController implements ApiController {
  private static final Logger LOGGER = LogManager.getLogger(DownloadController.class);
  private final DownloadService downloadService;
  private final GetIdFromPathHandler getIdFromPathHandler = new GetIdFromPathHandler();
  private final AppIdItemAccessHandler appIdItemAccessHandler;
  private final ItemAccessApplicableFilterHandlerNgsild itemAccessApplicableFilterHandlerNgsild;
  private final URNGenerator urnGenerator;
  private final AuditingHandler auditingHandler;
  private final IdValidation idValidation;

  /*private final RedisAccessLimitHandler redisAccessLimitHandler;*/

  public DownloadController(
      DownloadService downloadService,
      String controlPlaneDomain,
      URNGenerator urnGenerator,
      AuditingHandler auditingHandler,
      AppIdItemAccessHandler appIdItemAccessHandler /*,
      RedisService redisService,
      String redisKeyPrefix*/) {
    this.downloadService = downloadService;
    this.appIdItemAccessHandler = appIdItemAccessHandler;
    this.urnGenerator = urnGenerator;
    this.itemAccessApplicableFilterHandlerNgsild =
        new ItemAccessApplicableFilterHandlerNgsild(controlPlaneDomain);
    this.auditingHandler = auditingHandler;
    this.idValidation = new IdValidation();
    /*this.redisAccessLimitHandler = new RedisAccessLimitHandler(redisService, redisKeyPrefix);*/
  }

  @Override
  public void register(RouterBuilder builder) {
    builder
        .operation(DOWNLOAD_ID_ENTITY_DATA)
        .handler(auditingHandler::handleApiAudit)
        .handler(getIdFromPathHandler)
        .handler(AuthorizationHandler.forScopes(Scopes.DATA_ACCESS))
        .handler(appIdItemAccessHandler)
        .handler(itemAccessApplicableFilterHandlerNgsild)
        /*.handler(redisAccessLimitHandler)*/
        .handler(idValidation)
        .handler(this::handleDownloadIdGetData);
    builder
        .operation(DOWNLOAD_PUT_SEARCH_DATA)
        .handler(auditingHandler::handleApiAudit)
        .handler(getIdFromPathHandler)
        .handler(AuthorizationHandler.forScopes(Scopes.DATA_ACCESS))
        .handler(appIdItemAccessHandler)
        .handler(itemAccessApplicableFilterHandlerNgsild)
        /*.handler(redisAccessLimitHandler)*/
        .handler(idValidation)
        .handler(this::handleDownloadIdPostData);
    LOGGER.debug("Download Controller deployed and route registered.");
  }

  private void handleDownloadIdPostData(RoutingContext routingContext) {
    HttpServerResponse response = routingContext.response();
    response
        .putHeader("Access-Control-Allow-Origin", "*")
        .putHeader("Access-Control-Allow-Headers", "Content-Type, Authorization")
        .putHeader("Access-Control-Allow-Methods", "GET, POST,PUT, DELETE, OPTIONS")
        .putHeader("Content-Type", "text/csv")
        .putHeader("Content-Disposition", "attachment; filename=\"data_report.csv\"")
        .setChunked(true);
    String id = routingContext.pathParam(ID);
    try {
      SearchQuery searchQuery =
          PostSearchRequestBuilder.fromRoutingContext(routingContext)
              .setAssetSearch(false)
              .setCountApi(false)
              .build();
      AllowedAttributes allowedAttributes = AllowedAttributes.from(routingContext);
      if (allowedAttributes.isHiddenUsedIn(searchQuery)
          || allowedAttributes.excludesAll(searchQuery.getFilter())) {
        response.setChunked(false).setStatusCode(204).end();
        return;
      }
      // Use scroll-based streaming for POST download
      downloadService
          .streamElasticDataCsvScroll(searchQuery, id, AllowedAttributes.from(routingContext))
          .onSuccess(
              csvStream -> {
                if (csvStream == null) {
                  response.end();
                  return;
                }
                csvStream
                    .exceptionHandler(
                        err -> {
                          LOGGER.error("Failed to stream CSV", err);
                          routingContext.fail(err);
                        })
                    .handler(buffer -> response.write(buffer))
                    .endHandler(
                        v -> {
                          response.end();
                          long bytesWritten = response.bytesWritten();
                          RoutingContextHelper.setResponseSize(routingContext, bytesWritten);
                          AuditLog auditLog =
                              DataplaneAuditHelper.createAuditingLogs(
                                  routingContext, id, "POST", NGSILD, DOWNLOAD, bytesWritten);
                          RoutingContextHelper.setAuditingLog(routingContext, auditLog);
                        });
              })
          .onFailure(
              err -> {
                LOGGER.error("Failed to stream CSV", err);
                routingContext.fail(err);
              });
    } catch (Exception e) {
      LOGGER.error("Error processing search request: {}", e.getMessage(), e);
      routingContext.fail(e);
    }
  }

  private void handleDownloadIdGetData(RoutingContext routingContext) {
    HttpServerResponse response = routingContext.response();
    response
        .putHeader("Access-Control-Allow-Origin", "*")
        .putHeader("Access-Control-Allow-Headers", "Content-Type, Authorization")
        .putHeader("Access-Control-Allow-Methods", "GET, POST,PUT, DELETE, OPTIONS")
        .putHeader("Content-Type", "text/csv")
        .putHeader("Content-Disposition", "attachment; filename=\"data_report.csv\"")
        .setChunked(true);
    String id = routingContext.pathParam(ID);
    MultiMap params = routingContext.queryParams();
    int size = getSize(params);
    int page = getPage(params);
    String time = routingContext.queryParams().get("time");
    String endTime = routingContext.queryParams().get("endTime");
    String timeRel = routingContext.queryParams().get("timeRel");
    String sort = routingContext.queryParams().get("sort");
    String sortBy;
    if (sort == null) {
      sortBy = "observationDateTime:desc";
    } else {
      sortBy = sort;
    }
    String sortOrder = sortBy.split(":")[1];
    sortBy = sortBy.split(":")[0];
    if (AllowedAttributes.from(routingContext).isHiddenUsedInSort(sortBy)) {
      response.setChunked(false).setStatusCode(204).end();
      return;
    }

    JsonArray applicableFilters = RoutingContextHelper.getApplicableFilter(routingContext);
    boolean attrFilter = false;
    if (applicableFilters.contains("ATTR") && !applicableFilters.contains("TEMPORAL")) {
      attrFilter = true;
    }
    GetRequestModel getRequestModel =
        new GetRequestModel(id, size, page, time, endTime, timeRel, sortBy, sortOrder, attrFilter);

    // Use scroll-based streaming for GET download
    downloadService
        .streamElasticDataCsvScroll(getRequestModel, AllowedAttributes.from(routingContext))
        .onSuccess(
            csvStream -> {
              if (csvStream == null) {
                response.end();
                return;
              }
              csvStream
                  .exceptionHandler(
                      err -> {
                        LOGGER.error("Failed to stream CSV", err);
                        routingContext.fail(err);
                      })
                  .handler(buffer -> response.write(buffer))
                  .endHandler(
                      v -> {
                        response.end();
                        long bytesWritten = response.bytesWritten();
                        RoutingContextHelper.setResponseSize(routingContext, bytesWritten);
                        AuditLog auditLog =
                            DataplaneAuditHelper.createAuditingLogs(
                                routingContext, id, "GET", NGSILD, DOWNLOAD, bytesWritten);
                        RoutingContextHelper.setAuditingLog(routingContext, auditLog);
                      });
            })
        .onFailure(
            err -> {
              LOGGER.error("Failed to stream CSV", err);
              routingContext.fail(err);
            });
  }

  public int getSize(MultiMap params) {
    return params.get(SIZE_KEY) != null ? Integer.parseInt(params.get(SIZE_KEY)) : 10;
  }

  public int getPage(MultiMap params) {
    return params.get(PAGE_KEY) != null ? Integer.parseInt(params.get(PAGE_KEY)) : 1;
  }
}
