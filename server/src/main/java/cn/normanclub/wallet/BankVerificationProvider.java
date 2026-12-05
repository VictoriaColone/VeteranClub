package cn.normanclub.wallet;

import cn.normanclub.common.ApiException;
import com.aliyun.cloudauth20190307.Client;
import com.aliyun.cloudauth20190307.models.BankMetaVerifyRequest;
import com.aliyun.cloudauth20190307.models.BankMetaVerifyResponseBody;
import com.aliyun.teaopenapi.models.Config;
import com.aliyun.teautil.models.RuntimeOptions;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
public class BankVerificationProvider {
    static final String SOURCE = "aliyun_bank_meta_3";
    private final Client client;

    BankVerificationProvider(Environment env) {
        if (!env.getProperty("club.bank-verification.enabled", Boolean.class, false)) {
            client = null;
            return;
        }
        try {
            Path file = Path.of(env.getRequiredProperty("club.bank-verification.credentials-file"));
            if (!file.isAbsolute() || !Files.isRegularFile(file) || Files.size(file) > 4_096) throw new IllegalArgumentException();
            Properties keys = new Properties();
            try (var input = Files.newInputStream(file)) { keys.load(input); }
            String id = keys.getProperty("access_key_id", "").strip();
            String secret = keys.getProperty("access_key_secret", "").strip();
            if (id.isEmpty() || secret.isEmpty()) throw new IllegalArgumentException();
            client = new Client(new Config().setAccessKeyId(id).setAccessKeySecret(secret)
                .setEndpoint("cloudauth.aliyuncs.com").setProtocol("HTTPS")
                .setConnectTimeout(3_000).setReadTimeout(5_000));
        } catch (Exception ignored) {
            throw new IllegalStateException("银行卡核验服务需要有效的独立服务端凭据文件");
        }
    }

    public boolean enabled() { return client != null; }

    public void verify(String name, String residentId, String card) {
        if (!enabled()) throw unavailable();
        var request = new BankMetaVerifyRequest().setVerifyMode("VERIFY_BANK_CARD")
            .setProductType("BANK_CARD_3_META").setIdentityType("01").setParamType("normal")
            .setUserName(name).setIdentifyNum(residentId).setBankCard(card);
        BankMetaVerifyResponseBody body;
        try {
            var response = client.bankMetaVerifyWithOptions(request, new RuntimeOptions().setAutoretry(false).setMaxAttempts(1));
            if (response == null || !Integer.valueOf(200).equals(response.getStatusCode())) throw unavailable();
            body = response.getBody();
        } catch (Exception ignored) {
            // The upstream error can include the request fields.
            throw unavailable();
        }
        checkResult(body);
    }

    static void checkResult(BankMetaVerifyResponseBody body) {
        if (body == null || !"200".equals(body.getCode()) || body.getResultObject() == null) throw unavailable();
        var result = body.getResultObject();
        if ("1".equals(result.getBizCode()) && "101".equals(result.getSubCode())) return;
        if ("2".equals(result.getBizCode()) || "3".equals(result.getBizCode())) {
            throw new ApiException(422, "未能核实本人银行卡，请核对填写的信息或更换本人银行卡");
        }
        throw unavailable();
    }

    private static ApiException unavailable() { return new ApiException(503, "银行卡核验服务暂不可用，请稍后再试"); }
}
