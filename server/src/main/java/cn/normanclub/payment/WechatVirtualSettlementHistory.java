package cn.normanclub.payment;

import cn.normanclub.common.ApiException;
import cn.normanclub.security.Crypto;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import static cn.normanclub.common.ApiException.require;

@Component
public class WechatVirtualSettlementHistory {
    private static final ZoneId EXPORT_ZONE=ZoneId.of("Asia/Shanghai");
    private static final int MAX_PENDING=5;
    private static final int MAX_ORDERS=4;
    private static final int MAX_EXPORT_BYTES=512*1024;
    private static final int MAX_CACHE_ENTRIES=128;
    private static final int DATA_GENERATING=268490011;
    private static final int EXPORT_RUNNING=268490012;
    private static final Pattern CASH_ORDER_ID=Pattern.compile("[CW][a-f0-9]{31}");
    private static final Pattern DOWNLOAD_HOST=Pattern.compile("mmbizwxaintpcos-[0-9]+\\.cos\\.[a-z]{2}-[a-z0-9-]+\\.myqcloud\\.com");
    private final WechatVirtualPaymentConfig config;
    private final WechatVirtualSandboxClient client;
    private final Crypto crypto;
    private final Clock clock;
    private final Map<Scope,Discovery> results=new LinkedHashMap<>(16,0.75f,true);

    WechatVirtualSettlementHistory(WechatVirtualPaymentConfig config,WechatVirtualSandboxClient client,Crypto crypto,Clock clock){
        this.config=config;
        this.client=client;
        this.crypto=crypto;
        this.clock=clock;
    }

    /** Finds candidates only. Each cash order still needs an independent, exact signed settlement query. */
    public List<String> find(String appId,String offerId,String openidCipher,long debitPaidAt){
        require(config.enabled&&Crypto.equal(config.appId,appId)&&Crypto.equal(config.offerId,offerId),
            503,"原小程序支付配置暂不可用");
        require(openidCipher!=null&&!openidCipher.isBlank()&&debitPaidAt>0&&debitPaidAt<=clock.millis(),
            409,"历史充值付款信息不完整");
        String openId=crypto.decrypt(openidCipher);
        require(openId.matches("[A-Za-z0-9_-]{16,128}"),409,"历史充值付款身份无效");
        LocalDate day=Instant.ofEpochMilli(debitPaidAt).atZone(EXPORT_ZONE).toLocalDate();
        Scope scope=new Scope(appId,offerId,crypto.digest("wechat-cash-export:"+openId),day);
        Discovery prior=cached(scope);
        if(prior!=null&&prior.taskId()==null)return prior.orders();

        String taskId;
        if(prior==null){
            var started=client.startOrderExport(appId,config.appSecret,config.appKey,openId,
                dayNumber(day.minusDays(30)),dayNumber(day));
            int code=number(started,"errcode");
            if(code==DATA_GENERATING||code==EXPORT_RUNNING)return List.of();
            taskId=started.path("task_id").asText("");
            require(code==0&&taskId.matches("[A-Za-z0-9_-]{1,128}"),502,"微信历史充值查询暂不可用");
            remember(scope,new Discovery(taskId,List.of(),expires(Duration.ofHours(1))));
        } else {
            taskId=prior.taskId();
        }

        long stop=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        for(int attempt=0;attempt<MAX_PENDING&&System.nanoTime()<stop;attempt++){
            var result=client.queryOrderExport(appId,config.appSecret,config.appKey,taskId);
            int code=number(result,"errcode");
            if(code==DATA_GENERATING||code==EXPORT_RUNNING){sleepUntilNextPoll(stop);continue;}
            int status=number(result,"status");
            if(code!=0||status==3){
                forget(scope);
                throw unavailable();
            }
            if(status==0||status==1){sleepUntilNextPoll(stop);continue;}
            require(status==2&&taskId.equals(result.path("task_id").asText("")),502,"微信历史充值查询结果待核对");
            var expiry=result.path("expire_at");
            if(expiry.isIntegralNumber()&&expiry.asLong()>0&&expiry.asLong()<=clock.instant().getEpochSecond()){
                forget(scope);
                return List.of();
            }
            List<String> orders=matchingOrders(client.downloadOrderExport(downloadTarget(result.path("download_url").asText(""))),openId);
            remember(scope,new Discovery(null,orders,expires(orders.isEmpty()?Duration.ofMinutes(15):Duration.ofHours(6))));
            return orders;
        }
        return List.of();
    }

    private static int dayNumber(LocalDate day){return Integer.parseInt(day.format(DateTimeFormatter.BASIC_ISO_DATE));}

    private static int number(JsonNode node,String name){
        var value=node.path(name);
        return value.isIntegralNumber()&&value.canConvertToInt()?value.intValue():-1;
    }

    static URI downloadTarget(String value){
        require(!value.isBlank()&&value.length()<=4096,502,"微信历史充值下载地址无效");
        try{
            URI target=URI.create(value);
            String host=target.getHost();
            require("https".equalsIgnoreCase(target.getScheme())&&host!=null&&target.getRawUserInfo()==null
                &&target.getRawFragment()==null&&(target.getPort()==-1||target.getPort()==443),502,"微信历史充值下载地址无效");
            host=host.toLowerCase(Locale.ROOT);
            require(DOWNLOAD_HOST.matcher(host).matches(),502,"微信历史充值下载地址无效");
            return target;
        }catch(IllegalArgumentException ignored){
            throw new ApiException(502,"微信历史充值下载地址无效");
        }
    }

    static List<String> matchingOrders(byte[] bytes,String openId){
        require(bytes.length<=MAX_EXPORT_BYTES,502,"微信历史充值账单超出限制");
        String csv;
        try{
            csv=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        }catch(CharacterCodingException ignored){
            throw unavailable();
        }
        Set<String> found=new LinkedHashSet<>();
        List<String> row=new ArrayList<>();
        Columns columns=null;
        var field=new StringBuilder();
        boolean quoted=false, quoteClosed=false;
        int start=csv.startsWith("﻿")?1:0;
        for(int i=start;i<csv.length()&&found.size()<MAX_ORDERS;i++){
            char c=csv.charAt(i);
            if(quoted){
                if(c=='"'){
                    if(i+1<csv.length()&&csv.charAt(i+1)=='"'){field.append('"');i++;}
                    else{quoted=false;quoteClosed=true;}
                }else field.append(c);
            }else if(c==','||c=='\r'||c=='\n'){
                require(row.size()<64,502,"微信历史充值账单格式无效");
                row.add(cell(field));
                field.setLength(0);
                quoteClosed=false;
                if(c!=','){
                    if(columns==null)columns=columns(row);
                    else collect(row,columns,openId,found);
                    row.clear();
                    if(c=='\r'&&i+1<csv.length()&&csv.charAt(i+1)=='\n')i++;
                }
            }else if(c=='"'&&field.isEmpty()&&!quoteClosed){
                quoted=true;
            }else{
                require(!quoteClosed&&c!='"',502,"微信历史充值账单格式无效");
                field.append(c);
            }
            require(field.length()<=4096,502,"微信历史充值账单格式无效");
        }
        require(!quoted,502,"微信历史充值账单格式无效");
        if(found.size()<MAX_ORDERS&&(!row.isEmpty()||!field.isEmpty()||quoteClosed)){
            require(row.size()<64,502,"微信历史充值账单格式无效");
            row.add(cell(field));
            if(columns==null)columns(row);
            else collect(row,columns,openId,found);
        }
        return List.copyOf(found);
    }

    private static String cell(StringBuilder field){
        // WeChat exports can prefix identifiers with a spreadsheet text marker.
        String value=field.toString().strip();
        return value.startsWith("`")?value.substring(1):value;
    }

    private static Columns columns(List<String> header){
        int merchant=header.indexOf("商户单号"),payer=header.indexOf("用户ID");
        require(merchant>=0&&payer>=0&&merchant==header.lastIndexOf("商户单号")&&payer==header.lastIndexOf("用户ID"),
            502,"微信历史充值账单格式无效");
        return new Columns(merchant,payer,header.size());
    }

    private static void collect(List<String> row,Columns columns,String openId,Set<String> found){
        if(row.size()!=columns.size()||!openId.equals(row.get(columns.payer())))return;
        String orderId=row.get(columns.merchant());
        if(CASH_ORDER_ID.matcher(orderId).matches())found.add(orderId);
    }

    private static void sleepUntilNextPoll(long stop){
        long wait=Math.min(750,TimeUnit.NANOSECONDS.toMillis(stop-System.nanoTime()));
        if(wait<=0)return;
        try{Thread.sleep(wait);}
        catch(InterruptedException error){Thread.currentThread().interrupt();throw unavailable();}
    }

    private synchronized Discovery cached(Scope scope){
        Discovery value=results.get(scope);
        if(value!=null&&value.expiresAt()>clock.millis())return value;
        results.remove(scope);
        return null;
    }

    private synchronized void remember(Scope scope,Discovery result){
        results.put(scope,result);
        if(results.size()>MAX_CACHE_ENTRIES)results.remove(results.keySet().iterator().next());
    }

    private synchronized void forget(Scope scope){results.remove(scope);}
    private long expires(Duration ttl){return clock.millis()+ttl.toMillis();}
    private static ApiException unavailable(){return new ApiException(502,"微信历史充值查询暂不可用");}
    private record Columns(int merchant,int payer,int size){}
    private record Scope(String appId,String offerId,String payerDigest,LocalDate day){}
    private record Discovery(String taskId,List<String> orders,long expiresAt){}
}
