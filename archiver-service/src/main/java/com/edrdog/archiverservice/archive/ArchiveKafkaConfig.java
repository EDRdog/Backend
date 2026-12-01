package com.edrdog.archiverservice.archive;

import com.edrdog.archiverservice.clickhouse.ClickHouseHttp;
import com.edrdog.schema.Event;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

/**
 * 아카이빙 전용 리스너 팩토리. 역직렬화 같은 소비 설정은 전역(spring.kafka.consumer)을 그대로 쓰고,
 * 실패 처리만 ClickHouse 적재와 다르게 둔다.
 */
@Configuration
public class ArchiveKafkaConfig {

    /**
     * 아카이브 전용 ClickHouse 접속. 한 번에 최대 20,000건을 Parquet 로 바꿔 S3 에 올린 뒤에야 응답이 오므로
     * 적재용 10초로는 모자랄 수 있다. 모자라면 같은 배치가 같은 타임아웃으로 영원히 재시도된다.
     */
    @Bean
    public ClickHouseHttp archiveClickHouseHttp(
            @Value("${edrdog.clickhouse.url}") String url,
            @Value("${edrdog.clickhouse.database}") String database,
            @Value("${edrdog.clickhouse.user}") String user,
            @Value("${edrdog.clickhouse.password}") String password,
            @Value("${edrdog.clickhouse.connect-timeout-ms}") long connectTimeoutMs,
            @Value("${edrdog.archive.read-timeout-ms}") long readTimeoutMs) {
        return new ClickHouseHttp(url, database, user, password, connectTimeoutMs, readTimeoutMs);
    }

    // 빈으로 둬야 Boot 가 Kafka 클라이언트 지표(컨슈머 랙 등)를 붙인다.
    @Bean
    public ConsumerFactory<String, Event> archiveConsumerFactory(KafkaProperties kafka) {
        return new DefaultKafkaConsumerFactory<>(kafka.buildConsumerProperties(null));
    }

    @Bean
    public ConcurrentKafkaListenerContainerFactory<String, Event> archiveListenerContainerFactory(
            ConsumerFactory<String, Event> archiveConsumerFactory) {
        ConcurrentKafkaListenerContainerFactory<String, Event> factory = new ConcurrentKafkaListenerContainerFactory<>();
        factory.setConsumerFactory(archiveConsumerFactory);
        factory.setBatchListener(true);
        // 컨슈머 하나가 파티션 3개를 다 받는다. 나눠 받으면 파일이 파티션 수만큼 잘게 쪼개진다.
        factory.setConcurrency(1);
        // 원본 보존이 목적이라 실패한 배치를 건너뛰면 안 된다. 기본 핸들러는 10번 실패하면 커밋하고 넘어간다.
        // 커밋하지 않고 계속 다시 시도하면 레코드는 Kafka 보존 기간 동안 남아 있다.
        factory.setCommonErrorHandler(new DefaultErrorHandler(new FixedBackOff(10_000, FixedBackOff.UNLIMITED_ATTEMPTS)));
        // 발행 측 traceId 를 이어받아 한 트레이스로 연결한다.
        factory.getContainerProperties().setObservationEnabled(true);
        return factory;
    }
}
