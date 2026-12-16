package com.diseaseprediction.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import java.util.Base64;

class TraceActorIdGeneratorTest {

    @Test
    void createsAStablePseudonymWithoutReturningTheSubject() {
        String subject = "e7862492-d056-4ac7-8dc6-7dfb3a5bb5d8";
        TraceActorIdGenerator generator = new TraceActorIdGenerator(base64Key(0));

        String first = generator.forSubject(subject).orElseThrow();
        String second = generator.forSubject(subject).orElseThrow();

        assertThat(first).isEqualTo(second).matches("usr_[0-9a-f]{32}").doesNotContain(subject);
    }

    @Test
    void separatesSubjectsAndMasterKeys() {
        String subject = "e7862492-d056-4ac7-8dc6-7dfb3a5bb5d8";
        String otherSubject = "5bc6ce09-3490-4b6d-b0c0-ec95b4a81ce1";
        TraceActorIdGenerator firstKey = new TraceActorIdGenerator(base64Key(0));
        TraceActorIdGenerator secondKey = new TraceActorIdGenerator(base64Key(1));

        String pseudonym = firstKey.forSubject(subject).orElseThrow();

        assertThat(firstKey.forSubject(otherSubject).orElseThrow()).isNotEqualTo(pseudonym);
        assertThat(secondKey.forSubject(subject).orElseThrow()).isNotEqualTo(pseudonym);
    }

    @Test
    void ignoresMissingMalformedAndNoncanonicalSubjects() {
        TraceActorIdGenerator generator = new TraceActorIdGenerator(base64Key(0));

        assertThat(generator.forSubject(null)).isEmpty();
        assertThat(generator.forSubject("")).isEmpty();
        assertThat(generator.forSubject("not-a-uuid")).isEmpty();
        assertThat(generator.forSubject("1-1-1-1-1")).isEmpty();
        assertThat(generator.forSubject("E7862492-D056-4AC7-8DC6-7DFB3A5BB5D8")).isEmpty();
    }

    private static String base64Key(int firstByte) {
        byte[] key = new byte[32];
        key[0] = (byte) firstByte;
        for (int i = 1; i < key.length; i++) {
            key[i] = (byte) (i * 3);
        }
        return Base64.getEncoder().encodeToString(key);
    }
}
