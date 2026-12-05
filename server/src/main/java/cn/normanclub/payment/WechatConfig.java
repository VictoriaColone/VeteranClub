package cn.normanclub.payment;

import java.net.URI;
import java.nio.file.*;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import cn.normanclub.config.ClubConfig;

@Component
public class WechatConfig {
    private final boolean jobsEnabled;
    private final String nativeAppId;
    public final boolean h5Enabled, nativeEnabled;
    public final boolean enabled;public final String merchantId,appId,serial,privateKeyPath,publicKeyPath,publicKeyId,apiKey,appSecret,origin;
    public WechatConfig(Environment env,ClubConfig club){
        jobsEnabled=club.jobsEnabled;
        enabled=env.getProperty("club.wechat.enabled",Boolean.class,false);
        h5Enabled=env.getProperty("club.wechat.h5-enabled", Boolean.class, false);
        nativeEnabled=env.getProperty("club.wechat.native-enabled", Boolean.class, false);
        merchantId=env.getProperty("club.wechat.merchant-id","");appId=env.getProperty("club.wechat.app-id","");serial=env.getProperty("club.wechat.serial","");privateKeyPath=env.getProperty("club.wechat.private-key-path","");publicKeyPath=env.getProperty("club.wechat.public-key-path","");publicKeyId=env.getProperty("club.wechat.public-key-id","");origin=env.getProperty("club.wechat.origin","");
        String nativeOverride = env.getProperty("club.wechat.native-app-id", "");
        nativeAppId = nativeOverride.isEmpty() ? appId : nativeOverride;
        if(!anyEnabled()){apiKey="";appSecret="";return;}
        if(club.development||!merchantId.matches("[0-9]{6,20}")||!serial.matches("[A-Fa-f0-9]{20,64}")||!club.allowedOrigins.contains(origin))throw new IllegalStateException("真实微信支付仅允许完整配置的正式HTTPS环境");
        if ((enabled || h5Enabled || !appId.isEmpty()) && !appId.matches("wx[A-Za-z0-9]{16}"))
            throw new IllegalStateException("微信支付共享 AppID 格式无效");
        if (!nativeAppId.matches("wx[A-Za-z0-9]{16}"))
            throw new IllegalStateException("微信支付 Native AppID 格式无效");
        if (!publicKeyId.matches("PUB_KEY_ID_[0-9]+"))
            throw new IllegalStateException("微信支付公钥 ID 应使用商户平台提供的 PUB_KEY_ID_ 加数字串");
        URI site=URI.create(origin);if(!"https".equals(site.getScheme())||site.getPort()!=-1||site.getRawUserInfo()!=null||site.getHost()==null||!site.getRawPath().isEmpty())throw new IllegalStateException("微信支付正式来源须为标准HTTPS域名");
        apiKey=secret(env.getProperty("club.wechat.api-key-file",""));appSecret=enabled ? secret(env.getProperty("club.wechat.app-secret-file","")) : "";
        if(apiKey.getBytes(java.nio.charset.StandardCharsets.UTF_8).length!=32||(enabled && !appSecret.matches("[A-Za-z0-9]{16,128}"))||!Path.of(privateKeyPath).isAbsolute()||!Path.of(publicKeyPath).isAbsolute()||!Files.isReadable(Path.of(privateKeyPath))||!Files.isReadable(Path.of(publicKeyPath)))throw new IllegalStateException("微信支付密钥文件配置不完整");
    }
    String checkoutUnavailableReason() {
        return checkoutUnavailableReason("wechat");
    }
    boolean anyEnabled() { return enabled || h5Enabled || nativeEnabled; }

    String appIdFor(String channel) {
        return switch (channel) {
            case "wechat_native" -> nativeAppId;
            case "wechat", "wechat_h5" -> appId;
            default -> throw new IllegalArgumentException("不支持的微信支付渠道");
        };
    }

    boolean matchesAppId(String channel, String transactionAppId) {
        return transactionAppId != null && !transactionAppId.isEmpty() && transactionAppId.equals(appIdFor(channel));
    }

    String checkoutUnavailableReason(String channel) {
        boolean active = switch (channel) {
            case "wechat" -> enabled;
            case "wechat_h5" -> h5Enabled;
            case "wechat_native" -> nativeEnabled;
            default -> false;
        };
        if (!active) return "微信支付尚未开通，当前不会收款。";
        return jobsEnabled ? null : "微信支付服务暂停，请稍后再试。";
    }
    private String secret(String file){try{var p=Path.of(file);if(!p.isAbsolute()||Files.size(p)>1024)throw new IllegalStateException();return Files.readString(p).strip();}catch(Exception e){throw new IllegalStateException("微信支付密钥文件不可读");}}
    public String callback(){return origin+"/api/v1/payments/wechat/oauth/callback";}
    public String notifyUrl(){return origin+"/api/v1/payments/notify/wechat";}
}
