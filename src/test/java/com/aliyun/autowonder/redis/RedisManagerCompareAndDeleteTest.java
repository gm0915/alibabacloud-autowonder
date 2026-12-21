package com.aliyun.autowonder.redis;

import org.junit.jupiter.api.Test;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.params.SetParams;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RedisManagerCompareAndDeleteTest {
    @Test
    void deletesTheSerializedValueWrittenBySetAndPreservesAReplacementEpoch() {
        var jedis=mock(Jedis.class);
        var pool=mock(JedisPool.class);
        when(pool.getResource()).thenReturn(jedis);
        var stored=new AtomicReference<byte[]>();
        when(jedis.set(any(byte[].class),any(byte[].class),any(SetParams.class))).thenAnswer(call->{
            stored.set(call.getArgument(1));return "OK";
        });
        when(jedis.eval(any(byte[].class),anyList(),anyList())).thenAnswer(call->{
            List<byte[]> keys=call.getArgument(1),args=call.getArgument(2);
            assertArrayEquals("runtime:presence:7:11".getBytes(StandardCharsets.UTF_8),keys.getFirst());
            if(stored.get()!=null && Arrays.equals(stored.get(),args.getFirst())) {
                stored.set(null);return 1L;
            }
            return 0L;
        });
        var redis=new RedisManager(pool,false);
        assertTrue(redis.set("runtime:presence:7:11","2",90));
        assertFalse(Arrays.equals("2".getBytes(StandardCharsets.UTF_8),stored.get()));
        assertTrue(redis.compareAndDelete("runtime:presence:7:11","2"));
        assertNull(stored.get());
        assertFalse(redis.compareAndDelete("runtime:presence:7:11","2"));
        assertTrue(redis.set("runtime:presence:7:11","3",90));
        assertFalse(redis.compareAndDelete("runtime:presence:7:11","2"));
        assertEquals("3",AbstractRedisManager.deserialize(stored.get()));
        assertTrue(redis.compareAndDelete("runtime:presence:7:11","3"));
    }
}
