package com.hmdp.service.impl;

import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.dto.Result;
import com.hmdp.entity.SeckillVoucher;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.mapper.VoucherOrderMapper;
import com.hmdp.service.ISeckillVoucherService;
import com.hmdp.service.IVoucherOrderService;
import com.hmdp.utils.RedisIdWorker;
import com.hmdp.utils.UserHolder;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.connection.stream.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import javax.annotation.Resource;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.hmdp.utils.RedisConstants.SECKILL_ORDER_KEY;
import static com.hmdp.utils.RedisConstants.SECKILL_STOCK_KEY;

@Slf4j
@Service
public class VoucherOrderServiceImpl extends ServiceImpl<VoucherOrderMapper, VoucherOrder> implements IVoucherOrderService {

    // Redis Stream 配置
    private static final String ORDER_STREAM = "stream:order";
    private static final String ORDER_GROUP = "order-group";
    private static final String CONSUMER_NAME = "consumer-1";
    private static final int POLL_TIMEOUT_MS = 200;
    private static final int BATCH_SIZE = 10;

    private static final DefaultRedisScript<Long> SECKILL_SCRIPT;
    private static final DefaultRedisScript<Long> RESTORE_STOCK_SCRIPT;
    private static final int CONSUMER_COUNT = 16;
    private static final ExecutorService SECKILL_ORDER_EXECUTOR = Executors.newFixedThreadPool(CONSUMER_COUNT);

    static {
        SECKILL_SCRIPT = new DefaultRedisScript<>();
        SECKILL_SCRIPT.setLocation(new ClassPathResource("seckill.lua"));
        SECKILL_SCRIPT.setResultType(Long.class);

        RESTORE_STOCK_SCRIPT = new DefaultRedisScript<>();
        RESTORE_STOCK_SCRIPT.setScriptText(
                "local stockKey = ARGV[1]\n" +
                "local orderKey = ARGV[2]\n" +
                "local userId = ARGV[3]\n" +
                "if redis.call('srem', orderKey, userId) == 1 then\n" +
                "    return redis.call('incr', stockKey)\n" +
                "end\n" +
                "return 0"
        );
        RESTORE_STOCK_SCRIPT.setResultType(Long.class);
    }

    @Resource
    private ISeckillVoucherService seckillVoucherService;

    @Resource
    private RedisIdWorker redisIdWorker;

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    private RedissonClient redissonClient;

    @Lazy
    @Resource
    private IVoucherOrderService proxy;

    private volatile boolean running = true;

    @PostConstruct
    private void init() {
        ensureStreamGroup();
        for (int i = 0; i < CONSUMER_COUNT; i++) {
            SECKILL_ORDER_EXECUTOR.submit(new VoucherOrderHandler());
        }
        log.info("Started {} Stream consumers", CONSUMER_COUNT);
    }

    @PreDestroy
    private void shutdown() {
        running = false;
        SECKILL_ORDER_EXECUTOR.shutdownNow();
        log.info("秒杀订单消费线程已停止");
    }

    /**
     * 确保 Stream 和消费者组存在
     */
    private void ensureStreamGroup() {
        try {
            // 尝试创建消费者组，如果 Stream 不存在会先创建 Stream
            // 先添加一条初始化消息确保 Stream 存在
            stringRedisTemplate.opsForStream().add(ORDER_STREAM, Map.of("_init", "1"));
            // 创建消费者组
            try {
                stringRedisTemplate.opsForStream().createGroup(ORDER_STREAM, ReadOffset.from("0"), ORDER_GROUP);
                log.info("创建消费者组: stream={}, group={}", ORDER_STREAM, ORDER_GROUP);
            } catch (Exception e) {
                // 消费者组已存在
                log.info("消费者组已存在: {}", e.getMessage());
            }
        } catch (Exception e) {
            log.warn("Stream 初始化失败: {}", e.getMessage());
        }
    }

    @Override
    public Result seckillVoucher(Long voucherId) {
        SeckillVoucher seckillVoucher = seckillVoucherService.getById(voucherId);
        if (seckillVoucher == null) {
            return Result.fail("优惠券不存在");
        }
        if (seckillVoucher.getBeginTime().isAfter(LocalDateTime.now())) {
            return Result.fail("秒杀尚未开始");
        }
        if (seckillVoucher.getEndTime().isBefore(LocalDateTime.now())) {
            return Result.fail("秒杀已经结束");
        }

        Long userId = UserHolder.getUser().getId();
        long orderId = redisIdWorker.nextId("order");
        Long result = stringRedisTemplate.execute(
                SECKILL_SCRIPT,
                Collections.emptyList(),
                voucherId.toString(),
                userId.toString(),
                String.valueOf(orderId)
        );
        int r = result == null ? -1 : result.intValue();
        if (r == 1) {
            return Result.fail("库存不足");
        }
        if (r == 2) {
            return Result.fail("不允许重复下单");
        }
        if (r != 0) {
            return Result.fail("下单失败");
        }

        return Result.ok(orderId);
    }

    private class VoucherOrderHandler implements Runnable {
        @Override
        public void run() {
            // 启动时先认领 pending 列表中未确认的消息
            recoverPendingMessages();
            while (running) {
                try {
                    // 从消费者组批量读取消息
                    List<MapRecord<String, Object, Object>> records = stringRedisTemplate.opsForStream().read(
                            Consumer.from(ORDER_GROUP, CONSUMER_NAME),
                            StreamReadOptions.empty().count(BATCH_SIZE).block(Duration.ofMillis(POLL_TIMEOUT_MS)),
                            StreamOffset.create(ORDER_STREAM, ReadOffset.lastConsumed())
                    );
                    if (records == null || records.isEmpty()) {
                        continue;
                    }
                    for (MapRecord<String, Object, Object> record : records) {
                        processRecord(record);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    log.info("秒杀订单消费线程被中断");
                    break;
                } catch (Exception e) {
                    // 检测 NOGROUP 错误并重建消费者组
                    if (e.getMessage() != null && e.getMessage().contains("NOGROUP")) {
                        log.warn("消费者组不存在，尝试重建...");
                        ensureStreamGroup();
                        sleep(100);
                    } else {
                        log.error("处理 Redis Stream 秒杀订单异常", e);
                        sleep(50);
                    }
                }
            }
        }
    }

    /**
     * 认领 pending 列表中未确认的消息
     */
    private void recoverPendingMessages() {
        try {
            // 读取 pending 列表中的消息（从 ID 0 开始，属于当前消费者）
            List<MapRecord<String, Object, Object>> pendingRecords = stringRedisTemplate.opsForStream().read(
                    Consumer.from(ORDER_GROUP, CONSUMER_NAME),
                    StreamReadOptions.empty().count(100),
                    StreamOffset.create(ORDER_STREAM, ReadOffset.from("0"))
            );
            if (pendingRecords != null && !pendingRecords.isEmpty()) {
                log.info("发现 {} 条 pending 消息，开始恢复", pendingRecords.size());
                for (MapRecord<String, Object, Object> record : pendingRecords) {
                    processRecord(record);
                }
                log.info("Pending 消息恢复完成");
            } else {
                log.info("无 pending 消息需要恢复");
            }
        } catch (Exception e) {
            log.warn("恢复 pending 消息失败（Stream 可能不存在）: {}", e.getMessage());
        }
    }

    private void processRecord(MapRecord<String, Object, Object> record) throws InterruptedException {
        String message = null;
        try {
            Map<Object, Object> value = record.getValue();
            if ("1".equals(value.get("_init"))) {
                stringRedisTemplate.opsForStream().acknowledge(ORDER_STREAM, ORDER_GROUP, record.getId());
                return;
            }
            message = JSONUtil.toJsonStr(value);
            VoucherOrder voucherOrder = JSONUtil.toBean(message, VoucherOrder.class);
            handleVoucherOrder(voucherOrder);
            // 处理成功，ACK
            stringRedisTemplate.opsForStream().acknowledge(ORDER_STREAM, ORDER_GROUP, record.getId());
        } catch (Exception e) {
            log.error("处理 Stream 订单消息失败，message={}, id={}", message, record.getId(), e);
            sleep(50);
        }
    }

    private void handleVoucherOrder(VoucherOrder voucherOrder) throws InterruptedException {
        Long userId = voucherOrder.getUserId();
        RLock lock = redissonClient.getLock("lock:order:" + userId);
        boolean isLock = false;
        try {
            isLock = lock.tryLock(1, 10, TimeUnit.SECONDS);
            if (!isLock) {
                throw new IllegalStateException("failed to acquire order lock");
            }
            Result result = proxy.createVoucherOrder(voucherOrder);
            if (!Boolean.TRUE.equals(result.getSuccess())) {
                restoreRedisState(voucherOrder);
            }
        } finally {
            if (isLock && lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    private void restoreRedisState(VoucherOrder voucherOrder) {
        stringRedisTemplate.execute(
                RESTORE_STOCK_SCRIPT,
                Collections.emptyList(),
                SECKILL_STOCK_KEY + voucherOrder.getVoucherId(),
                SECKILL_ORDER_KEY + voucherOrder.getVoucherId(),
                voucherOrder.getUserId().toString()
        );
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    @Transactional
    public Result createVoucherOrder(Long voucherId) {
        Long userId = UserHolder.getUser().getId();
        VoucherOrder voucherOrder = new VoucherOrder();
        voucherOrder.setId(redisIdWorker.nextId("order"));
        voucherOrder.setUserId(userId);
        voucherOrder.setVoucherId(voucherId);
        return createVoucherOrder(voucherOrder);
    }

    @Override
    @Transactional
    public Result createVoucherOrder(VoucherOrder voucherOrder) {
        Long userId = voucherOrder.getUserId();
        Long voucherId = voucherOrder.getVoucherId();

        int count = query().eq("user_id", userId).eq("voucher_id", voucherId).count();
        if (count > 0) {
            return Result.ok(voucherOrder.getId());
        }

        try {
            save(voucherOrder);
        } catch (DuplicateKeyException e) {
            VoucherOrder original = getById(voucherOrder.getId());
            if (original != null && userId.equals(original.getUserId()) && voucherId.equals(original.getVoucherId()))
                return Result.ok(original.getId());
            throw e;
        }
        boolean success = seckillVoucherService.update()
                .setSql("stock = stock - 1")
                .eq("voucher_id", voucherId)
                .gt("stock", 0)
                .update();
        if (!success) {
            org.springframework.transaction.interceptor.TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return Result.fail("库存不足");
        }
        return Result.ok(voucherOrder.getId());
    }
}
