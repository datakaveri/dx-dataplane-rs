package org.cdpg.dx.apiserver;

import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.handler.BodyHandler;
import java.util.List;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.cdpg.dx.auth.appid.AppIdItemAccessHandler;
import org.cdpg.dx.auth.appid.cache.AppIdCacheHolder;
import org.cdpg.dx.auth.appid.client.AppIdVerificationClient;
import org.cdpg.dx.auth.appid.client.KeycloakServiceTokenProvider;
import org.cdpg.dx.auth.appid.handler.AppIdAuthHandler;
import org.cdpg.dx.auth.authentication.handler.AuthenticationHandler;
import org.cdpg.dx.auth.authentication.resolver.GrpcAppCredentialsResolver;
import org.cdpg.dx.auth.authentication.resolver.GrpcDelegationResolver;
import org.cdpg.dx.auth.authentication.resolver.JwtResolverImpl;
import org.cdpg.dx.common.URNGenerator;
import org.cdpg.dx.validations.allowedattributes.AllowedAttributes;

public class ApiServerVerticle extends AbstractApiServerVerticle {

  private static final Logger LOGGER = LogManager.getLogger(ApiServerVerticle.class);

  private AppIdVerificationClient appIdClient;
  private KeycloakServiceTokenProvider tokenProvider;

  @Override
  protected String getOpenApiSpecPath(JsonObject config) {
    return "docs/openapi.yaml";
  }

  @Override
  protected int getDefaultPort() {
    return 8443;
  }

  @Override
  protected String getDefaultUrnPrefix() {
    return "urn:dx:dataplane:";
  }

  @Override
  protected String getBaseUrlConfigKey() {
    return "ngsildurl";
  }

  @Override
  protected long getDefaultTimeoutMs() {
    return 600_000L;
  }

  @Override
  protected List<ApiController> createControllers(
      Vertx vertx, JsonObject config, URNGenerator urnGenerator) {
    AllowedAttributes.configure(config);
    String host = config.getString("controlplaneHost");
    int port = config.getInteger("controlplaneGrpcPort");
    String keycloakTokenUrl = config.getString("keycloakTokenUrl");
    String grpcClientId = config.getString("grpcClientId");
    String grpcClientSecret = config.getString("grpcClientSecret");

    this.appIdClient = new AppIdVerificationClient(host, port);
    this.tokenProvider =
        new KeycloakServiceTokenProvider(vertx, keycloakTokenUrl, grpcClientId, grpcClientSecret);

    AppIdItemAccessHandler appIdItemAccessHandler =
        new AppIdItemAccessHandler(
            AppIdCacheHolder.getItemAccessCache(), appIdClient, tokenProvider);

    LOGGER.info("AppId gRPC client configured: {}:{}", host, port);
    return ControllerFactory.createControllers(vertx, config, urnGenerator, appIdItemAccessHandler);
  }

  @Override
  protected AuthenticationHandler getAuthV2Handler() {
    GrpcAppCredentialsResolver credentialsResolver =
        new GrpcAppCredentialsResolver(appIdClient, tokenProvider);
    AppIdCacheHolder.addCredentialsInvalidator(credentialsResolver::invalidate);
    return new AuthenticationHandler(
        new JwtResolverImpl(jwksResolver),
        new GrpcDelegationResolver(appIdClient, tokenProvider),
        credentialsResolver);
  }

  @Override
  protected AppIdAuthHandler getAppIdAuthHandler() {
    return new AppIdAuthHandler(AppIdCacheHolder.getAppIdCache(), appIdClient, tokenProvider);
  }

  @Override
  public void stop() {
    super.stop();
    if (appIdClient != null) {
      try {
        appIdClient.shutdown();
      } catch (InterruptedException e) {
        LOGGER.warn("Interrupted while shutting down AppId gRPC client: {}", e.getMessage());
        Thread.currentThread().interrupt();
      }
    }
  }

  @Override
  protected boolean isStreamingRoute(String path) {
    return path != null && path.contains("/ngsi-ld/v1/ingestion/");
  }

  @Override
  protected String getNgsildPathPattern() {
    return "/ngsi-ld/v1.*";
  }

  @Override
  protected void configureAdditionalRoutes(Router router, JsonObject config) {
    FileUploadController fileUploadController = new FileUploadController();

    router
        .post("/ngsi-ld/v1/upload")
        .handler(BodyHandler.create().setBodyLimit(Long.MAX_VALUE))
        .handler(fileUploadController::handleUpload);

    router.delete("/ngsi-ld/v1/upload/:fileId").handler(fileUploadController::handleDelete);
  }
}
