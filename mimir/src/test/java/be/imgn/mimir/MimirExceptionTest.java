package be.imgn.mimir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;

class MimirExceptionTest {

    @Test
    void carriesSqlStateAndMessage() {
        var e = new MimirException(SqlState.SYNTAX_ERROR, "syntax error at or near \"FORM\"");

        assertThat(e.sqlState()).isEqualTo("42601");
        assertThat(e).hasMessage("syntax error at or near \"FORM\"").hasNoCause();
    }

    @Test
    void rejectsMalformedSqlState() {
        assertThatIllegalArgumentException().isThrownBy(() -> new MimirException("42", "nope"));
    }
}
