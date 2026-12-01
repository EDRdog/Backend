package com.edrdog.archiverservice.archive;

import com.edrdog.archiverservice.clickhouse.ClickHouseHttp;
import com.edrdog.archiverservice.clickhouse.EventRow;
import com.edrdog.schema.Event;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * events 원본을 ClickHouse 적재와 별도 컨슈머 그룹(archiver-s3)으로 읽어 S3 호환 스토리지에 Parquet 로 먼저 쓴다.
 *
 * <p>침해는 발각까지 몇 주가 걸리는 일이 흔한데 ClickHouse 원본은 7일 TTL 로 사라진다. 예전에는 TTL 직전에
 * ClickHouse 에서 하루치를 내보냈는데, 여유가 하루라 한 번 실패하면 그날 원본을 잃었다(ADR 017, 037).
 * 이제는 Kafka 에서 바로 쓰므로 ClickHouse 의 TTL 이나 장애와 무관하다.
 *
 * <p>Parquet 변환과 업로드는 ClickHouse s3 테이블 함수에 맡긴다. 행은 요청 본문으로만 지나가고 테이블에는 남지 않는다.
 * 기본은 꺼져 있다({@code edrdog.archive.enabled}). 꺼져 있으면 리스너가 아예 시작하지 않아 그룹도 생기지 않는다.
 */
@Component
public class EventArchiveListener {

    private final ClickHouseHttp http;
    private final ObjectMapper mapper;
    private final String baseUrl;
    private final String accessKey;
    private final String secretKey;

    public EventArchiveListener(
            @Qualifier("archiveClickHouseHttp") ClickHouseHttp http,
            ObjectMapper mapper,
            @Value("${edrdog.archive.enabled}") boolean enabled,
            @Value("${edrdog.archive.base-url}") String baseUrl,
            @Value("${edrdog.archive.access-key}") String accessKey,
            @Value("${edrdog.archive.secret-key}") String secretKey) {
        // 자격이 비면 S3 인증 오류로 같은 배치를 끝없이 재시도한다. 켠 채로 설정이 덜 됐으면 기동에서 끊는다.
        if (enabled && (accessKey.isBlank() || secretKey.isBlank())) {
            throw new IllegalStateException("아카이빙이 켜졌는데 ARCHIVE_ACCESS_KEY/ARCHIVE_SECRET_KEY 가 비어 있다.");
        }
        this.http = http;
        this.mapper = mapper;
        this.baseUrl = baseUrl;
        this.accessKey = accessKey;
        this.secretKey = secretKey;
    }

    // 파일이 작으면 S3 요청 수와 읽는 비용이 늘어서, poll 하나를 크게 받아 파일 하나로 쓴다.
    // ponytail: 크기·대기 상한은 측정 없이 잡은 값. 트래픽이 정해지면 파일 크기를 보고 조정한다.
    @KafkaListener(
            id = "event-archive",
            topics = "${edrdog.kafka.events-topic}",
            groupId = "archiver-s3",
            containerFactory = "archiveListenerContainerFactory",
            autoStartup = "${edrdog.archive.enabled}",
            properties = {
                    "max.poll.records=20000",
                    "max.partition.fetch.bytes=4194304",
                    "fetch.min.bytes=1048576",
                    "fetch.max.wait.ms=${edrdog.archive.max-wait-ms}"
            })
    public void onEvents(List<ConsumerRecord<String, Event>> records) {
        if (records.isEmpty()) {
            return;
        }
        // 재시도는 같은 배치를 다시 받으므로 첫 레코드 위치로 정한 경로를 덮어쓴다.
        ConsumerRecord<String, Event> first = records.get(0);
        String url = ArchiveSql.objectUrl(baseUrl, first.timestamp(), first.partition(), first.offset());
        String rows = records.stream().map(this::toJson).collect(Collectors.joining("\n"));
        http.execute(ArchiveSql.insert(url, accessKey, secretKey) + "\n" + rows);
    }

    // Kafka 위치를 같이 남겨 재전달로 겹친 레코드를 읽는 쪽에서 걸러낼 수 있게 한다.
    private String toJson(ConsumerRecord<String, Event> record) {
        Map<String, Object> row = EventRow.toMap(record.value());
        row.put("kafka_partition", record.partition());
        row.put("kafka_offset", record.offset());
        row.put("kafka_ts", record.timestamp());
        try {
            return mapper.writeValueAsString(row);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("아카이브 행 직렬화 실패: " + record.value(), e);
        }
    }
}
