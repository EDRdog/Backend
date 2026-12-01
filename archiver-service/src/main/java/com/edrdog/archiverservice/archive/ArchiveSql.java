package com.edrdog.archiverservice.archive;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

/**
 * events 배치를 S3 호환 스토리지에 Parquet 한 파일로 쓰는 SQL 생성(순수).
 *
 * <p>경로가 배치 첫 레코드의 (partition, offset) 으로 정해지고 {@code s3_truncate_on_insert} 로 덮어쓰기 때문에,
 * 같은 배치를 재시도하면 파일이 늘지 않고 같은 파일을 다시 쓴다.
 */
public final class ArchiveSql {

    /** events 테이블 컬럼에 Kafka 위치를 더한다. 재전달로 같은 레코드가 두 파일에 들어가면 (partition, offset) 으로 걸러낸다. */
    static final String STRUCTURE = "host String, tenant_id String, type String, ts UInt64, process String, "
            + "parent String, cmdline String, dest_ip String, dest_port UInt16, domain String, detail String, "
            + "sha256 String, kafka_partition UInt32, kafka_offset UInt64, kafka_ts UInt64";

    private ArchiveSql() {
    }

    /** 적재일(UTC) 폴더 아래, 첫 레코드 위치로 파일 이름을 정한다. 설정값 끝 슬래시는 경로가 갈리지 않게 떼어낸다. */
    public static String objectUrl(String baseUrl, long kafkaTs, int partition, long offset) {
        String base = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        LocalDate day = Instant.ofEpochMilli(kafkaTs).atZone(ZoneOffset.UTC).toLocalDate();
        return base + "/events/dt=" + day + "/p" + partition + "-o" + offset + ".parquet";
    }

    /** 요청 본문 다음 줄부터 오는 JSONEachRow 행을 ClickHouse 가 Parquet 로 바꿔 S3 에 쓴다. 테이블은 거치지 않는다. */
    public static String insert(String objectUrl, String accessKey, String secretKey) {
        return "INSERT INTO FUNCTION s3("
                + quote(objectUrl) + ", "
                + quote(accessKey) + ", "
                + quote(secretKey) + ", "
                + "'Parquet', "
                + quote(STRUCTURE) + ")"
                // 문자열 컬럼을 바이트가 아닌 문자열로 쓴다. 버전마다 기본값이 달라 Athena·pandas 가 바이트로 읽을 수 있다.
                + " SETTINGS s3_truncate_on_insert = 1, output_format_parquet_string_as_string = 1"
                + " FORMAT JSONEachRow";
    }

    // 값에 작은따옴표가 있으면 문자열이 그 자리에서 끊겨 문법 오류가 난다. ClickHouse 는 '' 로 이스케이프한다.
    private static String quote(String value) {
        return "'" + value.replace("'", "''") + "'";
    }
}
