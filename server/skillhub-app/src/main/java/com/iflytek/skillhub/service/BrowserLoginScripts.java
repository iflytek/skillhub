package com.iflytek.skillhub.service;

import org.springframework.data.redis.core.script.DefaultRedisScript;

/** Move browser-bound requests to confirmation and mark every replay ID in the same Redis hash slot. */
final class BrowserLoginScripts {
    private BrowserLoginScripts() {}

    static final DefaultRedisScript<Long> VALIDATE = new DefaultRedisScript<>("""
            local t = redis.call('GET', KEYS[1])
            local ttl = redis.call('PTTL', KEYS[1])
            if not t or ttl <= 0 or string.sub(t, 1, #ARGV[1]) ~= ARGV[1] then return 0 end
            for i = 2, #KEYS do
                if redis.call('EXISTS', KEYS[i]) ~= 0 then return 0 end
            end
            redis.call('SET', KEYS[2], ARGV[2], 'PX', ttl)
            for i = 3, #KEYS do redis.call('SET', KEYS[i], '1', 'PX', ARGV[3]) end
            redis.call('DEL', KEYS[1])
            return 1
            """, Long.class);
    static final DefaultRedisScript<Long> CONSUME = new DefaultRedisScript<>("""
            local c = redis.call('GET', KEYS[1])
            if not c or string.sub(c, 1, #ARGV[1]) ~= ARGV[1] then return 0 end
            return redis.call('DEL', KEYS[1])
            """, Long.class);
}
