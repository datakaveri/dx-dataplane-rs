package org.cdpg.dx.apiserver;

import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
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
import org.cdpg.dx.rs.rsp.entities.controller.ControllerFactoryProxy;
import org.cdpg.dx.validations.allowedattributes.AllowedAttributes;

public class ProxyApiServerVerticle extends AbstractApiServerVerticle {

  private static final Logger LOGGER = LogManager.getLogger(ProxyApiServerVerticle.class);

  private AppIdVerificationClient appIdClient;
  private KeycloakServiceTokenProvider tokenProvider;

  @Override
  protected String getOpenApiSpecPath(JsonObject config) {
    return "docs/openapiForGateway.yaml";
  }

  @Override
  protected int getDefaultPort() {
    return 8444;
  }

  @Override
  protected String getDefaultUrnPrefix() {
    return "urn:dx:dataplane:";
  }

  @Override
  protected String getBaseUrlConfigKey() {
    return "gatewayurl";
  }

  @Override
  protected long getDefaultTimeoutMs() {
    return 1000000;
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
    boolean isEmailRequiredInRequest = config.getBoolean("isEmailRequiredInRequest", false);

    this.appIdClient = new AppIdVerificationClient(host, port);
    this.tokenProvider =
        new KeycloakServiceTokenProvider(vertx, keycloakTokenUrl, grpcClientId, grpcClientSecret);

    AppIdItemAccessHandler appIdItemAccessHandler =
        new AppIdItemAccessHandler(AppIdCacheHolder.getItemAccessCache(), appIdClient, tokenProvider);

    LOGGER.info("AppId gRPC client configured (proxy): {}:{}", host, port);
    LOGGER.info("Email enrichment in downstream request (proxy): {}", isEmailRequiredInRequest);
    return ControllerFactoryProxy.createControllers(
        vertx, config, urnGenerator, appIdItemAccessHandler, isEmailRequiredInRequest);
  }

  @Override
  protected AppIdAuthHandler getAppIdAuthHandler() {
    return new AppIdAuthHandler(AppIdCacheHolder.getAppIdCache(), appIdClient, tokenProvider);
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
  protected String getNgsildPathPattern() {
    return "/ngsi-ld/v1.*";
  }

  @Override
  public void stop() {
    super.stop();
    if (appIdClient != null) {
      try {
        appIdClient.shutdown();
      } catch (InterruptedException e) {
        LOGGER.warn(
            "Interrupted while shutting down AppId gRPC client (proxy): {}", e.getMessage());
        Thread.currentThread().interrupt();
      }
    }
  }
}
