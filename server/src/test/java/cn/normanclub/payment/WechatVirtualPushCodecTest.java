package cn.normanclub.payment;

import cn.normanclub.common.ApiException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class WechatVirtualPushCodecTest {
    // Official safe-mode JSON example from the WeChat mini-program message-push docs.
    private static final String EXAMPLE_APP_ID = "wxba5fad812f8e6fb9";
    private static final String MESSAGE_TIMESTAMP = "1714112445";
    private static final String MESSAGE_NONCE = "415670741";
    private static final String MESSAGE_SIGNATURE = "046e02f8204d34f8ba5fa3b1db94908f3df2e9b3";
    private static final String CIPHERTEXT = "+qdx1OKCy+5JPCBFWw70tm0fJGb2Jmeia4FCB7kao+/Q5c/ohsOzQHi8khUOb05JCpj0JB4RvQMkUyus8TPxLKJGQqcvZqzDpVzazhZv6JsXUnnR8XGT740XgXZUXQ7vJVnAG+tE8NUd4yFyjPy7GgiaviNrlCTj+l5kdfMuFUPpRSrfMZuMcp3Fn2Pede2IuQrKEYwKSqFIZoNqJ4M8EajAsjLY2km32IIjdf8YL/P50F7mStwntrA2cPDrM1kb6mOcfBgRtWygb3VIYnSeOBrebufAlr7F9mFUPAJGj04=";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static WechatVirtualPushCodec codec(long epochSecond) {
        return new WechatVirtualPushCodec("AAAAA", "A".repeat(43),
                Clock.fixed(Instant.ofEpochSecond(epochSecond), ZoneOffset.UTC), JSON);
    }

    private static byte[] envelope(String encrypted) {
        return JSON.writeValueAsBytes(JSON.createObjectNode().put("Encrypt", encrypted));
    }

    @Test
    void echoesOfficialHandshakeOnlyWhenSignatureMatches() {
        WechatVirtualPushCodec codec = codec(1714036504L);
        String echo = "4375120948345356249";
        String signature = "f464b24fc39322e44b38aa78f5edd27bd1441696";

        assertEquals(echo, codec.echo("1714036504", "1514711492", signature, echo));
        assertEquals(403, assertThrows(ApiException.class,
                () -> codec.echo("1714036504", "1514711493", signature, echo)).status);
    }

    @Test
    void verifiesAndDecryptsOfficialMessageAndRejectsAChangedAppId() {
        WechatVirtualPushCodec codec = codec(Long.parseLong(MESSAGE_TIMESTAMP));
        JsonNode event = codec.decrypt(MESSAGE_TIMESTAMP, MESSAGE_NONCE, MESSAGE_SIGNATURE, EXAMPLE_APP_ID,
                envelope(CIPHERTEXT));

        assertEquals("debug_demo", event.path("Event").asText());
        assertEquals("hello world", event.path("debug_str").asText());
        assertEquals(403, assertThrows(ApiException.class,
                () -> codec.decrypt(MESSAGE_TIMESTAMP, MESSAGE_NONCE, MESSAGE_SIGNATURE, "wx0000000000000000",
                        envelope(CIPHERTEXT))).status);
    }

    @Test
    void rejectsAlteredCiphertextAndTimestampOutsideTheRetryWindow() {
        long sent = Long.parseLong(MESSAGE_TIMESTAMP);
        WechatVirtualPushCodec codec = codec(sent);
        assertEquals(403, assertThrows(ApiException.class,
                () -> codec.decrypt(MESSAGE_TIMESTAMP, MESSAGE_NONCE, MESSAGE_SIGNATURE, EXAMPLE_APP_ID,
                        envelope("A" + CIPHERTEXT.substring(1)))).status);

        WechatVirtualPushCodec stale = codec(sent + 86_401);
        assertEquals(403, assertThrows(ApiException.class,
                () -> stale.decrypt(MESSAGE_TIMESTAMP, MESSAGE_NONCE, MESSAGE_SIGNATURE, EXAMPLE_APP_ID,
                        envelope(CIPHERTEXT))).status);
    }
}
