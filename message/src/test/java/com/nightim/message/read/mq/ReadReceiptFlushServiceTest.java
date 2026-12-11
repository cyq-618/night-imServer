package com.nightim.message.read.mq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.message.read.mapper.ImMessageReadReceiptMapper;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ReadReceiptFlushServiceTest {

  private final ImMessageReadReceiptMapper mapper = mock(ImMessageReadReceiptMapper.class);
  private final ReadReceiptFlushService service =
      new ReadReceiptFlushService(mapper, new ObjectMapper());

  @Test
  void mergesNewReadersIntoExistingArray() throws Exception {
    when(mapper.selectReadMembersForUpdate(1L, 101L)).thenReturn("[\"10\"]");
    ReadReceiptBuffer.Snapshot snapshot =
        new ReadReceiptBuffer.Snapshot(
            1L, 12L, Map.of(101L, new LinkedHashSet<>(List.of(11L, 12L))));

    service.flush(List.of(snapshot));

    verify(mapper).insertIgnoreEmpty(1L, 101L);
    ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
    verify(mapper)
        .updateReadMembers(
            org.mockito.ArgumentMatchers.eq(1L),
            org.mockito.ArgumentMatchers.eq(101L),
            json.capture());
    assertThat(new ObjectMapper().readValue(json.getValue(), List.class))
        .containsExactly("10", "11", "12");
  }

  @Test
  void writesNewArrayWhenRowWasJustCreated() throws Exception {
    when(mapper.selectReadMembersForUpdate(1L, 101L)).thenReturn("[]");
    ReadReceiptBuffer.Snapshot snapshot =
        new ReadReceiptBuffer.Snapshot(1L, 12L, Map.of(101L, new LinkedHashSet<>(List.of(11L))));

    service.flush(List.of(snapshot));

    ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
    verify(mapper)
        .updateReadMembers(
            org.mockito.ArgumentMatchers.eq(1L),
            org.mockito.ArgumentMatchers.eq(101L),
            json.capture());
    assertThat(new ObjectMapper().readValue(json.getValue(), List.class)).containsExactly("11");
  }

  @Test
  void skipsUpdateWhenAllReadersAlreadyPresent() {
    when(mapper.selectReadMembersForUpdate(1L, 101L)).thenReturn("[\"11\"]");
    ReadReceiptBuffer.Snapshot snapshot =
        new ReadReceiptBuffer.Snapshot(1L, 12L, Map.of(101L, new LinkedHashSet<>(List.of(11L))));

    service.flush(List.of(snapshot));

    verify(mapper, never())
        .updateReadMembers(anyLong(), anyLong(), org.mockito.ArgumentMatchers.anyString());
  }
}
