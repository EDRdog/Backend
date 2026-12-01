package com.edrdog.archiverservice.archive;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 아카이빙 SQL 생성 순수 로직. 파일 경로가 배치의 첫 레코드 위치로 정해져야 재시도가 같은 파일을 덮어쓴다.
 */
class ArchiveSqlTest {

    /** 2026-08-04T10:00:00Z */
    private static final long KAFKA_TS = 1785837600000L;

    @Test
    void 경로는_적재일과_첫_레코드_위치로_정해진다() {
        assertEquals("http://minio:9000/edrdog-archive/events/dt=2026-08-04/p2-o1500.parquet",
                ArchiveSql.objectUrl("http://minio:9000/edrdog-archive", KAFKA_TS, 2, 1500));
    }

    /** 설정값 끝에 슬래시가 붙어 오면 경로가 갈려 같은 배치가 두 곳에 쌓인다. */
    @Test
    void 베이스_끝_슬래시가_있어도_같은_경로() {
        assertEquals(ArchiveSql.objectUrl("http://minio:9000/edrdog-archive", KAFKA_TS, 0, 1),
                ArchiveSql.objectUrl("http://minio:9000/edrdog-archive/", KAFKA_TS, 0, 1));
    }

    /** 날짜는 UTC 기준. 시간대가 섞이면 자정 근처 배치가 엉뚱한 날 폴더로 간다. */
    @Test
    void 날짜는_UTC_기준() {
        long justBeforeMidnightUtc = 1785887999000L; // 2026-08-04T23:59:59Z
        assertTrue(ArchiveSql.objectUrl("http://b", justBeforeMidnightUtc, 0, 0).contains("dt=2026-08-04"));
    }

    @Test
    void 요청_본문의_행을_Parquet로_쓴다() {
        String sql = ArchiveSql.insert("http://b/x.parquet", "ak", "sk");
        assertTrue(sql.startsWith("INSERT INTO FUNCTION s3('http://b/x.parquet', 'ak', 'sk', 'Parquet', "), sql);
        assertTrue(sql.endsWith("FORMAT JSONEachRow"), sql);
    }

    /** 재전달로 같은 레코드가 두 파일에 들어가도 읽는 쪽이 (partition, offset) 으로 걸러낼 수 있어야 한다. */
    @Test
    void Kafka_위치를_컬럼으로_남긴다() {
        String sql = ArchiveSql.insert("http://b/x.parquet", "ak", "sk");
        assertTrue(sql.contains("kafka_partition UInt32"), sql);
        assertTrue(sql.contains("kafka_offset UInt64"), sql);
    }

    /** 이게 없으면 재시도가 같은 경로에 쓸 때 INSERT 가 실패한다. */
    @Test
    void 같은_경로에_다시_쓰면_덮어쓴다() {
        assertTrue(ArchiveSql.insert("http://b/x.parquet", "ak", "sk").contains("s3_truncate_on_insert = 1"));
    }

    /** 버전마다 기본값이 달라, 빠지면 다른 도구가 문자열 컬럼을 바이트로 읽을 수 있다. */
    @Test
    void 문자열은_문자열로_쓴다() {
        assertTrue(ArchiveSql.insert("http://b/x.parquet", "ak", "sk").contains("output_format_parquet_string_as_string = 1"));
    }

    /** 키에 작은따옴표가 있으면 SQL 문자열이 그 자리에서 끊겨 문법 오류가 난다. */
    @Test
    void 작은따옴표가_든_키는_이스케이프된다() {
        String sql = ArchiveSql.insert("http://b/x.parquet", "a'k", "s'k");
        assertTrue(sql.contains("'a''k'"), sql);
        assertTrue(sql.contains("'s''k'"), sql);
    }
}
