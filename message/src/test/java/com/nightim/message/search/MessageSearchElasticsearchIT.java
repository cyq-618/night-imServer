package com.nightim.message.search;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.message.search.config.MessageSearchProperties;
import com.nightim.message.search.dto.MessageSearchDocument;
import com.nightim.message.search.dto.MessageSearchHit;
import com.nightim.message.search.dto.MessageSearchPage;
import com.nightim.message.search.dto.MessageSearchQuery;
import com.nightim.message.search.store.ElasticsearchMessageSearchStore;
import java.util.List;
import org.apache.http.HttpHost;
import org.elasticsearch.client.Request;
import org.elasticsearch.client.RestClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * 真实 ES 集成用例，默认跳过。设置 NIGHT_IM_ES_URIS 后运行： NIGHT_IM_ES_URIS=http://192.168.10.111:9200 .\mvnw.cmd
 * -pl message test "-Dtest=MessageSearchElasticsearchIT"
 */
@EnabledIfEnvironmentVariable(named = "NIGHT_IM_ES_URIS", matches = ".+")
class MessageSearchElasticsearchIT {

  @Test
  void indexesSearchesFiltersAndRecalls() throws Exception {
    String uri = System.getenv("NIGHT_IM_ES_URIS");
    String index = "nightim_message_it_" + System.currentTimeMillis();
    RestClient client = RestClient.builder(HttpHost.create(uri)).build();
    try {
      ElasticsearchMessageSearchStore store =
          new ElasticsearchMessageSearchStore(
              client,
              new MessageSearchProperties(
                  true, List.of(uri), index, "standard", 20, 50, 200, 1000, 5000),
              new ObjectMapper());

      store.index(
          new MessageSearchDocument(
              "m-1",
              1L,
              200L,
              "GROUP",
              5L,
              10L,
              "TEXT",
              "hello elasticsearch",
              null,
              null,
              null,
              1000L,
              false,
              null));
      store.index(
          new MessageSearchDocument(
              "m-2",
              1L,
              200L,
              "GROUP",
              6L,
              11L,
              "FILE",
              null,
              "report.pdf",
              1024L,
              "application/pdf",
              2000L,
              false,
              null));
      refresh(client, index);

      MessageSearchPage textPage =
          store.search(
              new MessageSearchQuery(
                  1L, List.of(200L), "hello", null, null, null, null, null, 20, null));
      assertThat(textPage.items()).extracting(MessageSearchHit::messageId).contains("m-1");

      MessageSearchPage filePage =
          store.search(
              new MessageSearchQuery(
                  1L, List.of(200L), "report", null, null, true, null, null, 20, null));
      assertThat(filePage.items()).extracting(MessageSearchHit::messageId).contains("m-2");

      MessageSearchPage otherTenant =
          store.search(
              new MessageSearchQuery(
                  2L, List.of(200L), "hello", null, null, null, null, null, 20, null));
      assertThat(otherTenant.items()).isEmpty();

      store.markRecalled(1L, "m-1", 3000L);
      refresh(client, index);
      MessageSearchPage afterRecall =
          store.search(
              new MessageSearchQuery(
                  1L, List.of(200L), "hello", null, null, null, null, null, 20, null));
      assertThat(afterRecall.items()).extracting(MessageSearchHit::messageId).doesNotContain("m-1");
    } finally {
      try {
        client.performRequest(new Request("DELETE", "/" + index));
      } catch (Exception ignored) {
        // 清理失败不掩盖主断言。
      }
      client.close();
    }
  }

  private static void refresh(RestClient client, String index) throws Exception {
    Request request = new Request("POST", "/" + index + "/_refresh");
    client.performRequest(request);
  }
}
