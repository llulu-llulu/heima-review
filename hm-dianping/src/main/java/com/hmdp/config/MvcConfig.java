package com.hmdp.config;

import com.hmdp.utils.RefreshTokenIntercepter;
import com.hmdp.utils.loginIntercepter;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class MvcConfig implements WebMvcConfigurer {

    private final StringRedisTemplate stringRedisTemplate;

    public MvcConfig(StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // 刷新 token 拦截器（先执行，负责从 Redis 读取用户信息到 ThreadLocal）
        registry.addInterceptor(new RefreshTokenIntercepter(stringRedisTemplate))
                .addPathPatterns("/**")
                .order(0);
        // 登录拦截器（后执行，检查 ThreadLocal 中是否有用户信息）
        registry.addInterceptor(new loginIntercepter())
                .addPathPatterns("/**")
                .excludePathPatterns(
                        "/user/login",
                        "/user/code",
                        "/user/logout",
                        "/blog/hot",
                        "/upload/**",
                        "/shop-type/**",
                        "/voucher/**",
                        "/shop/**",
                        "/ai/**"
                ).order(1);
    }
}
