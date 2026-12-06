package cn.normanclub.business;

import java.time.Clock;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import cn.normanclub.business.Rows.*;
import cn.normanclub.security.*;
import cn.normanclub.common.*;
import static cn.normanclub.common.ApiException.require;
import static cn.normanclub.business.Rows.map;

@Service
public class CatalogService {
    private final CatalogMapper db;private final OrderMapper orders;private final AuditService audit;private final JsonMapper json;private final Clock clock;private final PresenceUpdates updates;
    public CatalogService(CatalogMapper db,OrderMapper orders,AuditService audit,JsonMapper json,Clock clock,PresenceUpdates updates){this.db=db;this.orders=orders;this.audit=audit;this.json=json;this.clock=clock;this.updates=updates;}
    public org.springframework.web.servlet.mvc.method.annotation.SseEmitter presence(Actor actor){return updates.subscribe(actor);}
    public void statusChanged(){updates.changed();}
    public static final List<Map<String,Object>> GAMES=List.of(
        map("id","delta","name","三角洲","short","D","color","#90c6aa","tagline","明确目标，默契撤离","regions",List.of("国服")),
        map("id","valorant","name","无畏契约","short","V","color","#fa6c76","tagline","默契配合，漂亮拿下","regions",List.of("国服 · 华东","国服 · 华南","国服 · 华北")),
        map("id","lol","name","英雄联盟","short","L","color","#d7ad65","tagline","下一局，一起翻盘","regions",List.of("艾欧尼亚","峡谷之巅","黑色玫瑰")));
    public static Map<String,Object> game(String id){return GAMES.stream().filter(g->g.get("id").equals(id)).findFirst().orElseThrow(()->new ApiException(400,"请选择有效游戏"));}
    public static String type(String value){require(Set.of("hourly","escort").contains(value),400,"请选择组队或护航类型");return value;}
    public List<String> strings(String data){return json.readValue(data,new TypeReference<List<String>>(){});}
    public String encode(Object data){return json.writeValueAsString(data);}
    public boolean qualified(Profile p,String type,String game){return p!=null&&p.approved&&db.qualified(p.id,type,game)>0;}
    public Profile self(Actor actor){actor.user();Profile p=db.byUser(actor.id());require(p!=null,404,"用户档案不存在");return p;}
    public Map<String,Object> profileView(Profile p){return profileView(p,db.qualifications(p.id),orders.busy(p.id)!=null);}
    private Map<String,Object> profileView(Profile p,List<Qualification> q,boolean busy){
        Map<String,List<String>> directions=q.stream().collect(Collectors.groupingBy(v->v.serviceType,LinkedHashMap::new,Collectors.mapping(v->v.gameId,Collectors.toList())));
        return map("id",p.id,"userId",p.userId,"name",p.name,"subtitle",ClubBrand.profileSubtitle(p.subtitle),"gameIds",strings(p.gameIds),"tags",strings(p.tags),"rating",p.rating,"completed",p.completed,"price",p.price,"commissionBps",p.commissionBps,"color",p.color,"avatar",p.avatar,"available",p.available,"busy",busy,"approved",p.approved,"qualifications",new ArrayList<>(directions.keySet()),"qualificationGames",directions,"bio",p.bio);
    }
    public List<Map<String,Object>> profiles(Actor actor,String game){
        if(game!=null)game(game);Map<String,List<Qualification>> q=db.allQualifications().stream().collect(Collectors.groupingBy(v->v.playerId));Set<String> busy=new HashSet<>(orders.busyPlayers());
        return db.profiles().stream().filter(p->actor.staff()||p.approved||p.userId.equals(actor.id())).filter(p->game==null||strings(p.gameIds).contains(game)).map(p->profileView(p,q.getOrDefault(p.id,List.of()),busy.contains(p.id))).toList();
    }
    @Transactional(readOnly=true) public List<Map<String,Object>> escorts(Actor visitor,String game,String type,String query){
        String search=query==null||query.isBlank()?null:Inputs.like(query.toLowerCase(Locale.ROOT));
        return escorts(visitor,null,game,type,search);
    }
    @Transactional(readOnly=true) public Map<String,Object> escort(Actor visitor,String id){
        var profiles=escorts(visitor,Inputs.identifier(id),null,null,null);
        require(!profiles.isEmpty(),404,"该护航者资料暂不可用");
        return profiles.getFirst();
    }
    private List<Map<String,Object>> escorts(Actor visitor,String id,String game,String type,String search){
        if(game!=null)game(game);
        if(type!=null)type(type);
        var publicProfiles=db.escorts(visitor==null||visitor.staff()?null:visitor.id(),id,game,type,search);
        if(publicProfiles.isEmpty())return List.of();
        var qualifications=db.allQualifications().stream().collect(Collectors.groupingBy(v->v.playerId));
        Set<String> busy=new HashSet<>(orders.busyPlayers());
        return publicProfiles.stream().map(p->{
            var directions=qualifications.getOrDefault(p.id,List.of()).stream().collect(Collectors.groupingBy(
                    q->q.serviceType,LinkedHashMap::new,Collectors.mapping(q->q.gameId,Collectors.toList())));
            return map("id",p.id,"name",p.name,"gameIds",directions.values().stream().flatMap(List::stream).distinct().toList(),
                    "qualifications",new ArrayList<>(directions.keySet()),"qualificationGames",directions,
                    "available",p.available,"busy",busy.contains(p.id),"bio",p.bio,
                    "avatarUrl",p.hasAvatar?"/v1/catalog/escorts/"+p.id+"/avatar":"");
        }).toList();
    }
    public byte[] escortAvatar(String id){
        var image=db.escortAvatar(Inputs.identifier(id));
        require(image!=null&&image.escortJpeg!=null,404,"该护航者暂无公开头像");
        return image.escortJpeg;
    }

    /** Order and payment take this lock after locking the official product. */
    public Profile lockInvitee(String playerId,String buyerId,String type,String game){
        Profile player=db.lockProfile(Inputs.identifier(playerId));
        require(player!=null&&!player.userId.equals(buyerId)&&player.available&&qualified(player,type,game)
                        &&db.activeAccount(player.userId)>0,
                409,"该护航者当前无法接受此游戏和服务类型的邀请");
        return player;
    }
    public List<Product> products(){
        return db.publicProducts().stream().map(this::displayProduct).toList();
    }
    private Product displayProduct(Product product) {
        product.sellerName=ClubBrand.catalogSeller(product.sellerName);
        product.title=ClubBrand.catalogTitle(product.title);
        return product;
    }
    public List<Product> adminProducts(Actor actor) {
        actor.roles("admin");
        return db.adminProducts().stream().map(this::displayProduct).toList();
    }
    @Transactional public Product createProduct(Actor actor, Map<String,Object> body) {
        actor.roles("admin");
        Inputs in = new Inputs(body,"gameId","serviceType","title","description","price","task","requestId");
        Product product = new Product();
        product.gameId = in.text("gameId",1,24);
        game(product.gameId);
        product.serviceType = type(in.text("serviceType",1,12));
        product.title = in.text("title",1,40);
        product.description = in.optional("description",200);
        product.price = in.integer("price",100,100000);
        require(product.price % 100 == 0,400,"新商品须使用整元单价，以支持小程序金币支付");
        product.task = productTask(product.serviceType,in.optional("task",200));
        String requestId = in.optional("requestId",80);
        require(requestId.isEmpty() || requestId.matches("[A-Za-z0-9_-]{8,80}"),400,"商品保存请求号无效");
        product.id = requestId.isEmpty() ? Crypto.id("product_")
            : "product_" + Crypto.sha256(actor.id() + ":" + requestId).substring(0,32);
        product.sellerName = ClubBrand.NAME;
        product.active = false;
        product.createdAt = clock.millis();
        try {
            db.insertProduct(product);
        } catch (DuplicateKeyException conflict) {
            Product existing = requestId.isEmpty() ? null : db.lockProduct(product.id);
            require(existing != null && existing.gameId.equals(product.gameId) && existing.serviceType.equals(product.serviceType)
                && existing.title.equals(product.title) && existing.description.equals(product.description)
                && existing.price == product.price && existing.task.equals(product.task),
                409,"该保存请求已处理，请刷新商品列表");
            return displayProduct(existing);
        }
        audit.record(actor.name(),"新增官方商品",product.id,product.title);
        return displayProduct(product);
    }
    private static String productTask(String serviceType, String task) {
        require("escort".equals(serviceType) ? !task.isBlank() : task.isEmpty(),400,"护航商品须填写约定任务，组队商品无需任务");
        return task;
    }
    @Transactional public Product updateProduct(Actor actor,String id,Map<String,Object> body) {
        actor.roles("admin");
        Inputs in = new Inputs(body,"title","description","price","task","active");
        require(!body.isEmpty(),400,"请提供需要更新的商品信息");
        Product product = db.lockProduct(Inputs.identifier(id));
        require(product != null,404,"官方商品不存在");
        List<String> changes = new ArrayList<>();
        if (in.has("title")) {
            String title = in.text("title",1,40);
            if (!title.equals(product.title)) changes.add("商品名称");
            product.title = title;
        }
        if (in.has("description")) {
            String description = in.text("description",0,200);
            if (!description.equals(product.description)) changes.add("商品说明");
            product.description = description;
        }
        if (in.has("price")) {
            int price = in.integer("price",100,100000);
            if (price != product.price) changes.add("单价由 " + product.price + " 分改为 " + price + " 分");
            product.price = price;
        }
        if (in.has("task")) {
            String task = productTask(product.serviceType,in.text("task",0,200));
            if (!task.equals(product.task)) changes.add("约定任务");
            product.task = task;
        }
        if (in.has("active")) {
            boolean active = in.bool("active");
            if (active != product.active) changes.add(active ? "上架" : "下架");
            product.active = active;
        }
        if (!changes.isEmpty()) {
            db.updateProduct(product);
            audit.record(actor.name(),"更新官方商品",product.id,String.join("、",changes));
        }
        return displayProduct(product);
    }
    public Map<String,Object> applicationView(Application a){return map("id",a.id,"userId",a.userId,"playerId",a.playerId,"name",a.name,"serviceType",a.serviceType,"gameIds",strings(a.gameIds),"introduction",a.introduction,"status",a.status,"score",a.score,"reviewNote",a.reviewNote,"createdAt",a.createdAt,"reviewedAt",a.reviewedAt);}
    public List<Map<String,Object>> applications(Actor a){return db.applications(a.staff(),a.id()).stream().map(this::applicationView).toList();}
    @Transactional public Map<String,Object> apply(Actor actor,Map<String,Object> body){
        Profile p=db.lockProfile(self(actor).id);Inputs in=new Inputs(body,"serviceType","gameIds","introduction");String type=type(in.text("serviceType",1,12));List<String> games=in.strings("gameIds",1);String gameId=games.getFirst();game(gameId);
        require(p!=null&&db.activeAccount(actor.id())>0,403,"当前账号不可用");
        require(db.qualified(p.id,type,gameId)==0,409,"该游戏的该类型已取得资格");
        require(db.applications(false,actor.id()).stream().noneMatch(a->a.serviceType.equals(type)&&Set.of("pending","assessment").contains(a.status)&&strings(a.gameIds).contains(gameId)),409,"该游戏该类型已有申请正在审核或考核中");
        Application a=new Application();a.id=Crypto.id("AP_");a.userId=actor.id();a.playerId=p.id;a.name=p.name;a.serviceType=type;a.gameIds=encode(games);a.introduction=in.text("introduction",10,500);a.status="pending";a.activeKey=actor.id()+":"+type+":"+gameId;a.createdAt=clock.millis();db.insertApplication(a);audit.record(actor.name(),"提交入驻申请",a.id,game(gameId).get("name")+" · "+(type.equals("escort")?"护航资格":"组队资格"));return applicationView(a);
    }
    @Transactional public Map<String,Object> review(Actor actor,String id,Map<String,Object> body){
        actor.roles("admin");Inputs in=new Inputs(body,"status","score","note");String status=in.text("status",1,16);
        require(Set.of("assessment","approved","rejected").contains(status),400,"审核操作无效");
        String note=status.equals("rejected")?in.text("note",2,500):in.optional("note",500);
        var snapshot=db.application(Inputs.identifier(id));require(snapshot!=null,404,"申请不存在");
        // Account retirement closes applications under the same member lock.
        Profile p=db.lockProfile(snapshot.playerId);require(p!=null&&db.openAccount(p.userId)>0,404,"用户档案不存在");
        Application a=db.lockApplication(id);require(a!=null,404,"申请不存在");require(Set.of("pending","assessment").contains(a.status),409,"该申请已处理");require(strings(a.gameIds).size()==1,409,"考核申请需按游戏分别处理");
        if(status.equals("assessment"))require(a.status.equals("pending"),409,"已进入专项考核");
        if(status.equals("approved")){
            require(a.status.equals("assessment"),409,"需先通过资料审核");a.score=in.integer("score",60,100);
            for(String game:strings(a.gameIds)){Qualification q=new Qualification();q.playerId=p.id;q.serviceType=a.serviceType;q.gameId=game;q.grantedAt=clock.millis();db.grant(q);}
            p.approved=true;List<String> games=new ArrayList<>(strings(p.gameIds));games.addAll(strings(a.gameIds));p.gameIds=encode(games.stream().distinct().toList());db.updateProfile(p);
        }else if(in.has("score"))a.score=in.integer("score",0,100);
        a.status=status;a.reviewNote=note;a.reviewedAt=clock.millis();if(!status.equals("assessment"))a.activeKey=null;db.updateApplication(a);
        String auditDetail=status.equals("approved")?"专项考核通过，成绩 "+a.score+" 分":"资料审核通过，安排专项考核";
        audit.record(actor.name(),"审核入驻申请",a.id,note.isEmpty()?auditDetail:note);
        updates.changed();return applicationView(a);
    }
    public Map<String,Object> availability(Actor actor,Map<String,Object> body){throw new ApiException(403,"接单状态由平台管理，用户不能修改");}
    @Transactional public Map<String,Object> updateProfile(Actor actor,String id,Map<String,Object> body){
        actor.roles("admin");Inputs in=new Inputs(body,"available","approved","commissionBps");Profile p=db.lockProfile(Inputs.identifier(id));require(p!=null&&db.openAccount(p.userId)>0,404,"成员不存在");
        if(in.has("approved")){require(!in.bool("approved"),400,"必须通过入驻考核授予资格");p.approved=false;p.available=false;db.revoke(p.id);}
        if(in.has("available")){p.available=in.bool("available");if(p.available)require(p.approved,403,"尚未取得接单资格");}
        if(in.has("commissionBps"))p.commissionBps=in.integer("commissionBps",0,10000);
        db.updateProfile(p);updates.changed();
        String action=in.has("available")?(p.available?"允许接单":"禁止接单"):"更新成员";
        audit.record(actor.name(),action,p.id,"成员资格及平台抽佣状态已同步，平台抽佣 "+p.commissionBps+" 基点");return profileView(p);
    }
}
