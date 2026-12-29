package org.cdpg.dx.rs.download.service;

import io.vertx.core.Future;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.streams.ReadStream;
import org.cdpg.dx.essearch.model.SearchQuery;
import org.cdpg.dx.rs.download.model.GetRequestModel;
import org.cdpg.dx.validations.allowedattributes.AllowedAttributes;

public interface DownloadService {
  Future<ReadStream<Buffer>> streamElasticDataCsvScroll(
      GetRequestModel getRequestModel, AllowedAttributes allowedAttributes);

  Future<ReadStream<Buffer>> streamElasticDataCsvScroll(
      SearchQuery searchQuery, String id, AllowedAttributes allowedAttributes);
}
