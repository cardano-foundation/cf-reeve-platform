package org.cardanofoundation.lob.app.organisation.service.validation;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class LeiTest {

    @Test
    void acceptsRealLeis() {
        assertThat(Lei.isValid("506700GE1G29325QX363")).isTrue(); // GLEIF
        assertThat(Lei.isValid("HWUPKR0MPOU8FGXBT394")).isTrue();
        assertThat(Lei.isValid("9845REEVE0TEST0LEI80")).isTrue(); // the local test LEI
    }

    @Test
    void rejectsWrongCheckDigits() {
        assertThat(Lei.isValid("506700GE1G29325QX364")).isFalse();
        assertThat(Lei.isValid("506700GE1G29325QX336")).isFalse();
    }

    @Test
    void rejectsWrongFormat() {
        assertThat(Lei.isValid(null)).isFalse();
        assertThat(Lei.isValid("")).isFalse();
        assertThat(Lei.isValid("506700GE1G29325QX36")).isFalse();      // 19 characters
        assertThat(Lei.isValid("506700GE1G29325QX3633")).isFalse();    // 21 characters
        assertThat(Lei.isValid("506700ge1g29325qx363")).isFalse();     // lower case: normalise first
        assertThat(Lei.isValid("506700GE1G29325QX3A3")).isFalse();     // check digits must be digits
        assertThat(Lei.isValid("506700GE1G29325-X363")).isFalse();
    }

    @Test
    void normaliseTrimsAndUpperCases_andTurnsBlankIntoNull() {
        assertThat(Lei.normalise("  506700ge1g29325qx363 ")).isEqualTo("506700GE1G29325QX363");
        assertThat(Lei.normalise("   ")).isNull();
        assertThat(Lei.normalise(null)).isNull();
    }

}
