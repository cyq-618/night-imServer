package com.nightim.message.search.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nightim.message.search.config.MessageSearchProperties;
import com.nightim.message.search.dto.BulkIndexResult;
import com.nightim.message.search.dto.MessageSearchDocument;
import com.nightim.message.search.dto.MessageSearchHit;
import com.nightim.message.search.dto.MessageSearchPage;
import com.nightim.message.search.dto.MessageSearchQuery;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.http.entity.ContentType;
import org.apache.http.entity.StringEntity;
import org.apache.http.util.EntityUtils;
import org.elasticsearch.client.Request;
import org.elasticsearch.client.Response;
import org.elasticsearch.client.ResponseException;
import org.elasticsearch.client.RestClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** ES 索引读写。索引只存消息派生字段，不存权威正文的副本作为业务读取来源。 索引创建失败时搜索返回 50301；发送/撤回的索引写入只记录日志，不影响主链路。 */
public class ElasticsearchMessageSearchStore implements MessageSearchStore {

  private static final Logger log = LoggerFactory.getLogger(ElasticsearchMessageSearchStore.class);

  private static final long RETRY_BACKOFF_MS = 30_000L;
  private static final int SNIPPET_LENGTH = 120;

  private final RestClient client;
  private final MessageSearchProperties properties;
  private final ObjectMapper objectMapper;
  private final AtomicBoolean indexReady = new AtomicBoolean(false);

  private volatile long nextIndexAttemptAt;

  /** 创建 ES 搜索存储并尝试初始化索引。 */
  public ElasticsearchMessageSearchStore(
      RestClient client, MessageSearchProperties properties, ObjectMapper objectMapper) {
    this.client = client;
    this.properties = properties;
    this.objectMapper = objectMapper;
    ensureIndex();
  }

  /** 搜索可用性取决于索引是否已就绪；ES 不可用时调用方返回 50301。 */
  @Override
  public boolean available() {
    return ensureIndex();
  }

  /** 写入单条索引文档；索引不可用或写入失败时抛 50301，由调用方决定是否降级。 */
  @Override
  public void index(MessageSearchDocument document) {
    if (!ensureIndex()) {
      throw unavailable(null);
    }
    try {
      Request request =
          new Request("PUT", "/" + properties.index() + "/_doc/" + document.messageUuid());
      request.setJsonEntity(objectMapper.writeValueAsString(document));
      client.performRequest(request);
    } catch (Exception e) {
      throw unavailable(e);
    }
  }

  /** 用局部更新标记撤回并清空正文/附件字段；文档尚不存在或 ES 失败只记日志。 */
  @Override
  public void markRecalled(long tenantId, String messageUuid, long recalledAt) {
    if (!ensureIndex()) {
      return;
    }
    try {
      ObjectNode body = objectMapper.createObjectNode();
      ObjectNode doc = body.putObject("doc");
      doc.put("recalled", true);
      doc.put("recalled_at", recalledAt);
      doc.putNull("text");
      doc.putNull("file_name");
      doc.putNull("content_type");
      doc.putNull("file_size");
      Request request = new Request("POST", "/" + properties.index() + "/_update/" + messageUuid);
      request.setJsonEntity(body.toString());
      client.performRequest(request);
    } catch (ResponseException e) {
      if (e.getResponse().getStatusLine().getStatusCode() == 404) {
        // 消息尚未进入索引，重建接口会以撤回状态补建。
        return;
      }
      log.warn(
          "Recall index update failed: tenantId={}, messageId={}, error={}",
          tenantId,
          messageUuid,
          e.toString());
    } catch (Exception e) {
      log.warn(
          "Recall index update failed: tenantId={}, messageId={}, error={}",
          tenantId,
          messageUuid,
          e.toString());
    }
  }

  /** NDJSON 批量建索引，返回成功与失败条数；整体失败时抛 50301。 */
  @Override
  public BulkIndexResult bulkIndex(List<MessageSearchDocument> documents) {
    if (documents.isEmpty()) {
      return new BulkIndexResult(0, 0);
    }
    if (!ensureIndex()) {
      throw unavailable(null);
    }
    try {
      StringBuilder body = new StringBuilder();
      for (MessageSearchDocument document : documents) {
        body.append("{\"index\":{\"_index\":\"")
            .append(properties.index())
            .append("\",\"_id\":\"")
            .append(document.messageUuid())
            .append("\"}}\n");
        body.append(objectMapper.writeValueAsString(document)).append('\n');
      }
      Request request = new Request("POST", "/_bulk");
      request.setEntity(
          new StringEntity(
              body.toString(), ContentType.create("application/x-ndjson", StandardCharsets.UTF_8)));
      Response response = client.performRequest(request);
      JsonNode root = objectMapper.readTree(response.getEntity().getContent());
      int failed = 0;
      if (root.path("errors").asBoolean(false)) {
        for (JsonNode item : root.path("items")) {
          if (item.path("index").has("error")) {
            failed++;
          }
        }
      }
      return new BulkIndexResult(documents.size() - failed, failed);
    } catch (Exception e) {
      throw unavailable(e);
    }
  }

  /** 执行带权限与撤回过滤的查询，返回命中页与下一页游标；不可用或异常抛 50301。 */
  @Override
  public MessageSearchPage search(MessageSearchQuery query) {
    if (!ensureIndex()) {
      throw unavailable(null);
    }
    try {
      Request request = new Request("POST", "/" + properties.index() + "/_search");
      request.setJsonEntity(searchBody(query).toString());
      Response response = client.performRequest(request);
      return parsePage(response, query.limit());
    } catch (Exception e) {
      throw unavailable(e);
    }
  }

  /** 懒创建索引；失败后 30 秒内不再尝试，期间所有搜索请求按不可用降级。 */
  private boolean ensureIndex() {
    if (indexReady.get()) {
      return true;
    }
    long now = System.currentTimeMillis();
    if (now < nextIndexAttemptAt) {
      return false;
    }
    synchronized (this) {
      if (indexReady.get()) {
        return true;
      }
      if (System.currentTimeMillis() < nextIndexAttemptAt) {
        return false;
      }
      try {
        Request request = new Request("PUT", "/" + properties.index());
        request.setJsonEntity(indexDefinition());
        client.performRequest(request);
        indexReady.set(true);
        log.info("Search index created: {}", properties.index());
        return true;
      } catch (ResponseException e) {
        String body = responseBody(e);
        if (e.getResponse().getStatusLine().getStatusCode() == 400
            && body.contains("resource_already_exists_exception")) {
          indexReady.set(true);
          return true;
        }
        markUnavailable(e);
      } catch (Exception e) {
        markUnavailable(e);
      }
      return false;
    }
  }

  /** 标记索引暂不可用并进入 30 秒冷却。 */
  private void markUnavailable(Exception e) {
    nextIndexAttemptAt = System.currentTimeMillis() + RETRY_BACKOFF_MS;
    log.warn("Search index unavailable: index={}, error={}", properties.index(), e.toString());
  }

  /** 索引定义；file_name.parts 用模式分词解决文件名被当成整词无法命中的问题。 */
  private String indexDefinition() {
    ObjectNode root = objectMapper.createObjectNode();
    ObjectNode settings = root.putObject("settings");
    settings.put("number_of_shards", 1);
    settings.put("number_of_replicas", 0);
    // standard 分词不按点号切分，"report.pdf" 会被当成一个整词，导致搜 report 命中不了文件名。
    // parts 子字段按非字母数字切开，保留中文连续片段，专门服务文件名检索。
    settings
        .putObject("analysis")
        .putObject("analyzer")
        .putObject("file_name_parts")
        .put("type", "custom")
        .put("tokenizer", "pattern")
        .put("pattern", "[^\\p{L}\\p{N}]+")
        .putArray("filter")
        .add("lowercase");
    ObjectNode propertiesNode = root.putObject("mappings").putObject("properties");

    propertiesNode.putObject("message_uuid").put("type", "keyword");
    propertiesNode.putObject("tenant_id").put("type", "long");
    propertiesNode.putObject("conversation_id").put("type", "long");
    propertiesNode.putObject("conversation_type").put("type", "keyword");
    propertiesNode.putObject("seq").put("type", "long");
    propertiesNode.putObject("sender_member_id").put("type", "long");
    propertiesNode.putObject("msg_type").put("type", "keyword");

    ObjectNode text = propertiesNode.putObject("text");
    text.put("type", "text");
    text.put("analyzer", properties.analyzer());

    ObjectNode fileName = propertiesNode.putObject("file_name");
    fileName.put("type", "text");
    fileName.put("analyzer", properties.analyzer());
    ObjectNode fileNameFields = fileName.putObject("fields");
    fileNameFields.putObject("keyword").put("type", "keyword").put("ignore_above", 256);
    fileNameFields.putObject("parts").put("type", "text").put("analyzer", "file_name_parts");

    propertiesNode.putObject("content_type").put("type", "keyword");
    propertiesNode.putObject("file_size").put("type", "long");

    ObjectNode createdAt = propertiesNode.putObject("created_at");
    createdAt.put("type", "date");
    createdAt.put("format", "epoch_millis");

    propertiesNode.putObject("recalled").put("type", "boolean");

    ObjectNode recalledAt = propertiesNode.putObject("recalled_at");
    recalledAt.put("type", "date");
    recalledAt.put("format", "epoch_millis");

    return root.toString();
  }

  /** 构建查询体：租户/会话/撤回过滤 + 组合条件 + 排序与高亮，已撤回消息不返回。 */
  private ObjectNode searchBody(MessageSearchQuery query) {
    ObjectNode root = objectMapper.createObjectNode();
    root.put("size", query.limit());
    root.put("track_total_hits", false);

    ObjectNode bool = root.putObject("query").putObject("bool");
    ArrayNode filter = bool.putArray("filter");
    filter.addObject().putObject("term").put("tenant_id", query.tenantId());

    ObjectNode terms = filter.addObject().putObject("terms");
    ArrayNode conversationIds = terms.putArray("conversation_id");
    for (Long conversationId : query.conversationIds()) {
      conversationIds.add(conversationId);
    }

    // 已撤回消息不进入搜索结果，避免正文通过搜索重新暴露。
    filter.addObject().putObject("term").put("recalled", false);

    if (query.senderMemberId() != null) {
      filter.addObject().putObject("term").put("sender_member_id", query.senderMemberId());
    }
    if (query.msgType() != null) {
      filter.addObject().putObject("term").put("msg_type", query.msgType());
    }
    if (Boolean.TRUE.equals(query.hasAttachment())) {
      filter.addObject().putObject("exists").put("field", "file_name");
    } else if (Boolean.FALSE.equals(query.hasAttachment())) {
      ObjectNode not = filter.addObject().putObject("bool");
      not.putArray("must_not").addObject().putObject("exists").put("field", "file_name");
    }
    if (query.startTime() != null || query.endTime() != null) {
      ObjectNode range = filter.addObject().putObject("range").putObject("created_at");
      if (query.startTime() != null) {
        range.put("gte", query.startTime());
      }
      if (query.endTime() != null) {
        range.put("lte", query.endTime());
      }
    }

    if (query.keyword() != null) {
      ObjectNode multiMatch = bool.putArray("must").addObject().putObject("multi_match");
      multiMatch.put("query", query.keyword());
      ArrayNode fields = multiMatch.putArray("fields");
      fields.add("text^2");
      fields.add("file_name^1.5");
      fields.add("file_name.parts^1.5");
      multiMatch.put("type", "best_fields");
      multiMatch.put("operator", "and");
    }

    ArrayNode sort = root.putArray("sort");
    sort.addObject().putObject("created_at").put("order", "desc");
    sort.addObject().putObject("seq").put("order", "desc");
    sort.addObject().putObject("message_uuid").put("order", "asc");

    if (query.searchAfter() != null && !query.searchAfter().isEmpty()) {
      root.set("search_after", objectMapper.valueToTree(query.searchAfter()));
    }

    ObjectNode highlight = root.putObject("highlight");
    highlight.putArray("pre_tags").add("[[H]]");
    highlight.putArray("post_tags").add("[[/H]]");
    ObjectNode highlightFields = highlight.putObject("fields");
    highlightFields
        .putObject("text")
        .put("fragment_size", SNIPPET_LENGTH)
        .put("number_of_fragments", 1);
    highlightFields
        .putObject("file_name")
        .put("fragment_size", SNIPPET_LENGTH)
        .put("number_of_fragments", 1);
    return root;
  }

  /** 解析命中并生成下一页游标；结果不足一页时清空游标表示已到底。 */
  private MessageSearchPage parsePage(Response response, int limit) throws IOException {
    JsonNode root = objectMapper.readTree(response.getEntity().getContent());
    JsonNode hits = root.path("hits").path("hits");
    List<MessageSearchHit> items = new ArrayList<>(hits.size());
    String nextCursor = null;
    for (JsonNode hit : hits) {
      JsonNode source = hit.path("_source");
      items.add(
          new MessageSearchHit(
              source.path("message_uuid").asText(),
              source.path("conversation_id").asLong(),
              source.path("conversation_type").asText(),
              source.path("seq").asLong(),
              source.path("sender_member_id").asLong(),
              source.path("msg_type").asText(),
              snippet(hit, source),
              textOrNull(source, "file_name"),
              source.path("file_size").isNumber() ? source.path("file_size").asLong() : null,
              textOrNull(source, "content_type"),
              source.path("created_at").asLong()));
      JsonNode sort = hit.path("sort");
      if (sort.isArray() && sort.size() > 0) {
        nextCursor =
            Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(objectMapper.writeValueAsBytes(sort));
      }
    }
    if (items.size() < limit) {
      nextCursor = null;
    }
    return new MessageSearchPage(items, nextCursor);
  }

  /** 优先用高亮片段，否则取正文或文件名按长度截断，避免返回整段内容。 */
  private String snippet(JsonNode hit, JsonNode source) {
    JsonNode highlight = hit.path("highlight");
    String highlighted = firstHighlight(highlight, "text");
    if (highlighted == null) {
      highlighted = firstHighlight(highlight, "file_name");
    }
    if (highlighted != null) {
      return highlighted;
    }
    String body = textOrNull(source, "text");
    if (body == null) {
      body = textOrNull(source, "file_name");
    }
    if (body == null) {
      return "";
    }
    return body.length() <= SNIPPET_LENGTH ? body : body.substring(0, SNIPPET_LENGTH) + "...";
  }

  /** 取指定字段的首个高亮片段。 */
  private static String firstHighlight(JsonNode highlight, String field) {
    JsonNode values = highlight.path(field);
    return values.isArray() && values.size() > 0 ? values.get(0).asText() : null;
  }

  /** 读取文本字段，缺失或 null 返回 null。 */
  private static String textOrNull(JsonNode source, String field) {
    JsonNode value = source.path(field);
    return value.isMissingNode() || value.isNull() ? null : value.asText();
  }

  /** 读取异常响应体，读取失败返回空串。 */
  private static String responseBody(ResponseException e) {
    try {
      if (e.getResponse().getEntity() == null) {
        return "";
      }
      return EntityUtils.toString(e.getResponse().getEntity(), StandardCharsets.UTF_8);
    } catch (Exception ignored) {
      return "";
    }
  }

  /** 构造搜索服务不可用异常。 */
  private static BusinessException unavailable(Throwable cause) {
    if (cause == null) {
      return new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "搜索服务不可用", null);
    }
    return new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "搜索服务不可用", cause);
  }
}
