package com.edrdog.archiverservice.archive;

import com.edrdog.archiverservice.alert.AlertClickHouseWriter;
import com.edrdog.archiverservice.clickhouse.ClickHouseHttp;
import com.edrdog.archiverservice.clickhouse.ClickHouseWriter;
import com.edrdog.schema.Event;
import com.edrdog.schema.EventSerializer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.List;
import java.util.Map;
import org.mockito.ArgumentCaptor;

import static org.mockito.ArgumentMatchers.anyString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

/**
 * events 에 실제로 메시지를 흘려 아카이브 리스너가 받아 S3 쓰기 SQL 까지 만드는지 본다.
 * 리스너 시그니처 문제는 기동에서는 안 보이고 레코드가 올 때만 터진다(#247). ClickHouse 는 목으로 둔다.
 */
@SpringBootTest(properties = {
        "edrdog.archive.enabled=true",
        "edrdog.archive.base-url=http://minio:9000/edrdog-archive",
        "edrdog.archive.access-key=ak",
        "edrdog.archive.secret-key=sk",
        "edrdog.archive.max-wait-ms=100",          // 한 건만 보내므로 1MB 를 기다리지 않게 한다
        "spring.kafka.consumer.auto-offset-reset=earliest",
        "management.tracing.enabled=false",
        "management.otlp.metrics.export.enabled=false",
})
@EmbeddedKafka(partitions = 1, topics = "events")
class EventArchiveListenerKafkaTest {

    @Autowired
    EmbeddedKafkaBroker broker;

    @MockitoBean(name = "archiveClickHouseHttp")
    ClickHouseHttp http;

    // 부팅 시 스키마를 확인하느라 http.query 결과를 읽는다. 목 응답(null)으로는 기동이 깨져서 같이 목으로 둔다.
    @MockitoBean
    ClickHouseWriter writer;

    @MockitoBean
    AlertClickHouseWriter alertWriter;

    /**
     * 원본 보존이 목적이라 실패한 배치를 건너뛰면 안 된다. 기본 에러 핸들러는 10번 실패하면 커밋하고 넘어가는데,
     * 여기서는 같은 배치를 같은 경로로 다시 써야 한다. 재시도 간격(10초) 때문에 이 테스트는 10초 넘게 걸린다.
     */
    @Test
    void 쓰기가_실패하면_같은_배치를_같은_경로로_다시_쓴다() {
        doThrow(new IllegalStateException("S3 일시 장애")).doNothing().when(http).execute(anyString());

        send("events", "host-retry");

        // 두 테스트가 브로커를 같이 써서 오프셋은 실행 순서에 따라 달라진다. 경로 값 대신 두 번이 같은지 본다.
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(http, timeout(30_000).times(2)).execute(sql.capture());
        List<String> calls = sql.getAllValues();
        assertEquals(calls.get(0), calls.get(1));
        org.junit.jupiter.api.Assertions.assertTrue(calls.get(0).contains("\"host\":\"host-retry\""), calls.get(0));
    }

    @Test
    void 발행한_이벤트가_Parquet_파일_쓰기로_넘어간다() {
        send("events", "host-1");

        // 실패하면 리스너가 레코드를 못 받았거나(파라미터 해석 실패) 꺼진 채로 떠 있는 것이다.
        verify(http, timeout(15_000)).execute(argThat((String sql) ->
                sql.startsWith("INSERT INTO FUNCTION s3('http://minio:9000/edrdog-archive/events/dt=")
                        && sql.contains("/p0-o")
                        && sql.contains("\"host\":\"host-1\"")
                        && sql.contains("\"kafka_offset\":")));
    }

    private void send(String topic, String host) {
        Event event = Event.newBuilder()
                .setHost(host)
                .setType("process")
                .setTs(1700000000000L)
                .setTenantId("99")
                .build();

        try (var producer = new KafkaProducer<String, Event>(
                Map.of("bootstrap.servers", broker.getBrokersAsString()),
                new StringSerializer(), new EventSerializer())) {
            producer.send(new ProducerRecord<>(topic, host, event));
            producer.flush();
        }
    }
}
