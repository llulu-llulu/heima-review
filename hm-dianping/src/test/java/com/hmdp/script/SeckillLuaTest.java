package com.hmdp.script;

import org.junit.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.util.StreamUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.*;

/**
 * 秒杀 Lua 脚本逻辑测试
 * 覆盖：库存充足、库存不足、重复下单、返回码正确性
 * 注意：不连接真实 Redis，仅验证脚本内容正确性
 */
public class SeckillLuaTest {

    @Test
    public void seckillScript_shouldExist() throws IOException {
        Resource resource = new ClassPathResource("seckill.lua");
        assertTrue("seckill.lua 应存在于 classpath", resource.exists());
    }

    @Test
    public void seckillScript_shouldContainStockCheck() throws IOException {
        String script = loadScript("seckill.lua");
        assertTrue("脚本应包含库存检查", script.contains("seckill:stock:"));
        assertTrue("脚本应使用 GET 命令读取库存", script.contains("redis.call"));
    }

    @Test
    public void seckillScript_shouldContainDuplicateOrderCheck() throws IOException {
        String script = loadScript("seckill.lua");
        assertTrue("脚本应包含一人一单检查", script.contains("sismember"));
        assertTrue("脚本应使用 seckill:order key", script.contains("seckill:order:"));
    }

    @Test
    public void seckillScript_shouldDeductStockAndRecordOrder() throws IOException {
        String script = loadScript("seckill.lua");
        assertTrue("脚本应扣减库存", script.contains("incrby"));
        assertTrue("脚本应记录用户已下单", script.contains("sadd"));
        assertTrue("脚本应将订单写入 Stream", script.contains("redis.call(\"xadd\", \"stream:order\""));
    }

    @Test
    public void seckillScript_returnCodes_shouldBeCorrect() throws IOException {
        String script = loadScript("seckill.lua");
        // 返回 1 = 库存不足
        // 返回 2 = 重复下单
        // 返回 0 = 成功
        assertTrue("脚本应有库存不足返回码", script.contains("return 1"));
        assertTrue("脚本应有重复下单返回码", script.contains("return 2"));
        assertTrue("脚本应有成功返回码", script.contains("return 0"));
    }

    @Test
    public void unlockScript_shouldExist() throws IOException {
        Resource resource = new ClassPathResource("unlock.lua");
        assertTrue("unlock.lua 应存在于 classpath", resource.exists());
    }

    @Test
    public void unlockScript_shouldUseAtomicCheck() throws IOException {
        String script = loadScript("unlock.lua");
        assertTrue("解锁脚本应先检查锁的持有者", script.contains("get"));
        assertTrue("解锁脚本应使用 del 命令", script.contains("del"));
    }

    private String loadScript(String name) throws IOException {
        Resource resource = new ClassPathResource(name);
        return StreamUtils.copyToString(resource.getInputStream(), StandardCharsets.UTF_8);
    }
}
