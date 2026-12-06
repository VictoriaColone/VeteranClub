package cn.normanclub.payment;

import cn.normanclub.common.ApiException;
import cn.normanclub.config.ClubConfig;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static cn.normanclub.common.ApiException.require;
import static cn.normanclub.payment.WechatMerchantTransferClient.invalidNotification;
import static cn.normanclub.payment.WechatMerchantTransferClient.unavailable;

/** Ordinary merchant API v3, using prior user-authorized transfers for member compensation. */
@Component
public class WechatMerchantTransferGateway {
    private static final String PREFIX = WechatMerchantTransferCredentials.PREFIX;
    private static final String BASE_PATH = "/v3/fund-app/mch-transfer";
    private static final String AUTHORIZATION_PATH = BASE_PATH + "/user-confirm-authorization";
    private static final String BILL_PATH = BASE_PATH + "/transfer-bills";
    private static final String SCENE = "1005";
    private static final Set<String> AUTHORIZATION_STATES = Set.of("WAIT_USER_CONFIRM", "TAKING_EFFECT", "CLOSED");
    private static final Set<String> TRANSFER_STATES = Set.of("ACCEPTED", "PROCESSING", "WAIT_USER_CONFIRM",
        "TRANSFERING", "SUCCESS", "FAIL", "CANCELING", "CANCELLED");
    private final String miniAppId;
    private final String merchantId;
    private final String authorizationNotifyUrl;
    private final boolean jobsEnabled;
    private final int singleLimitFen;
    private final int userDailyLimitFen;
    private final int merchantDailyLimitFen;
    private final WechatMerchantTransferClient client;

    public record Authorization(String requestNo, String appId, String openId, String authorizationId, String state,
                                String packageInfo, Long createdAt, Long authorizedAt, Long closedAt) {
        @Override public String toString() { return "WechatTransferAuthorization[state=" + state + "]"; }
    }

    public record Transfer(String billNo, String transferBillNo, String merchantId, String appId, String state,
                           Integer amountFen, String openId, Long createdAt, Long updatedAt) {
        @Override public String toString() { return "WechatMerchantTransfer[state=" + state + "]"; }
    }

    /** Only a signed NOT_FOUND for the original bill query is reported as definite absence. */
    public static final class BillNotFound extends ApiException {
        public BillNotFound() { super(404, "微信转账单不存在"); }
    }

    @Autowired
    public WechatMerchantTransferGateway(Environment env, ClubConfig club, Clock clock, JsonMapper json) {
        this(env, club, clock, json, new OkHttpClient.Builder().callTimeout(12, TimeUnit.SECONDS)
            .connectTimeout(4, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).build());
    }

    WechatMerchantTransferGateway(Environment env, ClubConfig club, Clock clock, JsonMapper json, OkHttpClient http) {
        jobsEnabled = club.jobsEnabled;
        singleLimitFen = env.getProperty(PREFIX + "single-limit-fen", Integer.class, 20_000);
        userDailyLimitFen = env.getProperty(PREFIX + "user-daily-limit-fen", Integer.class, 20_000);
        merchantDailyLimitFen = env.getProperty(PREFIX + "merchant-daily-limit-fen", Integer.class, 500_000);
        if (!env.getProperty(PREFIX + "enabled", Boolean.class, false)) {
            client = null;
            merchantId = miniAppId = "";
            authorizationNotifyUrl = "";
            return;
        }
        if (singleLimitFen < 100 || singleLimitFen > userDailyLimitFen || userDailyLimitFen > merchantDailyLimitFen
            || merchantDailyLimitFen > 10_000_000) {
            throw new IllegalStateException("微信转账单笔、收款人日限额与商户日限额配置无效");
        }
        var merchant = WechatMerchantTransferCredentials.load(env, club);
        merchantId = merchant.merchantId();
        miniAppId = merchant.appId();
        authorizationNotifyUrl = merchant.origin() + "/api/v1/payments/notify/wechat-transfer-authorization";
        try {
            client = new WechatMerchantTransferClient(merchant, clock, http, json);
        } catch (RuntimeException ex) {
            throw new IllegalStateException("微信转账的商户凭据不可用");
        }
    }

    public boolean enabled() { return client != null && jobsEnabled; }
    public String miniAppId() { return miniAppId; }
    public String merchantId() { return merchantId; }
    public int singleLimitFen() { return singleLimitFen; }
    public int userDailyLimitFen() { return userDailyLimitFen; }
    public int merchantDailyLimitFen() { return merchantDailyLimitFen; }

    public Authorization authorize(String requestNo, String openId, String displayName) {
        ensureReady();
        require(merchantReference(requestNo) && validOpenId(openId), 400, "微信授权申请参数不正确");
        JsonNode data = client.post(AUTHORIZATION_PATH, Map.of("out_authorization_no", requestNo,
            "appid", miniAppId, "openid", openId, "transfer_scene_id", SCENE,
            "user_display_name", validDisplayName(displayName), "authorization_notify_url", authorizationNotifyUrl));
        if (!requestNo.equals(text(data, "out_authorization_no"))
            || !"WAIT_USER_CONFIRM".equals(text(data, "state"))) throw unavailable();
        checkOptionalBinding(data, "appid", miniAppId);
        checkOptionalBinding(data, "openid", openId);
        String packageInfo = text(data, "package_info");
        Long createdAt = timestamp(data, "create_time");
        if (!validPackage(packageInfo) || createdAt == null) throw unavailable();
        return new Authorization(requestNo, miniAppId, openId, null, "WAIT_USER_CONFIRM", packageInfo,
            createdAt, null, null);
    }

    public Authorization queryAuthorization(String requestNo) {
        ensureReady();
        require(merchantReference(requestNo), 400, "微信授权单号格式无效");
        Authorization authorization = authorization(client.get(AUTHORIZATION_PATH + "/out-authorization-no/" + requestNo,
            false));
        if (!requestNo.equals(authorization.requestNo())) throw unavailable();
        return authorization;
    }

    public Authorization verifyAuthorizationNotification(Map<String, String> headers, byte[] body) {
        if (client == null) throw new ApiException(503, "微信转账尚未开通");
        try {
            var notify = client.verifyAuthorizationNotification(headers, body);
            var result = authorization(notify.resource());
            String expected = switch (notify.eventType()) {
                case "MCHTRANSFER.AUTHORIZATION.CONFIRMED" -> "TAKING_EFFECT";
                case "MCHTRANSFER.AUTHORIZATION.CLOSED" -> "CLOSED";
                default -> throw invalidNotification();
            };
            if (!expected.equals(result.state()) || !providerReference(result.authorizationId())
                || ("CLOSED".equals(expected) && result.closedAt() == null)) throw invalidNotification();
            return result;
        } catch (RuntimeException ex) {
            throw invalidNotification();
        }
    }

    public Transfer submit(String billNo, String authorizationId, int amountFen, String realName) {
        ensureReady();
        require(merchantReference(billNo) && providerReference(authorizationId), 400, "微信转账单号格式无效");
        require(amountFen >= 100 && amountFen <= singleLimitFen, 400, "提现金额超过微信零钱单笔限额");
        require(realName != null && !realName.isBlank() && realName.getBytes(StandardCharsets.UTF_8).length <= 180
            && realName.codePoints().noneMatch(Character::isISOControl), 409, "请先完成收款实名核验");
        JsonNode data = client.post(BILL_PATH + "/transfer", Map.of("appid", miniAppId, "out_bill_no", billNo,
            "authorization_id", authorizationId, "transfer_scene_id", SCENE, "transfer_amount", amountFen,
            "user_name", client.encryptName(realName), "transfer_remark", "君茂竞技成员报酬",
            "transfer_scene_report_infos", List.of(Map.of("info_type", "岗位类型", "info_content", "电竞服务成员"),
                Map.of("info_type", "报酬说明", "info_content", "已完成订单的服务报酬"))));
        Transfer transfer = transfer(billNo, data);
        if (transfer.amountFen() != null && transfer.amountFen() != amountFen) throw unavailable();
        return transfer;
    }

    public Transfer query(String billNo) {
        ensureReady();
        require(merchantReference(billNo), 400, "微信转账单号格式无效");
        Transfer transfer = transfer(billNo, client.get(BILL_PATH + "/out-bill-no/" + billNo, true));
        if (transfer.amountFen() == null) throw unavailable();
        return transfer;
    }

    private Authorization authorization(JsonNode data) {
        String requestNo = text(data, "out_authorization_no");
        String appId = text(data, "appid");
        String openId = text(data, "openid");
        String id = text(data, "authorization_id");
        String state = text(data, "state");
        String packageInfo = text(data, "package_info");
        Long createdAt = timestamp(data, "create_time");
        Long authorizedAt = timestamp(data, "authorize_time");
        Long closedAt = timestamp(data.path("close_info"), "close_time");
        if (!merchantReference(requestNo) || !miniAppId.equals(appId) || !validOpenId(openId)
            || state == null || !AUTHORIZATION_STATES.contains(state)
            || (id != null && !providerReference(id)) || (packageInfo != null && !validPackage(packageInfo))
            || ("TAKING_EFFECT".equals(state) && (id == null || authorizedAt == null))) throw unavailable();
        if (data.hasNonNull("transfer_scene_id") && !SCENE.equals(text(data, "transfer_scene_id"))) throw unavailable();
        return new Authorization(requestNo, appId, openId, id, state, packageInfo, createdAt, authorizedAt, closedAt);
    }

    private Transfer transfer(String billNo, JsonNode data) {
        String merchant = text(data, "mch_id");
        String appId = text(data, "appid");
        String transferBillNo = text(data, "transfer_bill_no");
        String state = text(data, "state");
        String openId = text(data, "openid");
        Long createdAt = timestamp(data, "create_time");
        Long updatedAt = timestamp(data, "update_time");
        if (!billNo.equals(text(data, "out_bill_no")) || !merchantId.equals(merchant) || !miniAppId.equals(appId)
            || !providerReference(transferBillNo) || state == null || !TRANSFER_STATES.contains(state)
            || (openId != null && !validOpenId(openId))) throw unavailable();
        Integer amount = null;
        JsonNode amountNode = data.path("transfer_amount");
        if (!amountNode.isMissingNode()) {
            if (!amountNode.isIntegralNumber() || !amountNode.canConvertToInt() || amountNode.intValue() < 1)
                throw unavailable();
            amount = amountNode.intValue();
        }
        return new Transfer(billNo, transferBillNo, merchant, appId, state, amount, openId, createdAt, updatedAt);
    }

    private void ensureReady() { require(enabled(), 503, "微信零钱提现暂未开通"); }

    private static void checkOptionalBinding(JsonNode data, String key, String expected) {
        if (data.hasNonNull(key) && !expected.equals(text(data, key))) throw unavailable();
    }

    private static String text(JsonNode value, String key) {
        JsonNode field = value.path(key);
        if (field.isMissingNode() || field.isNull()) return null;
        if (!field.isTextual() || field.asText().isBlank()) throw unavailable();
        return field.asText();
    }

    private static Long timestamp(JsonNode value, String key) {
        String text = text(value, key);
        if (text == null) return null;
        try {
            return Instant.parse(text).toEpochMilli();
        } catch (DateTimeParseException | ArithmeticException ex) {
            throw unavailable();
        }
    }

    private static boolean merchantReference(String value) { return value != null && value.matches("[A-Za-z0-9]{1,32}"); }
    private static boolean providerReference(String value) { return value != null && value.matches("[A-Za-z0-9_-]{1,64}"); }
    private static boolean validOpenId(String value) { return providerReference(value); }
    private static boolean validPackage(String value) { return value != null && value.matches("[\\x21-\\x7e]{1,1024}"); }

    private static String validDisplayName(String name) {
        if (name == null || name.isBlank() || name.getBytes(StandardCharsets.UTF_8).length > 32
            || !name.matches("[\\p{L}\\p{N} ._\\-·]{1,32}")) return "君茂竞技成员";
        return name;
    }
}
