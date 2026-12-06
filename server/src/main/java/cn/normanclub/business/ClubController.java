package cn.normanclub.business;

import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import cn.normanclub.common.ApiResponse;
import cn.normanclub.common.ClubBrand;
import cn.normanclub.config.ClubConfig;
import cn.normanclub.security.Actor;
import static cn.normanclub.business.Rows.map;
import static cn.normanclub.common.ApiException.require;

@RestController
@RequestMapping("/v1")
public class ClubController {
    private final CatalogService catalog;private final OrderService orders;private final LedgerService ledger;private final ClubConfig config;
    public ClubController(CatalogService catalog,OrderService orders,LedgerService ledger,ClubConfig config){this.catalog=catalog;this.orders=orders;this.ledger=ledger;this.config=config;}
    @GetMapping("/club") ApiResponse<?> club(HttpServletRequest r){
        Map<String,Object> payload=map("name",ClubBrand.NAME,"commissionBps",2000,"unpaidTimeoutMinutes",10,"announcement","一起出发。下单前请确认游戏区服、任务目标或服务时长。");
        if(!config.icpBeian.isEmpty())payload.put("icpBeian",config.icpBeian);
        return ApiResponse.ok(payload,r);
    }
    @GetMapping("/catalog/games") ApiResponse<?> games(HttpServletRequest r){return ApiResponse.ok(CatalogService.GAMES,r);}
    @GetMapping("/catalog/escorts") ApiResponse<?> escorts(@AuthenticationPrincipal Actor a,
            @RequestParam(required=false) String gameId,@RequestParam(required=false) String serviceType,
            @RequestParam(required=false) String query,HttpServletRequest r){
        return ApiResponse.ok(catalog.escorts(a,gameId,serviceType,query),r);
    }
    @GetMapping("/catalog/escorts/{id}") ApiResponse<?> escort(@AuthenticationPrincipal Actor a,@PathVariable String id,HttpServletRequest r){
        return ApiResponse.ok(catalog.escort(a,id),r);
    }
    @GetMapping("/catalog/escorts/{id}/avatar") ResponseEntity<byte[]> escortAvatar(@PathVariable String id){
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG).body(catalog.escortAvatar(id));
    }
    @GetMapping("/admin/products") ApiResponse<?> adminProducts(@AuthenticationPrincipal Actor actor,HttpServletRequest request) {
        return ApiResponse.ok(catalog.adminProducts(actor),request);
    }
    @PostMapping("/admin/products") ApiResponse<?> createProduct(@AuthenticationPrincipal Actor actor,
            @RequestBody Map<String,Object> body,HttpServletRequest request) {
        return ApiResponse.ok(catalog.createProduct(actor,body),request);
    }
    @PatchMapping("/admin/products/{id}") ApiResponse<?> updateProduct(@AuthenticationPrincipal Actor actor,@PathVariable String id,
            @RequestBody Map<String,Object> body,HttpServletRequest request) {
        return ApiResponse.ok(catalog.updateProduct(actor,id,body),request);
    }
    @GetMapping("/players") ApiResponse<?> players(@AuthenticationPrincipal Actor a,@RequestParam(required=false)String gameId,HttpServletRequest r){return ApiResponse.ok(catalog.profiles(a,gameId),r);}
    @GetMapping(value="/players/events",produces="text/event-stream") org.springframework.web.servlet.mvc.method.annotation.SseEmitter presence(@AuthenticationPrincipal Actor a,jakarta.servlet.http.HttpServletResponse response){response.setHeader("X-Accel-Buffering","no");return catalog.presence(a);}
    @GetMapping("/products") ApiResponse<?> products(@RequestParam(defaultValue="public")String scope,HttpServletRequest r){
        require("public".equals(scope),400,"只支持查询平台商品");
        return ApiResponse.ok(catalog.products(),r);
    }
    @GetMapping("/applications") ApiResponse<?> applications(@AuthenticationPrincipal Actor a,HttpServletRequest r){return ApiResponse.ok(catalog.applications(a),r);}
    @PostMapping("/applications") ApiResponse<?> apply(@AuthenticationPrincipal Actor a,@RequestBody Map<String,Object> body,HttpServletRequest r){return ApiResponse.ok(catalog.apply(a,body),r);}
    @PostMapping("/admin/applications/{id}/review") ApiResponse<?> review(@AuthenticationPrincipal Actor a,@PathVariable String id,@RequestBody Map<String,Object> body,HttpServletRequest r){return ApiResponse.ok(catalog.review(a,id,body),r);}
    @PostMapping("/player/availability") ApiResponse<?> availability(@AuthenticationPrincipal Actor a,@RequestBody Map<String,Object> body,HttpServletRequest r){return ApiResponse.ok(catalog.availability(a,body),r);}
    @GetMapping("/player/wallet") ApiResponse<?> wallet(@AuthenticationPrincipal Actor a,HttpServletRequest r){return ApiResponse.ok(ledger.wallet(a),r);}
    @PatchMapping("/admin/players/{id}") ApiResponse<?> player(@AuthenticationPrincipal Actor a,@PathVariable String id,@RequestBody Map<String,Object> body,HttpServletRequest r){return ApiResponse.ok(catalog.updateProfile(a,id,body),r);}
    @GetMapping("/orders") ApiResponse<?> orders(@AuthenticationPrincipal Actor a,@RequestParam Map<String,String> filter,HttpServletRequest r){return ApiResponse.ok(orders.list(a,filter),r);}
    @GetMapping("/orders/{id}") ApiResponse<?> order(@AuthenticationPrincipal Actor a,@PathVariable String id,HttpServletRequest r){return ApiResponse.ok(orders.get(a,id),r);}
    @PostMapping("/orders") ApiResponse<?> create(@AuthenticationPrincipal Actor a,@RequestBody Map<String,Object> body,@RequestHeader(value="Idempotency-Key",required=false)String key,HttpServletRequest r){return ApiResponse.ok(orders.create(a,body,key),r);}
    @PostMapping("/orders/grab") ApiResponse<?> grab(@AuthenticationPrincipal Actor a,@RequestBody Map<String,Object> body,HttpServletRequest r){return ApiResponse.ok(orders.grab(a,body),r);}
    @PostMapping("/orders/{id}/{action}") ApiResponse<?> act(@AuthenticationPrincipal Actor a,@PathVariable String id,@PathVariable String action,@RequestBody(required=false)Map<String,Object> body,HttpServletRequest r){return ApiResponse.ok(orders.act(a,id,action,body),r);}
}
