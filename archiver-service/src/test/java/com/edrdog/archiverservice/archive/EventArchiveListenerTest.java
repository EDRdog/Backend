package com.edrdog.archiverservice.archive;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 켠 채로 자격이 비면 같은 배치를 끝없이 재시도하므로 기동에서 끊는다. */
class EventArchiveListenerTest {

    @Test
    void 켰는데_자격이_비면_기동이_실패한다() {
        assertThrows(IllegalStateException.class,
                () -> new EventArchiveListener(null, null, true, "http://b", "", "sk"));
    }

    @Test
    void 꺼져_있으면_자격이_비어도_뜬다() {
        assertDoesNotThrow(() -> new EventArchiveListener(null, null, false, "http://b", "", ""));
    }
}
