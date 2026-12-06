package cn.normanclub.security;

import java.io.*;
import java.util.*;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;
import cn.normanclub.auth.AuthService;
import cn.normanclub.common.*;
import cn.normanclub.config.ClubConfig;
import static cn.normanclub.common.ApiException.require;

public class ApiSecurityFilter extends OncePerRequestFilter {
    private static final String PRESENCE_AUTH = ApiSecurityFilter.class.getName()+".PRESENCE_AUTH";
    private final AuthService auth;private final AbuseService abuse;private final ClubConfig config;private final JsonMapper json;
    public ApiSecurityFilter(AuthService auth,AbuseService abuse,ClubConfig config,JsonMapper json){this.auth=auth;this.abuse=abuse;this.config=config;this.json=json;}
    private static boolean presenceStream(HttpServletRequest request) {
        return "GET".equals(request.getMethod())&&"/v1/players/events".equals(request.getRequestURI());
    }
    @Override protected boolean shouldNotFilterAsyncDispatch(){return false;}
    @Override protected boolean shouldNotFilter(HttpServletRequest request){
        return isAsyncDispatch(request)&&!presenceStream(request);
    }
    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain)throws ServletException,IOException {
        if(isAsyncDispatch(request)){
            if(request.getAttribute(PRESENCE_AUTH) instanceof UsernamePasswordAuthenticationToken authentication){
                SecurityContextHolder.getContext().setAuthentication(authentication);
            }
            chain.doFilter(request,response);
            return;
        }
        String requestId=UUID.randomUUID().toString();request.setAttribute("requestId",requestId);response.setHeader("X-Request-ID",requestId);response.setHeader("Cache-Control","no-store");
        try{
            require(Set.of("GET","POST","PATCH","DELETE","OPTIONS").contains(request.getMethod()),405,"请求方法不支持");
            require(request.getContentLengthLong()<=65_536,413,"请求内容过大");
            String origin=request.getHeader("Origin");require(origin==null||config.allowedOrigins.contains(origin),403,"请求来源不受信任");
            String clientType=request.getHeader("X-Client-Type");
            String path=request.getRequestURI();
            // WeChat DevTools can attach cross-site metadata to native API requests. Use its fixed Referer
            // to identify the transport only. Native requests must still authenticate with a user Bearer.
            boolean nativeMini=origin==null&&"mini-program".equals(clientType)
                &&"user".equals(request.getHeader("X-Session-Audience"))
                &&path.startsWith("/v1/")&&!path.startsWith("/v1/admin/")&&!path.startsWith("/v1/auth/staff/")
                &&config.matchesMiniReferer(request.getHeader("Referer"));
            // Browser metadata also covers login before a session/CSRF token exists.
            // Explicitly trusted cross-origin H5 deployments still use the origin allowlist.
            boolean oauthNavigation="GET".equals(request.getMethod())
                &&Set.of("/v1/payments/wechat/oauth/callback","/v1/auth/wechat/h5/callback").contains(request.getRequestURI())
                &&"navigate".equals(request.getHeader("Sec-Fetch-Mode"))&&"document".equals(request.getHeader("Sec-Fetch-Dest"));
            require(nativeMini||oauthNavigation||!"cross-site".equals(request.getHeader("Sec-Fetch-Site"))||origin!=null,403,"跨站请求不受信任");
            boolean h5Phone="POST".equals(request.getMethod())
                &&Set.of("/v1/auth/phone/h5/token","/v1/auth/phone/h5/login").contains(request.getRequestURI());
            if(h5Phone)require("h5".equals(clientType),403,"请从用户平台发起手机号认证");
            if("h5".equals(clientType)&&!Set.of("GET","OPTIONS").contains(request.getMethod()))require(origin!=null,403,"浏览器写请求缺少可信来源");
            String ip=abuse.ip(request);request.setAttribute("verifiedClientIp",ip);abuse.check(ip);abuse.limit("api-ip",ip,1200,60_000);
            String audience="staff".equals(request.getHeader("X-Session-Audience"))?"staff":"user";
            String header=request.getHeader("Authorization");boolean bearer=header!=null&&header.startsWith("Bearer ");
            String token=bearer?header.substring(7):null;
            if(!nativeMini&&!bearer&&request.getCookies()!=null)for(Cookie cookie:request.getCookies())if(cookie.getName().equals("norman-"+audience+"-session"))token=cookie.getValue();
            Actor actor=auth.authenticate(token,audience,bearer);
            if(actor!=null){
                if(!Set.of("GET","OPTIONS").contains(request.getMethod())&&!actor.bearer())auth.csrf(actor,request.getHeader("X-CSRF-Token"));
                abuse.limit("api-account",actor.id(),300,60_000);
                var authentication=new UsernamePasswordAuthenticationToken(actor,null,List.of(new SimpleGrantedAuthority("ROLE_"+actor.role().toUpperCase(Locale.ROOT))));
                SecurityContextHolder.getContext().setAuthentication(authentication);
                // SSE completion dispatches again in a new thread. Retain the authenticated user only for this servlet request.
                if(!actor.staff()&&presenceStream(request)){
                    request.setAttribute(PRESENCE_AUTH,authentication);
                }
            }
            String override=request.getHeader("X-HTTP-Method-Override");
            HttpServletRequest bounded=new BoundedRequest(request);
            if(override!=null){
                require(request.getMethod().equals("POST")&&override.equals("PATCH")
                        &&(request.getRequestURI().matches("/v1/admin/players/[A-Za-z0-9_-]+")
                        ||request.getRequestURI().equals("/v1/account/profile")),400,"方法覆盖不受支持");
                bounded=new HttpServletRequestWrapper(bounded){@Override public String getMethod(){return "PATCH";}};
            }
            chain.doFilter(bounded,response);
        }catch(ApiException ex){response.setStatus(ex.status);response.setContentType("application/json;charset=UTF-8");json.writeValue(response.getOutputStream(),new ApiResponse<>(ex.status,ex.getMessage(),null,requestId));}
    }
    static class BoundedRequest extends HttpServletRequestWrapper {
        BoundedRequest(HttpServletRequest request){super(request);}
        @Override public ServletInputStream getInputStream()throws IOException {
            ServletInputStream input=super.getInputStream();return new ServletInputStream(){int read;
                private void count(int n)throws IOException{read+=Math.max(n,0);if(read>65_536)throw new IOException("Request body exceeds limit");}
                @Override public int read()throws IOException{int n=input.read();if(n>=0)count(1);return n;}
                @Override public int read(byte[] b,int off,int len)throws IOException{int n=input.read(b,off,Math.min(len,65_537-read));count(n);return n;}
                @Override public boolean isFinished(){return input.isFinished();}@Override public boolean isReady(){return input.isReady();}@Override public void setReadListener(ReadListener listener){input.setReadListener(listener);}
            };
        }
        @Override public BufferedReader getReader()throws IOException{return new BufferedReader(new InputStreamReader(getInputStream(),java.nio.charset.StandardCharsets.UTF_8));}
    }
}
